"""Phase 5D: Scrape 1958..2012 historical daily torikumi bouts & playoffs (d=1..15 + d=16)
from SumoDB Results.aspx?b={YYYYMM}&d={day}&l=j.

Every bout is stored with native Japanese shikona, Japanese kimarite_name mapped to our
official 100-entry kimarite table (torikumi_kimarite_id), unified rikishi_id, sumodb_id,
exact ISO bout_date, playoffs (is_playoff=1), fusensho flags, and historic YouTube links.

Pure Python 3 stdlib. Resumable via disk .html.gz cache and phase5_scan_state.
"""
from __future__ import annotations

import argparse
import concurrent.futures
import datetime
import re
import sqlite3
import sys
import time
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

sys.path.insert(0, str(Path(__file__).resolve().parent))
from db import get_connection, now_iso, set_meta
from http_client import PoliteClient
from jp_utils import clean_text, normalize_search_text, parse_jp_date, strip_tags
from rikishi_utils import DIVISION_NAME_TO_CODE

SUMODB_BASE = "https://sumodb.sumogames.de"

# Known SumoDB -> Official kimarite name aliases (if any slight orthographic difference exists)
KIMARITE_ALIASES = {
    "不戦": "不戦勝",
    "不戦勝": "不戦勝",
    "突き膝": "つきひざ",
    "付き膝": "つきひざ",
    "突き手": "つき手",
    "付き手": "つき手",
    "腰砕け": "腰砕け",
    "勇み足": "勇み足",
    "踏み出し": "踏み出し",
    "反則": "反則",
    "うっちゃり": "うっちゃり",
    "打っ棄り": "うっちゃり",
    "きめ出し": "極め出し",
    "きめ倒し": "極め倒し",
    "浴びせ倒し": "浴びせ倒し",
    "浴せ倒し": "浴びせ倒し",
    "掛け投げ": "掛け投げ",
    "呼び戻し": "呼び戻し",
    "引っ掛け": "引っ掛け",
    "渡し込み": "渡し込み",
    "切り返し": "切り返し",
    "河津掛け": "河津掛け",
    "蹴手繰り": "蹴手繰り",
    "蹴返し": "蹴返し",
    "内掛け": "内掛け",
    "外掛け": "外掛け",
    "小股掬い": "小股掬い",
    "外小股": "外小股",
    "大股": "大股",
    "ちょん掛け": "ちょん掛け",
    "足取り": "足取り",
    "裾取り": "裾取り",
    "裾払い": "裾払い",
    "つま取り": "つま取り",
    "三所攻め": "三所攻め",
    "居反り": "居反り",
    "撞木反り": "撞木反り",
    "掛け反り": "掛け反り",
    "たすき反り": "襷反り",
    "襷反り": "襷反り",
    "外たすき反り": "外襷反り",
    "外襷反り": "外襷反り",
    "伝え反り": "伝え反り",
    "とったり": "とったり",
    "逆とったり": "逆とったり",
    "肩透かし": "肩透かし",
    "小手捻り": "小手捻り",
    "網打ち": "網打ち",
    "鯖折り": "鯖折り",
    "波離間投げ": "波離間投げ",
    "大逆手": "大逆手",
    "合掌捻り": "合掌捻り",
    "徳利投げ": "徳利投げ",
    "首捻り": "首捻り",
    "一本背負い": "一本背負い",
    "突き落とし": "突き落とし",
    "巻き落とし": "巻き落とし",
    "素首落とし": "素首落とし",
    "腕捻り": "腕捻り",
    "上手捻り": "上手捻り",
    "下手捻り": "下手捻り",
    "外無双": "外無双",
    "内無双": "内無双",
    "頭捻り": "頭捻り",
    "引き落とし": "引き落とし",
    "叩き込み": "叩き込み",
    "引っ張り込み": "引っ張り込み",
    "送り出し": "送り出し",
    "送り倒し": "送り倒し",
    "送り投げ": "送り投げ",
    "送り掛け": "送り掛け",
    "送り吊り出し": "送り吊り出し",
    "送り吊り落とし": "送り吊り落とし",
    "割り出し": "割り出し",
    "後ろもたれ": "後ろもたれ",
}


def build_kimarite_lookup(conn: sqlite3.Connection) -> Dict[str, Tuple[Optional[int], str, Optional[str]]]:
    """Build normalized name -> (torikumi_kimarite_id, canonical_name, romaji) map."""
    lut: Dict[str, Tuple[Optional[int], str, Optional[str]]] = {}
    for r in conn.execute("SELECT torikumi_kimarite_id, name, kana, romaji FROM kimarite").fetchall():
        tid = int(r["torikumi_kimarite_id"]) if r["torikumi_kimarite_id"] is not None else None
        nm = clean_text(r["name"])
        rom = r["romaji"]
        lut[nm] = (tid, nm, rom)
        lut[normalize_search_text(nm)] = (tid, nm, rom)
        if r["kana"]:
            lut[clean_text(r["kana"])] = (tid, nm, rom)
    return lut


def _parse_side_cell(td_html: str) -> Tuple[Optional[int], Optional[str], str, Optional[str]]:
    """Parse tk_east or tk_west cell -> (sumodb_id, rank_jp, shikona, record_raw)."""
    rm = re.search(r"<font[^>]*>(.*?)</font>", td_html, re.S | re.I)
    rank_jp = strip_tags(rm.group(1)) if rm else None

    lm = re.search(r"<a[^>]*href=['\"]Rikishi\.aspx\?r=(\d+)[^'\"]*['\"][^>]*>(.*?)</a>", td_html, re.S | re.I)
    sdb_id = int(lm.group(1)) if lm else None
    shikona = strip_tags(lm.group(2)) if lm else ""

    recm = re.search(r"<a[^>]*href=['\"]Rikishi_basho\.aspx[^'\"]*['\"][^>]*>(.*?)</a>", td_html, re.S | re.I)
    rec_raw = strip_tags(recm.group(1)) if recm else None
    return sdb_id, rank_jp, shikona, rec_raw


def _parse_kekka_gif(td_html: str) -> str:
    m = re.search(r"img/(hoshi_[^\"' >]+\.gif)", td_html, re.I)
    return m.group(1).lower() if m else ""


def parse_results_page(basho_id: str, day_param: int, html_text: str) -> Dict[str, Any]:
    """Parse SumoDB Results.aspx?b={basho_id}&d={day_param}&l=j."""
    h2_m = re.search(r"<h2[^>]*>(.*?)</h2>", html_text, re.S | re.I)
    bout_date = parse_jp_date(strip_tags(h2_m.group(1))) if h2_m else None

    is_playoff = 1 if day_param == 16 else 0
    store_day = 15 if day_param == 16 else day_param

    bouts: List[Dict[str, Any]] = []
    for tm in re.finditer(r"<table[^>]*class=['\"]tk_table['\"][^>]*>(.*?)</table>", html_text, re.S | re.I):
        trs = re.findall(r"<tr[^>]*>(.*?)</tr>", tm.group(1), re.S | re.I)
        if len(trs) <= 1:
            continue
        div_txt = strip_tags(trs[0])
        # Handle playoff headers like '幕内決定戦' or '幕内'
        div_code = None
        div_name = None
        for dn, dc in DIVISION_NAME_TO_CODE.items():
            if dc <= 6 and dn in div_txt:
                div_code = dc
                div_name = dn
                break
        if div_code is None:
            continue

        bout_order = 0
        for tr in trs[1:]:
            tds = re.findall(r"<td[^>]*>(.*?)</td>", tr, re.S | re.I)
            if len(tds) < 5:
                continue
            e_gif = _parse_kekka_gif(tds[0])
            e_sdb, e_rank, e_sh, e_rec = _parse_side_cell(tds[1])
            w_sdb, w_rank, w_sh, w_rec = _parse_side_cell(tds[3])
            w_gif = _parse_kekka_gif(tds[4])
            if not e_sh or not w_sh:
                continue

            # Parse tk_kim (td[2]): YouTube link(s) + kimarite name
            kim_td = tds[2]
            yt_urls = re.findall(r"href=['\"](https?://[^'\"]*youtube\.com/embed/[^'\"]+)['\"]", kim_td, re.I)
            youtube_url = yt_urls[0] if yt_urls else None

            # Strip all <a>...</a> (YouTube & H2H links) before extracting kimarite text
            kim_no_a = re.sub(r"<a\b[^>]*>.*?</a>", " ", kim_td, flags=re.S | re.I)
            kim_raw = strip_tags(kim_no_a)
            # Clean any leftover punctuation/spaces
            kim_raw = clean_text(kim_raw) or None

            # Determine winner & fusensho
            winner_side = "none"
            is_fusen = 0
            if "fusensho" in e_gif:
                winner_side = "east"
                is_fusen = 1
            elif "fusensho" in w_gif:
                winner_side = "west"
                is_fusen = 1
            elif "shiro" in e_gif or "hansokugachi" in e_gif:
                winner_side = "east"
            elif "shiro" in w_gif or "hansokugachi" in w_gif:
                winner_side = "west"
            elif "hikiwake" in e_gif or "azukari" in e_gif or "itamiwake" in e_gif:
                winner_side = "draw"

            bout_order += 1
            bouts.append(
                {
                    "basho_id": basho_id,
                    "division_code": div_code,
                    "division_name": div_name,
                    "day": store_day,
                    "bout_date": bout_date,
                    "is_playoff": is_playoff,
                    "bout_order": bout_order,
                    "east_sumodb_id": e_sdb,
                    "east_rank": e_rank,
                    "east_shikona": e_sh,
                    "east_record_raw": e_rec,
                    "east_result_icon": e_gif or None,
                    "west_sumodb_id": w_sdb,
                    "west_rank": w_rank,
                    "west_shikona": w_sh,
                    "west_record_raw": w_rec,
                    "west_result_icon": w_gif or None,
                    "winner_side": winner_side,
                    "is_fusensho": is_fusen,
                    "kimarite_raw": kim_raw,
                    "youtube_url": youtube_url,
                }
            )

    return {"basho_id": basho_id, "day_param": day_param, "bout_date": bout_date, "bouts": bouts}


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--db", default="data/sumo.db")
    ap.add_argument("--raw-dir", default="data/raw_html")
    ap.add_argument("--images-dir", default="data/images")
    ap.add_argument("--delay", type=float, default=0.18)
    ap.add_argument("--workers", type=int, default=4)
    ap.add_argument("--min-basho", default="195801")
    ap.add_argument("--max-basho", default="201211")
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

    # Load lookup maps
    sdb_to_rid: Dict[int, Tuple[int, Optional[int]]] = {
        int(r[0]): (int(r[1]), int(r[2]) if r[2] is not None else None)
        for r in conn.execute("SELECT sumodb_id, id, nsk_id FROM rikishi WHERE sumodb_id IS NOT NULL").fetchall()
    }
    kim_lut = build_kimarite_lookup(conn)
    basho_starts = {
        r["basho_id"]: r["start_date"]
        for r in conn.execute("SELECT basho_id, start_date FROM basho WHERE start_date IS NOT NULL").fetchall()
    }

    # Build target (basho_id, day_param) list
    basho_rows = conn.execute(
        """
        SELECT basho_id FROM basho
        WHERE basho_id >= ? AND basho_id <= ?
        ORDER BY basho_id DESC
        """,
        (args.min_basho, args.max_basho),
    ).fetchall()
    bashos = [r[0] for r in basho_rows]

    playoff_bashos = {
        r[0]
        for r in conn.execute(
            """
            SELECT DISTINCT basho_id FROM all_time_yusho WHERE has_playoff = 1
            UNION
            SELECT DISTINCT basho_id FROM banzuke WHERE award_marks LIKE '%同%'
            """
        ).fetchall()
    }

    tasks: List[Tuple[str, int]] = []
    for bid in bashos:
        for d in range(1, 16):
            tasks.append((bid, d))
        if bid in playoff_bashos:
            tasks.append((bid, 16))

    done = {
        r[0]
        for r in conn.execute(
            "SELECT task_key FROM phase5_scan_state WHERE task_key LIKE 'sumodb_tk:%' AND status='done'"
        ).fetchall()
    }
    todo = [(bid, d) for bid, d in tasks if f"sumodb_tk:{bid}:{d}" not in done]
    print(
        f"[SumoDB Torikumi] bashos={len(bashos)} ({args.min_basho}..{args.max_basho}), "
        f"total_days={len(tasks)}, done={len(done)}, todo={len(todo)}",
        flush=True,
    )

    def _fetch_one(item: Tuple[str, int]) -> Tuple[str, int, Optional[Dict[str, Any]], Optional[str]]:
        bid, d = item
        url = f"{SUMODB_BASE}/Results.aspx?b={bid}&d={d}&l=j"
        try:
            st, html_c = client.fetch_html(
                url, cache_rel_path=f"sumodb/results/{bid}_d{d:02d}.html.gz", global_pacing=True
            )
            if st != 200 or not html_c:
                return bid, d, None, f"http_{st}"
            parsed = parse_results_page(bid, d, html_c)
            return bid, d, parsed, None
        except Exception as e:
            return bid, d, None, str(e)

    ts = now_iso()
    total_bouts = 0
    yt_bouts = 0
    errors = 0
    unmapped_kim: Dict[str, int] = {}

    with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as ex:
        futs = [ex.submit(_fetch_one, item) for item in todo]
        for idx, fut in enumerate(concurrent.futures.as_completed(futs), 1):
            bid, d, parsed, err = fut.result()
            if err or parsed is None:
                errors += 1
                conn.execute(
                    """
                    INSERT INTO phase5_scan_state(task_key, status, item_count, note, updated_at)
                    VALUES (?, 'error', 0, ?, ?)
                    ON CONFLICT(task_key) DO UPDATE SET status='error', note=excluded.note, updated_at=excluded.updated_at
                    """,
                    (f"sumodb_tk:{bid}:{d}", (err or "err")[:200], ts),
                )
                continue

            bouts = parsed["bouts"]
            # Fallback bout_date from basho.start_date if h2 didn't parse
            fallback_date = None
            sd = basho_starts.get(bid)
            if sd and len(sd) == 10:
                try:
                    dt0 = datetime.date.fromisoformat(sd)
                    fallback_date = (dt0 + datetime.timedelta(days=min(d - 1, 14))).isoformat()
                except ValueError:
                    pass

            batch_rows = []
            for b in bouts:
                e_rid, e_nsk = sdb_to_rid.get(b["east_sumodb_id"], (None, None)) if b["east_sumodb_id"] else (None, None)
                w_rid, w_nsk = sdb_to_rid.get(b["west_sumodb_id"], (None, None)) if b["west_sumodb_id"] else (None, None)
                if b["winner_side"] == "east":
                    win_rid, win_nsk, win_sdb = e_rid, e_nsk, b["east_sumodb_id"]
                elif b["winner_side"] == "west":
                    win_rid, win_nsk, win_sdb = w_rid, w_nsk, b["west_sumodb_id"]
                else:
                    win_rid, win_nsk, win_sdb = None, None, None

                kim_id = None
                kim_name = b["kimarite_raw"]
                kim_en = None
                if kim_name:
                    mapped_nm = KIMARITE_ALIASES.get(kim_name, kim_name)
                    hit = kim_lut.get(mapped_nm) or kim_lut.get(normalize_search_text(mapped_nm))
                    if hit:
                        kim_id, kim_name, kim_en = hit
                    else:
                        unmapped_kim[kim_name] = unmapped_kim.get(kim_name, 0) + 1
                elif b["is_fusensho"]:
                    hit = kim_lut.get("不戦勝")
                    if hit:
                        kim_id, kim_name, kim_en = hit

                if b["youtube_url"]:
                    yt_bouts += 1

                batch_rows.append(
                    (
                        b["basho_id"], None, b["division_code"], b["division_name"],
                        b["day"], b["bout_date"] or fallback_date, b["is_playoff"], b["bout_order"],
                        e_rid, e_nsk, b["east_sumodb_id"], None, b["east_rank"], b["east_shikona"],
                        b["east_record_raw"], b["east_result_icon"], None,
                        w_rid, w_nsk, b["west_sumodb_id"], None, b["west_rank"], b["west_shikona"],
                        b["west_record_raw"], b["west_result_icon"], None,
                        b["winner_side"], win_rid, win_nsk, win_sdb,
                        b["is_fusensho"], kim_id, kim_name, kim_en,
                        None, b["youtube_url"], "sumodb", ts,
                    )
                )

            if batch_rows:
                conn.executemany(
                    """
                    INSERT INTO torikumi (
                        basho_id, official_basho_id, division_code, division_name,
                        day, bout_date, is_playoff, bout_order,
                        east_rikishi_id, east_nsk_id, east_sumodb_id, east_profile_url,
                        east_rank, east_shikona, east_record_raw, east_result_icon, east_result_alt,
                        west_rikishi_id, west_nsk_id, west_sumodb_id, west_profile_url,
                        west_rank, west_shikona, west_record_raw, west_result_icon, west_result_alt,
                        winner_side, winner_rikishi_id, winner_nsk_id, winner_sumodb_id,
                        is_fusensho, kimarite_id, kimarite_name, kimarite_en,
                        pdf_url, youtube_url, data_source, updated_at
                    )
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                    ON CONFLICT(basho_id, division_code, day, is_playoff, bout_order) DO UPDATE SET
                        bout_date = COALESCE(excluded.bout_date, torikumi.bout_date),
                        east_rikishi_id = COALESCE(excluded.east_rikishi_id, torikumi.east_rikishi_id),
                        west_rikishi_id = COALESCE(excluded.west_rikishi_id, torikumi.west_rikishi_id),
                        winner_rikishi_id = COALESCE(excluded.winner_rikishi_id, torikumi.winner_rikishi_id),
                        kimarite_id = COALESCE(excluded.kimarite_id, torikumi.kimarite_id),
                        kimarite_name = COALESCE(excluded.kimarite_name, torikumi.kimarite_name),
                        kimarite_en = COALESCE(excluded.kimarite_en, torikumi.kimarite_en),
                        youtube_url = COALESCE(excluded.youtube_url, torikumi.youtube_url),
                        updated_at = excluded.updated_at
                    WHERE torikumi.data_source != 'official'
                    """,
                    batch_rows,
                )
            total_bouts += len(batch_rows)
            conn.execute(
                """
                INSERT INTO phase5_scan_state(task_key, status, item_count, note, updated_at)
                VALUES (?, 'done', ?, ?, ?)
                ON CONFLICT(task_key) DO UPDATE SET status='done', item_count=excluded.item_count,
                    note=excluded.note, updated_at=excluded.updated_at
                """,
                (f"sumodb_tk:{bid}:{d}", len(batch_rows), parsed["bout_date"] or "", ts),
            )

            if idx % 150 == 0:
                conn.commit()
                print(
                    f"  torikumi progress: {idx}/{len(todo)} (bouts={total_bouts}, yt={yt_bouts}, err={errors}, 429={client.stats['rate_limits_429']})",
                    flush=True,
                )

    conn.commit()
    set_meta(conn, "phase5d_sumodb_torikumi_completed_at", now_iso())
    conn.commit()
    print(
        f"[SumoDB Torikumi] ALL DONE in {time.time() - t0:.1f}s | bouts={total_bouts}, yt={yt_bouts}, err={errors} | HTTP stats: {client.stats}",
        flush=True,
    )
    if unmapped_kim:
        top_unm = sorted(unmapped_kim.items(), key=lambda x: -x[1])[:30]
        print(f"  [Info] Unmapped historic kimarite strings ({len(unmapped_kim)} distinct): {top_unm}", flush=True)


if __name__ == "__main__":
    main()
