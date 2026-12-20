"""Phase 5C: Deep SumoDB Rikishi.aspx enrichment + historical photos & tegata handprints.

Captures every unique SumoDB field without overwriting official sumo.or.jp data:
  - Full shikona (with given name) & full furigana for historical wrestlers
  - Pre-naturalization real_name_sumodb, shikona_history_sumodb, toshiyori_history
  - University (大学), highest_rank_sumodb + highest_rank_basho
  - Full per-division career breakdowns (横綱/大関/関脇/小結/前頭/十両..前相撲) + jun_yusho_makuuchi
  - Backfills career/makuuchi stats & awards for historical wrestlers lacking official profiles
  - Measurement changes from the career basho table -> rikishi_measurements
  - Archives ALL unique SumoDB wrestler photos (pics/{id}.jpg) & tegata handprints (pics/*_tegata.*)
  - Safety net: sumodb_extra_fields_json for any unexpected rikishidata rows

Pure Python 3 stdlib. Resumable via disk .html.gz cache and phase5_scan_state.
"""
from __future__ import annotations

import argparse
import concurrent.futures
import json
import re
import sqlite3
import sys
import time
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

sys.path.insert(0, str(Path(__file__).resolve().parent))
from db import get_connection, now_iso, set_meta
from http_client import PoliteClient
from jp_utils import clean_text, normalize_search_text, parse_jp_basho, parse_jp_date, strip_tags
from rikishi_utils import parse_height_weight_jp

SUMODB_BASE = "https://sumodb.sumogames.de"

BREAKDOWN_KEYS = {
    "生涯戦歴", "幕内戦歴", "横綱戦歴", "大関戦歴", "関脇戦歴", "小結戦歴",
    "前頭戦歴", "十両戦歴", "幕下戦歴", "三段目戦歴", "序二段戦歴", "序ノ口戦歴",
    "前相撲戦歴", "番付外戦歴", "幕内・十両戦歴", "三役戦歴",
}


def parse_breakdown_text(raw: str) -> Dict[str, Any]:
    """Parse SumoDB breakdown like '1093勝199敗253休／1282出(103場所)、45優勝、22準優勝、2技能賞、3殊勲賞、1敢闘賞、1金星'."""
    s = clean_text(raw)
    out: Dict[str, Any] = {"raw": s}
    for pat, key in [
        (r"(\d+)\s*勝", "wins"),
        (r"(\d+)\s*敗", "losses"),
        (r"(\d+)\s*休", "absences"),
        (r"(\d+)\s*分", "draws"),
        (r"(\d+)\s*預", "azukari"),
        (r"(\d+)\s*無", "no_contest"),
        (r"(\d+)\s*出", "appearances"),
        (r"(\d+)\s*場所", "basho"),
        (r"(\d+)\s*優勝", "yusho"),
        (r"(\d+)\s*準優勝", "jun_yusho"),
        (r"(\d+)\s*技能賞", "gino"),
        (r"(\d+)\s*殊勲賞", "shukun"),
        (r"(\d+)\s*敢闘賞", "kanto"),
        (r"(\d+)\s*金星", "kinboshi"),
    ]:
        m = re.search(pat, s)
        if m:
            out[key] = int(m.group(1))
    return out


def parse_rikishi_page(sumodb_id: int, html_text: str) -> Optional[Dict[str, Any]]:
    if "class=\"rikishidata\"" not in html_text and "class='rikishidata'" not in html_text:
        return None

    # 1. Images: pics/*tegata* and pics/{id}.*
    tegata_url = None
    photo_url = None
    for src in re.findall(r'<img[^>]+src=["\']([^"\']+)["\']', html_text, re.I):
        sl = src.lower()
        if not sl.startswith("pics/"):
            continue
        if "tegata" in sl:
            tegata_url = f"{SUMODB_BASE}/{src}"
        else:
            photo_url = f"{SUMODB_BASE}/{src}"

    # 2. Full shikona + kana from <table class="rikishi"> first <th>
    full_shikona = None
    full_kana = None
    m_rk = re.search(r"<table[^>]*class=[\"']rikishi[\"'][^>]*>(.*?)</table>", html_text, re.S | re.I)
    measurements: List[Tuple[str, Optional[float], Optional[float]]] = []
    if m_rk:
        rk_body = m_rk.group(1)
        m_th = re.search(r"<th[^>]*>(.*?)</th>", rk_body, re.S | re.I)
        if m_th:
            hdr = strip_tags(m_th.group(1))
            m_nm = re.match(r"^(.*?)\s*[（(]([^）)]+)[）)]\s*$", hdr)
            if m_nm:
                full_shikona = clean_text(m_nm.group(1)) or None
                full_kana = clean_text(m_nm.group(2)) or None
            elif hdr:
                full_shikona = hdr

        # Extract measurement changes from career table rows
        for tr in re.findall(r"<tr[^>]*>(.*?)</tr>", rk_body, re.S | re.I)[1:]:
            bm = re.search(r"Banzuke\.aspx\?b=(\d{6})", tr)
            if not bm:
                continue
            bid = bm.group(1)
            tds = re.findall(r"<td[^>]*>(.*?)</td>", tr, re.S | re.I)
            if len(tds) >= 6:
                prize_txt = strip_tags(tds[5])
                if "センチ" in prize_txt or "キロ" in prize_txt:
                    h_cm, w_kg = parse_height_weight_jp(prize_txt)
                    if h_cm is not None or w_kg is not None:
                        measurements.append((bid, h_cm, w_kg))

    # 3. Parse <table class="rikishidata">
    m_rd = re.search(r"<table[^>]*class=[\"']rikishidata[\"'][^>]*>(.*?)</table>", html_text, re.S | re.I)
    fields: Dict[str, str] = {}
    breakdowns: Dict[str, Any] = {}
    extra_fields: Dict[str, str] = {}

    if m_rd:
        for tr in re.findall(r"<tr[^>]*>(.*?)</tr>", m_rd.group(1), re.S | re.I):
            cells = re.findall(r"<(?:th|td)[^>]*>(.*?)</(?:th|td)>", tr, re.S | re.I)
            if len(cells) < 2:
                continue
            k = strip_tags(cells[0])
            v = strip_tags(cells[1])
            if not k or k == "&nbsp;" or not v or v == "&nbsp;":
                continue
            if k in BREAKDOWN_KEYS or k.endswith("戦歴"):
                breakdowns[k] = parse_breakdown_text(v)
            elif k in (
                "最高位", "本名", "生年月日", "出身地", "身長 体重", "大学",
                "所属部屋", "改名歴", "初土俵", "最終場所", "引退", "年寄名跡", "得意技",
                "新十両", "新入幕", "没年月日", "師匠", "入門",
            ):
                fields[k] = v
            else:
                extra_fields[k] = v

    # Parse structured values from fields
    highest_raw = fields.get("最高位")
    highest_basho = parse_jp_basho(highest_raw) if highest_raw else None
    highest_short = re.sub(r"[（(].*?[）)]", "", highest_raw).strip() if highest_raw else None

    bd_raw = fields.get("生年月日")
    bd_iso = parse_jp_date(bd_raw) if bd_raw else None

    h_cm, w_kg = parse_height_weight_jp(fields.get("身長 体重", ""))
    debut_raw = fields.get("初土俵")
    debut_basho = parse_jp_basho(debut_raw) if debut_raw else None
    intai_raw = fields.get("引退") or fields.get("最終場所")
    intai_basho = parse_jp_basho(intai_raw) if intai_raw else None

    # Keep 没年月日 / 師匠 / 入門 cleanly in extra_fields if present
    for misc_k in ("没年月日", "師匠", "入門"):
        if misc_k in fields:
            extra_fields[misc_k] = fields[misc_k]

    return {
        "sumodb_id": sumodb_id,
        "full_shikona": full_shikona,
        "full_kana": full_kana,
        "highest_rank_sumodb": highest_raw,
        "highest_rank_short": highest_short,
        "highest_rank_basho": highest_basho,
        "real_name_sumodb": fields.get("本名"),
        "birth_date_raw": bd_raw,
        "birth_date": bd_iso,
        "shusshin": fields.get("出身地"),
        "height_cm": h_cm,
        "weight_kg": w_kg,
        "university": fields.get("大学"),
        "heya_name": fields.get("所属部屋"),
        "shikona_history_sumodb": fields.get("改名歴"),
        "debut_raw": debut_raw,
        "debut_basho": debut_basho,
        "intai_raw": intai_raw,
        "intai_basho": intai_basho,
        "shin_juryo_raw": fields.get("新十両"),
        "shin_juryo_basho": parse_jp_basho(fields["新十両"]) if fields.get("新十両") else None,
        "shin_nyumaku_raw": fields.get("新入幕"),
        "shin_nyumaku_basho": parse_jp_basho(fields["新入幕"]) if fields.get("新入幕") else None,
        "toshiyori_history": fields.get("年寄名跡"),
        "tokuiwaza": fields.get("得意技"),
        "breakdowns": breakdowns,
        "extra_fields": extra_fields,
        "photo_url": photo_url,
        "tegata_url": tegata_url,
        "measurements": measurements,
    }


def persist_rikishi_detail(
    conn: sqlite3.Connection,
    rikishi_id: int,
    parsed: Dict[str, Any],
    photo_local: Optional[str],
    tegata_local: Optional[str],
    ts: str,
) -> None:
    row = conn.execute(
        "SELECT nsk_id, shikona, shikona_kana, data_source FROM rikishi WHERE id = ?",
        (rikishi_id,),
    ).fetchone()
    if not row:
        return

    bds = parsed["breakdowns"]
    career = bds.get("生涯戦歴", {})
    maku = bds.get("幕内戦歴", {})
    jun_yusho = maku.get("jun_yusho")
    if jun_yusho is None and maku:
        jun_yusho = 0

    y_maku = maku.get("yusho")
    y_juryo = bds.get("十両戦歴", {}).get("yusho")
    y_maku3 = bds.get("幕下戦歴", {}).get("yusho")
    y_san = bds.get("三段目戦歴", {}).get("yusho")
    y_j2 = bds.get("序二段戦歴", {}).get("yusho")
    y_jk = bds.get("序ノ口戦歴", {}).get("yusho")

    # For non-official wrestlers, upgrade short shikona ('白鵬') to full shikona ('白鵬 翔')
    new_shikona = None
    new_search = None
    if row["nsk_id"] is None and parsed["full_shikona"]:
        new_shikona = parsed["full_shikona"]
        new_search = normalize_search_text(new_shikona)

    new_kana = parsed["full_kana"] if (row["nsk_id"] is None or not row["shikona_kana"]) else None
    is_ret = 1 if parsed["intai_basho"] else None

    conn.execute(
        """
        UPDATE rikishi SET
            shikona = COALESCE(?, shikona),
            shikona_search = COALESCE(?, shikona_search),
            shikona_kana = COALESCE(?, shikona_kana),
            is_retired = COALESCE(?, is_retired),
            university = COALESCE(?, university),
            real_name_sumodb = COALESCE(?, real_name_sumodb),
            real_name = COALESCE(real_name, ?),
            shikona_history_sumodb = COALESCE(?, shikona_history_sumodb),
            shikona_history = COALESCE(shikona_history, ?),
            toshiyori_history = COALESCE(?, toshiyori_history),
            highest_rank_sumodb = COALESCE(?, highest_rank_sumodb),
            highest_rank_basho = COALESCE(?, highest_rank_basho),
            highest_rank = COALESCE(highest_rank, ?),
            heya_name = COALESCE(heya_name, ?),
            birth_date_raw = COALESCE(birth_date_raw, ?),
            birth_date = COALESCE(birth_date, ?),
            shusshin = CASE
                WHEN nsk_id IS NULL AND ? IS NOT NULL THEN ?
                ELSE COALESCE(shusshin, ?)
            END,
            height_cm = COALESCE(height_cm, ?),
            weight_kg = COALESCE(weight_kg, ?),
            tokuiwaza = COALESCE(tokuiwaza, ?),
            debut_raw = COALESCE(debut_raw, ?),
            debut_basho = COALESCE(debut_basho, ?),
            shin_juryo_raw = COALESCE(shin_juryo_raw, ?),
            shin_juryo_basho = COALESCE(shin_juryo_basho, ?),
            shin_nyumaku_raw = COALESCE(shin_nyumaku_raw, ?),
            shin_nyumaku_basho = COALESCE(shin_nyumaku_basho, ?),
            intai_raw = COALESCE(intai_raw, ?),
            intai_basho = COALESCE(intai_basho, ?),
            career_record_raw = COALESCE(career_record_raw, ?),
            career_wins = COALESCE(career_wins, ?),
            career_losses = COALESCE(career_losses, ?),
            career_absences = COALESCE(career_absences, ?),
            career_basho_count = COALESCE(career_basho_count, ?),
            makuuchi_record_raw = COALESCE(makuuchi_record_raw, ?),
            makuuchi_wins = COALESCE(makuuchi_wins, ?),
            makuuchi_losses = COALESCE(makuuchi_losses, ?),
            makuuchi_absences = COALESCE(makuuchi_absences, ?),
            makuuchi_basho_count = COALESCE(makuuchi_basho_count, ?),
            yusho_makuuchi = COALESCE(yusho_makuuchi, ?),
            yusho_juryo = COALESCE(yusho_juryo, ?),
            yusho_makushita = COALESCE(yusho_makushita, ?),
            yusho_sandanme = COALESCE(yusho_sandanme, ?),
            yusho_jonidan = COALESCE(yusho_jonidan, ?),
            yusho_jonokuchi = COALESCE(yusho_jonokuchi, ?),
            jun_yusho_makuuchi = COALESCE(?, jun_yusho_makuuchi),
            shukun_count = COALESCE(shukun_count, ?),
            kanto_count = COALESCE(kanto_count, ?),
            gino_count = COALESCE(gino_count, ?),
            kinboshi_count = COALESCE(kinboshi_count, ?),
            sumodb_career_breakdown_json = ?,
            sumodb_photo_url = COALESCE(?, sumodb_photo_url),
            sumodb_photo_local_path = COALESCE(?, sumodb_photo_local_path),
            tegata_url = COALESCE(?, tegata_url),
            tegata_local_path = COALESCE(?, tegata_local_path),
            sumodb_extra_fields_json = ?,
            sumodb_scraped_at = ?,
            data_source = CASE
                WHEN nsk_id IS NOT NULL THEN 'merged_all'
                WHEN sumo_api_id IS NOT NULL THEN 'merged_api_sumodb'
                ELSE 'sumodb'
            END,
            updated_at = ?
        WHERE id = ?
        """,
        (
            new_shikona, new_search, new_kana, is_ret,
            parsed["university"],
            parsed["real_name_sumodb"], parsed["real_name_sumodb"],
            parsed["shikona_history_sumodb"], parsed["shikona_history_sumodb"],
            parsed["toshiyori_history"],
            parsed["highest_rank_sumodb"], parsed["highest_rank_basho"], parsed["highest_rank_short"],
            parsed["heya_name"],
            parsed["birth_date_raw"], parsed["birth_date"],
            parsed["shusshin"], parsed["shusshin"], parsed["shusshin"],
            parsed["height_cm"], parsed["weight_kg"], parsed["tokuiwaza"],
            parsed["debut_raw"], parsed["debut_basho"],
            parsed["shin_juryo_raw"], parsed["shin_juryo_basho"],
            parsed["shin_nyumaku_raw"], parsed["shin_nyumaku_basho"],
            parsed["intai_raw"], parsed["intai_basho"],
            career.get("raw"), career.get("wins"), career.get("losses"), career.get("absences"), career.get("basho"),
            maku.get("raw"), maku.get("wins"), maku.get("losses"), maku.get("absences"), maku.get("basho"),
            y_maku, y_juryo, y_maku3, y_san, y_j2, y_jk,
            jun_yusho,
            maku.get("shukun"), maku.get("kanto"), maku.get("gino"), maku.get("kinboshi"),
            json.dumps(bds, ensure_ascii=False) if bds else None,
            parsed["photo_url"], photo_local,
            parsed["tegata_url"], tegata_local,
            json.dumps(parsed["extra_fields"], ensure_ascii=False) if parsed["extra_fields"] else None,
            ts, ts, rikishi_id,
        ),
    )

    for bid, h_cm, w_kg in parsed["measurements"]:
        conn.execute(
            """
            INSERT INTO rikishi_measurements (rikishi_id, basho_id, height_cm, weight_kg, data_source)
            VALUES (?, ?, ?, ?, 'sumodb')
            ON CONFLICT(rikishi_id, basho_id) DO UPDATE SET
                height_cm = COALESCE(excluded.height_cm, rikishi_measurements.height_cm),
                weight_kg = COALESCE(excluded.weight_kg, rikishi_measurements.weight_kg),
                data_source = CASE
                    WHEN rikishi_measurements.data_source = 'sumo_api' THEN 'merged'
                    ELSE rikishi_measurements.data_source
                END
            """,
            (rikishi_id, bid, h_cm, w_kg),
        )


def select_target_rikishi(conn: sqlite3.Connection, scope: str) -> List[Tuple[int, int]]:
    """Return [(rikishi.id, sumodb_id)] ordered by importance."""
    if scope == "all":
        rows = conn.execute(
            """
            SELECT id, sumodb_id FROM rikishi
            WHERE sumodb_id IS NOT NULL
            ORDER BY CASE WHEN nsk_id IS NOT NULL THEN 0 ELSE 1 END, id
            """
        ).fetchall()
    else:
        # Priority scope: ALL official nsk_id wrestlers + ALL historical sekitori (Makuuchi/Juryo)
        # + ALL rekidai Yokozuna/Ozeki + ALL all-time yusho/sansho winners
        rows = conn.execute(
            """
            SELECT DISTINCT r.id, r.sumodb_id
            FROM rikishi r
            WHERE r.sumodb_id IS NOT NULL AND (
                r.nsk_id IS NOT NULL
                OR r.id IN (SELECT DISTINCT rikishi_id FROM banzuke WHERE division_code <= 2)
                OR r.id IN (SELECT linked_rikishi_id FROM rekidai_yokozuna_ozeki WHERE linked_rikishi_id IS NOT NULL)
                OR r.id IN (SELECT rikishi_id FROM all_time_yusho WHERE rikishi_id IS NOT NULL)
                OR r.id IN (SELECT rikishi_id FROM all_time_sansho WHERE rikishi_id IS NOT NULL)
            )
            ORDER BY r.id
            """
        ).fetchall()
    return [(int(r[0]), int(r[1])) for r in rows]


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--db", default="data/sumo.db")
    ap.add_argument("--raw-dir", default="data/raw_html")
    ap.add_argument("--images-dir", default="data/images")
    ap.add_argument("--delay", type=float, default=0.22)
    ap.add_argument("--workers", type=int, default=3)
    ap.add_argument("--scope", choices=["priority", "all"], default="priority")
    ap.add_argument("--refresh", action="store_true")
    args = ap.parse_args()

    t0 = time.time()
    conn = get_connection(Path(args.db))
    client = PoliteClient(
        raw_html_dir=Path(args.raw_dir),
        images_dir=Path(args.images_dir),
        delay_seconds=args.delay,
        refresh=args.refresh,
    )

    targets = select_target_rikishi(conn, args.scope)
    done = {
        r[0]
        for r in conn.execute(
            "SELECT task_key FROM phase5_scan_state WHERE task_key LIKE 'sumodb_rk:%' AND status='done'"
        ).fetchall()
    }
    todo = [(rid, sdb) for rid, sdb in targets if f"sumodb_rk:{sdb}" not in done]
    print(f"[SumoDB Rikishi] scope={args.scope} total={len(targets)}, done={len(done)}, todo={len(todo)}", flush=True)

    def _fetch_one(item: Tuple[int, int]) -> Tuple[int, int, Optional[Dict[str, Any]], Optional[str], Optional[str], Optional[str]]:
        rid, sdb = item
        url = f"{SUMODB_BASE}/Rikishi.aspx?r={sdb}&l=j"
        try:
            st, html_c = client.fetch_html(
                url, cache_rel_path=f"sumodb/rikishi/{sdb}.html.gz", global_pacing=True
            )
            if st != 200 or not html_c:
                return rid, sdb, None, None, None, f"http_{st}"
            parsed = parse_rikishi_page(sdb, html_c)
            if not parsed:
                return rid, sdb, None, None, None, "no_rikishidata"
            photo_local = None
            tegata_local = None
            if parsed["photo_url"]:
                fname = Path(parsed["photo_url"]).name
                photo_local = client.download_url_image(
                    parsed["photo_url"], f"sumodb/rikishi/{fname}", global_pacing=True
                )
            if parsed["tegata_url"]:
                fname = Path(parsed["tegata_url"]).name
                tegata_local = client.download_url_image(
                    parsed["tegata_url"], f"sumodb/tegata/{fname}", global_pacing=True
                )
            return rid, sdb, parsed, photo_local, tegata_local, None
        except Exception as e:
            return rid, sdb, None, None, None, str(e)

    ts = now_iso()
    ok = 0
    err = 0
    photos = 0
    tegatas = 0

    with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as ex:
        futs = [ex.submit(_fetch_one, item) for item in todo]
        for idx, fut in enumerate(concurrent.futures.as_completed(futs), 1):
            rid, sdb, parsed, photo_local, tegata_local, err_msg = fut.result()
            if err_msg or parsed is None:
                err += 1
                conn.execute(
                    """
                    INSERT INTO phase5_scan_state(task_key, status, item_count, note, updated_at)
                    VALUES (?, 'error', 0, ?, ?)
                    ON CONFLICT(task_key) DO UPDATE SET status='error', note=excluded.note, updated_at=excluded.updated_at
                    """,
                    (f"sumodb_rk:{sdb}", (err_msg or "err")[:200], ts),
                )
            else:
                persist_rikishi_detail(conn, rid, parsed, photo_local, tegata_local, ts)
                ok += 1
                if photo_local:
                    photos += 1
                if tegata_local:
                    tegatas += 1
                conn.execute(
                    """
                    INSERT INTO phase5_scan_state(task_key, status, item_count, note, updated_at)
                    VALUES (?, 'done', 1, ?, ?)
                    ON CONFLICT(task_key) DO UPDATE SET status='done', note=excluded.note, updated_at=excluded.updated_at
                    """,
                    (f"sumodb_rk:{sdb}", parsed["full_shikona"] or "", ts),
                )
            if idx % 100 == 0:
                conn.commit()
                print(
                    f"  rikishi progress: {idx}/{len(todo)} (ok={ok}, err={err}, photos={photos}, tegatas={tegatas}, 429={client.stats['rate_limits_429']})",
                    flush=True,
                )

    conn.commit()
    set_meta(conn, f"phase5c_sumodb_rikishi_{args.scope}_completed_at", now_iso())
    conn.commit()
    print(
        f"[SumoDB Rikishi] ALL DONE in {time.time() - t0:.1f}s | ok={ok}, err={err}, photos={photos}, tegatas={tegatas} | HTTP stats: {client.stats}",
        flush=True,
    )


if __name__ == "__main__":
    main()
