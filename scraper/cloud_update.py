"""Direct Release-DB Cloud Incremental Updater & Patch Publisher (grandsumo_patch_v1).

Runs directly against `data/release/sumo_release.db` (68 MB gzipped on GitHub Releases)
using ONLY Python 3 standard library — designed for daily automated GitHub Actions runs
as well as 1-command local updates.

Updates BOTH Torikumi AND non-Torikumi data:
  1. Auto-discovers latest basho from SumoDB Banzuke.aspx & Results.aspx
  2. Full 8-division Banzuke + rank deltas + hoshi stars + height/weight + awards
  3. Per-basho Kaimei (改名) / Shindeshi (新弟子) / Intai (引退)
  4. Live daily Torikumi (all 6 divisions, days 1..latest + d=16 playoff) with bout_date
  5. All-time Yusho (6 divisions) & Sansho (三賞)
  6. Sumo-API basho enrichment (venue_en, ISO dates) & active rikishi measurements/history
  7. Official JSA (sumo.or.jp) Heya & Active Roster refresh (on Sundays / new basho / --include-heya)
  8. Rebuilds FTS5 index & exports compact `grandsumo_patch_v1` .json.gz ONLY when data changed
"""
from __future__ import annotations

import argparse
import concurrent.futures
import datetime
import gzip
import hashlib
import json
import re
import sqlite3
import sys
import time
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any, Dict, List, Optional, Set, Tuple

sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_release import _build_fts_tokens, compress_db_gz, sha256_file
from jp_utils import clean_text, kanji_to_int, normalize_search_text, parse_jp_basho, strip_tags
from rikishi_utils import DIVISION_CODE_TO_NAME
from scrape_sumodb_banzuke import _extract_rikishi_link, _parse_td_list, parse_banzuke_page

SUMODB_BASE = "https://sumodb.sumogames.de"
SUMO_API_BASE = "https://sumo-api.com/api"
JSA_BASE = "https://www.sumo.or.jp"
UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/126.0 Safari/537.36"


def now_iso() -> str:
    return datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def http_get_text(url: str, timeout: int = 25, retries: int = 3) -> str:
    last_err: Optional[Exception] = None
    for attempt in range(retries):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": UA, "Accept-Language": "ja,en;q=0.8"})
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                raw = resp.read()
                charset = resp.headers.get_content_charset() or "utf-8"
                return raw.decode(charset, errors="replace")
        except Exception as e:
            last_err = e
            if attempt + 1 < retries:
                time.sleep(1.5 * (attempt + 1))
    raise RuntimeError(f"HTTP fetch failed for {url}: {last_err}")


def http_post_form_text(
    url: str,
    form: Dict[str, str],
    timeout: int = 25,
    retries: int = 3,
    referer: Optional[str] = None,
) -> str:
    body = urllib.parse.urlencode(form).encode("utf-8")
    headers = {
        "User-Agent": UA,
        "Accept-Language": "ja,en;q=0.8",
        "Content-Type": "application/x-www-form-urlencoded",
    }
    if referer:
        headers["Referer"] = referer
    last_err: Optional[Exception] = None
    for attempt in range(retries):
        try:
            req = urllib.request.Request(url, data=body, headers=headers)
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                raw = resp.read()
                charset = resp.headers.get_content_charset() or "utf-8"
                return raw.decode(charset, errors="replace")
        except Exception as e:
            last_err = e
            if attempt + 1 < retries:
                time.sleep(1.2 * (attempt + 1))
    raise RuntimeError(f"HTTP POST failed for {url}: {last_err}")


_MONTH_VENUE_JP = {
    1: "両国国技館(東京)",
    3: "エディオンアリーナ大阪(大阪)",
    5: "両国国技館(東京)",
    7: "IGアリーナ(名古屋)",
    9: "両国国技館(東京)",
    11: "福岡国際センター(福岡)",
}
_MONTH_SEASON_SHORT = {1: "初", 3: "春", 5: "夏", 7: "名古屋", 9: "秋", 11: "九州"}


def _format_sumodb_label_from_id(basho_id: str) -> str:
    yr, mo = int(basho_id[:4]), int(basho_id[4:6])
    reiwa = yr - 2018
    era = f"令和{'元' if reiwa == 1 else reiwa}" if reiwa >= 1 else f"{yr}年"
    return f"{era}{_MONTH_SEASON_SHORT.get(mo, f'{mo}月')}"


def _format_jp_date_range(start_iso: Optional[str], end_iso: Optional[str]) -> Optional[str]:
    if not start_iso or not end_iso or len(start_iso) < 10 or len(end_iso) < 10:
        return None
    try:
        sy, sm, sd = int(start_iso[:4]), int(start_iso[5:7]), int(start_iso[8:10])
        ey, em, ed = int(end_iso[:4]), int(end_iso[5:7]), int(end_iso[8:10])
        s_era = f"令和{'元' if sy == 2019 else sy - 2018}" if sy >= 2019 else f"{sy}"
        e_era = f"令和{'元' if ey == 2019 else ey - 2018}" if ey >= 2019 else f"{ey}"
        return f"{s_era}年{sm}月{sd}日 ～ {e_era}年{em}月{ed}日"
    except Exception:
        return None


def _parse_kanji_rank_num(s: str) -> int:
    s = clean_text(s)
    if not s or s == "筆頭":
        return 1
    if s.isdigit():
        return int(s)
    if "百" in s:
        p = s.split("百", 1)
        hundreds = (kanji_to_int(p[0]) or 1) if p[0] else 1
        rem = (kanji_to_int(p[1]) or 0) if p[1] else 0
        return hundreds * 100 + rem
    return kanji_to_int(s) or 1


def _parse_jsa_rank(full_rank: str, div_code: int) -> Tuple[str, str, str, int]:
    """Parse JSA rank like '東前頭筆頭' / '西大関' / '張出西大関' / '東横綱大関' -> (side, rank_name, rank_short, num)."""
    s = clean_text(full_rank)
    if s.startswith("張出"):
        s = s[2:].strip()
    side = "west" if s.startswith("西") else "east"
    rank_name = s[1:] if s[:1] in ("東", "西") else s
    if rank_name.startswith("張出"):
        rank_name = rank_name[2:].strip()
    for sanyaku in ("横綱大関", "横綱", "大関", "関脇", "小結"):
        if rank_name.startswith(sanyaku):
            return side, sanyaku, sanyaku, 1
    prefixes = [
        ("前頭", "前"),
        ("十両", "十"),
        ("幕下", "下"),
        ("三段目", "三"),
        ("序二段", "二"),
        ("序ノ口", "口"),
    ]
    for pref, short_p in prefixes:
        if rank_name.startswith(pref):
            rest = rank_name[len(pref):].replace("枚目", "").strip()
            if "付出" in rest:
                if "最下位" in rest:
                    num = 61 if div_code == 3 else (91 if div_code == 4 else 99)
                    return side, rank_name, f"{short_p}付出", num
                if "百" in rest and div_code == 4:
                    return side, rank_name, f"{short_p}100付", 100
                if "十五" in rest:
                    return side, rank_name, f"{short_p}15付", 15
                if "九十" in rest:
                    return side, rank_name, f"{short_p}90付", 90
                if "十" in rest:
                    return side, rank_name, f"{short_p}10付", 10
                num = _parse_kanji_rank_num(re.sub(r"格?付出.*$", "", rest))
                return side, rank_name, f"{short_p}{num}付", num
            num = _parse_kanji_rank_num(rest)
            return side, rank_name, f"{short_p}{num}", num
    fallback_short = {1: "前", 2: "十", 3: "下", 4: "三", 5: "二", 6: "口"}.get(div_code, "")
    return side, rank_name, f"{fallback_short}1", 1


def _norm_shikona_glyphs(s: Optional[str]) -> str:
    if not s:
        return ""
    cleaned = s.replace("\ufeff", "").replace("濵", "浜").replace("\U00020BB7", "吉")
    return normalize_search_text(cleaned)


def _base_shikona(s: Optional[str]) -> str:
    if not s:
        return ""
    cleaned = re.sub(r"\([^)]*\)|（[^）]*）", "", s.replace("\ufeff", "")).strip()
    if not cleaned:
        return ""
    return re.split(r"[\s\u3000]+", cleaned)[0].strip()


def _append_shikona_to_history_str(existing: Optional[str], old_base: Optional[str], new_token: str) -> Optional[str]:
    clean_new = new_token.replace("\ufeff", "").strip()
    new_b = _base_shikona(clean_new)
    if not new_b:
        return existing
    old_b = _base_shikona(old_base) if old_base else ""
    cur = (existing or "").replace("\ufeff", "").strip()
    if not cur:
        if old_b and _norm_shikona_glyphs(old_b) != _norm_shikona_glyphs(new_b):
            return f"{old_b} → {clean_new}"
        return clean_new
    last_tok = cur.split("→")[-1].strip()
    last_b = _base_shikona(last_tok)
    if _norm_shikona_glyphs(last_b) == _norm_shikona_glyphs(new_b):
        return cur
    return f"{cur} → {clean_new}"


def _append_shikona_history_db(
    conn: sqlite3.Connection,
    rid: int,
    basho_id: str,
    old_base: Optional[str],
    new_base: str,
    kana: Optional[str] = None,
    full_new_shikona: Optional[str] = None,
) -> None:
    clean_new = _base_shikona(new_base)
    if not clean_new:
        return
    clean_old = _base_shikona(old_base) if old_base else None
    if clean_old and _norm_shikona_glyphs(clean_old) == _norm_shikona_glyphs(clean_new):
        return
    row = conn.execute(
        "SELECT shikona, shikona_history, shikona_history_sumodb FROM rikishi WHERE id = ?",
        (rid,),
    ).fetchone()
    if row:
        cur_sh = str(row["shikona"] or "").strip()
        cur_hist = row["shikona_history"]
        cur_hist_sdb = row["shikona_history_sumodb"]
        full_new = (full_new_shikona or "").strip()
        if not full_new:
            parts = re.split(r"[\s\u3000]+", cur_sh, maxsplit=1)
            if parts and _norm_shikona_glyphs(parts[0]) == _norm_shikona_glyphs(clean_new):
                full_new = cur_sh
            elif len(parts) == 2 and parts[1].strip():
                full_new = f"{clean_new} {parts[1].strip()}"
            else:
                full_new = clean_new
        upd_hist = _append_shikona_to_history_str(cur_hist, clean_old, clean_new)
        upd_hist_sdb = (
            _append_shikona_to_history_str(cur_hist_sdb, clean_old, full_new)
            if cur_hist_sdb and str(cur_hist_sdb).strip()
            else None
        )
        if upd_hist != cur_hist or upd_hist_sdb != cur_hist_sdb:
            conn.execute(
                """
                UPDATE rikishi SET
                    shikona_history = COALESCE(?, shikona_history),
                    shikona_history_sumodb = COALESCE(?, shikona_history_sumodb)
                WHERE id = ?
                """,
                (upd_hist, upd_hist_sdb, rid),
            )
    conn.execute(
        """
        INSERT INTO rikishi_shikona_history (rikishi_id, basho_id, shikona_jp, shikona_kana, old_shikona_jp)
        VALUES (?, ?, ?, ?, ?)
        ON CONFLICT(rikishi_id, basho_id) DO UPDATE SET
            shikona_jp=excluded.shikona_jp,
            shikona_kana=COALESCE(excluded.shikona_kana, rikishi_shikona_history.shikona_kana),
            old_shikona_jp=COALESCE(excluded.old_shikona_jp, rikishi_shikona_history.old_shikona_jp)
        """,
        (rid, basho_id, clean_new, kana, clean_old),
    )


def _rank_tier_and_norm(div_code: int, rank_value: Optional[int], rank_name: str) -> Tuple[int, int]:
    rn = re.sub(r"^[東西張出]+", "", clean_text(rank_name or "")).strip()
    if rn == "番付外" or (rank_value is not None and rank_value >= 1200) or div_code > 6:
        return 12, 99999
    if div_code == 1:
        rv = int(rank_value) if rank_value is not None else 599
        if rv < 200 or "横" in rn:
            return 1, 1000
        if rv < 300 or "大関" in rn:
            return 2, 2000
        if rv < 400 or "関脇" in rn:
            return 3, 3000
        if rv < 500 or "小結" in rn:
            return 4, 4000
        return 5, 5000 + max(1, rv - 500)
    tier = div_code + 4
    if "最下位格付出" in rn:
        return tier, (7061 if div_code == 3 else 8091 if div_code == 4 else tier * 1000 + 99)
    if "百枚目格付出" in rn and div_code == 4:
        return tier, 8100
    rv = int(rank_value) if rank_value is not None else 9999
    base_v = (div_code + 4) * 100
    if "付出" in rn and div_code in (3, 4) and rv < base_v:
        return tier, tier * 1000 + (rv % 100)
    if div_code == 2 and rv >= 700:
        num = _parse_kanji_rank_num(rn.replace("十両", "").replace("枚目", ""))
        return tier, 6000 + num
    if rv > base_v and rv < base_v + 300:
        return tier, tier * 1000 + (rv - base_v)
    rest = re.sub(r"^(十両|幕下|三段目|序二段|序ノ口|序の口)", "", rn).replace("枚目", "").strip()
    return tier, tier * 1000 + _parse_kanji_rank_num(rest)


def _format_sumodb_highest_rank(div_code: int, rank_name: str, rank_value: Optional[int]) -> str:
    clean_rn = re.sub(r"^[東西張出]+", "", clean_text(rank_name or "")).strip()
    tier, norm = _rank_tier_and_norm(div_code, rank_value, clean_rn)
    if tier == 1:
        return "横綱"
    if tier == 2:
        return "大関"
    if tier == 3:
        return "関脇"
    if tier == 4:
        return "小結"
    pref = {5: "前頭", 6: "十両", 7: "幕下", 8: "三段目", 9: "序二段", 10: "序ノ口"}.get(tier)
    if pref:
        return f"{pref} {max(1, norm - tier * 1000)}"
    return clean_rn or rank_name


def _parse_rank_str_tier_norm(raw: Optional[str]) -> Tuple[int, int]:
    if not raw:
        return 99, 99999
    s = re.sub(r"^[東西張出]+", "", clean_text(raw)).strip()
    s = re.sub(r"^第\d+代", "", s).strip()
    if "横綱" in s:
        return 1, 1000
    if "大関" in s:
        return 2, 2000
    if "関脇" in s:
        return 3, 3000
    if "小結" in s:
        return 4, 4000
    if "番付外" in s or "前相" in s:
        return 12, 99999
    if "付出" in s:
        return 11, 99999
    for pref, tier in (
        ("前頭", 5), ("前", 5), ("十両", 6), ("十", 6), ("幕下", 7), ("下", 7),
        ("三段目", 8), ("三", 8), ("序二段", 9), ("二", 9), ("序ノ口", 10), ("序の口", 10), ("口", 10),
    ):
        if s.startswith(pref):
            rest = s[len(pref):].replace("枚目", "").strip()
            m_d = re.match(r"^(\d+)", rest)
            num = int(m_d.group(1)) if m_d else _parse_kanji_rank_num(rest)
            return tier, tier * 1000 + max(1, num)
    return 99, 99999


def discover_jsa_latest_basho() -> Tuple[Optional[str], Optional[str]]:
    """Discover the latest officially announced basho directly from JSA public SSR topics page."""
    try:
        html = http_get_text(f"{JSA_BASE}/ResultBanzuke/topics/", timeout=15, retries=2)
        m = re.search(r"<p[^>]*class=['\"]mdDate['\"][^>]*>(.*?)</p>", html, re.S | re.I)
        label = strip_tags(m.group(1)) if m else ""
        bid = parse_jp_basho(label)
        if bid:
            return bid, label
    except Exception as e:
        print(f"[CloudUpdate] Info: JSA topics discovery skipped ({e})", flush=True)
    return None, None


def _extract_selected_basho(html: str) -> Tuple[Optional[str], Optional[str]]:
    m_sel = re.search(r"<select[^>]*id=['\"]xbasho['\"][^>]*>(.*?)</select>", html, re.S | re.I)
    scope = m_sel.group(1) if m_sel else html
    m = re.search(r"<option[^>]*value=['\"]?(\d{6})['\"]?[^>]*selected[^>]*>(.*?)</option>", scope, re.S | re.I)
    if not m:
        m = re.search(r"<option[^>]*selected[^>]*value=['\"]?(\d{6})['\"]?[^>]*>(.*?)</option>", scope, re.S | re.I)
    if not m:
        return None, None
    return m.group(1), clean_text(m.group(2))


def discover_latest_state() -> Tuple[str, Optional[str], int, bool, Optional[str], Optional[str], Optional[str]]:
    """Query BOTH JSA official SSR & SumoDB to find the truly latest basho_id and match day."""
    jsa_basho, jsa_name_jp = discover_jsa_latest_basho()

    bz_basho, bz_label = None, None
    res_basho, res_label, res_day, has_playoff_opt, res_html = None, None, 0, False, None
    try:
        bz_html = http_get_text(f"{SUMODB_BASE}/Banzuke.aspx?l=j")
        bz_basho, bz_label = _extract_selected_basho(bz_html)
        time.sleep(0.35)
        res_html = http_get_text(f"{SUMODB_BASE}/Results.aspx?l=j")
        res_basho, res_label = _extract_selected_basho(res_html)
        m_rd = re.search(r"<select[^>]*id=['\"]xday['\"][^>]*>(.*?)</select>", res_html, re.S | re.I)
        res_day = 15
        if m_rd:
            day_sel = m_rd.group(1)
            has_playoff_opt = bool(re.search(r"value=['\"]?16['\"]?", day_sel))
            md = re.search(r"<option[^>]*value=['\"]?(\d+)['\"]?[^>]*selected", day_sel, re.I)
            if not md:
                md = re.search(r"<option[^>]*selected[^>]*value=['\"]?(\d+)['\"]?", day_sel, re.I)
            if md:
                res_day = int(md.group(1))
    except Exception as e:
        print(f"[CloudUpdate] Warning: SumoDB discovery failed ({e}); relying on JSA official.", flush=True)

    candidates = [x for x in (jsa_basho, bz_basho, res_basho) if x]
    if not candidates:
        raise RuntimeError("Failed to discover latest basho_id from JSA or SumoDB")
    latest_basho = max(candidates)
    latest_label = (
        bz_label if latest_basho == bz_basho and bz_label
        else (res_label if latest_basho == res_basho and res_label else _format_sumodb_label_from_id(latest_basho))
    )
    return (
        latest_basho,
        latest_label,
        (res_day if res_basho == latest_basho else 0),
        (has_playoff_opt if res_basho == latest_basho else False),
        (res_html if res_basho == latest_basho else None),
        jsa_basho,
        jsa_name_jp,
    )


def _resolve_or_create_rikishi(
    conn: sqlite3.Connection,
    sdb_to_rid: Dict[int, int],
    heya_to_id: Dict[str, int],
    sdb_id: int,
    shikona: str,
    tip: Optional[Dict[str, Optional[str]]] = None,
    university: Optional[str] = None,
) -> int:
    tip = tip or {}
    rid = sdb_to_rid.get(sdb_id)
    if rid is not None:
        updates: Dict[str, Any] = {}
        row = conn.execute(
            "SELECT shikona, shikona_kana, university, birth_date, debut_basho, intai_basho FROM rikishi WHERE id = ?",
            (rid,),
        ).fetchone()
        if row:
            if not row["shikona_kana"] and tip.get("kana"):
                updates["shikona_kana"] = tip["kana"]
            if university and not row["university"]:
                updates["university"] = university
            if tip.get("birth_date") and not row["birth_date"]:
                updates["birth_date"] = tip["birth_date"]
            if tip.get("debut_basho") and not row["debut_basho"]:
                updates["debut_basho"] = tip["debut_basho"]
            if tip.get("intai_basho") and not row["intai_basho"]:
                updates["intai_basho"] = tip["intai_basho"]
            if updates:
                set_sql = ", ".join(f"{k} = ?" for k in updates)
                conn.execute(f"UPDATE rikishi SET {set_sql} WHERE id = ?", (*updates.values(), rid))
        return rid

    heya_name = tip.get("heya")
    heya_id = heya_to_id.get(heya_name) if heya_name else None
    # Reconcile against any active JSA-first rikishi row (sumodb_id IS NULL) so SumoDB enrichment never duplicates rookies
    norm_s = normalize_search_text(shikona)
    if norm_s:
        cands = conn.execute(
            """
            SELECT id, heya_name, shikona FROM rikishi
            WHERE sumodb_id IS NULL AND is_retired = 0
              AND (data_source IN ('live_sumodb', 'jsa')
                   OR (current_rank IS NOT NULL AND current_rank != '')
                   OR (debut_basho IS NOT NULL AND debut_basho >= '202001'))
              AND (shikona_search = ? OR shikona = ? OR shikona LIKE ?)
            """,
            (norm_s, shikona, f"{shikona} %"),
        ).fetchall()
        clean_h = clean_text(heya_name).removesuffix("部屋") if heya_name else ""
        compatible = [
            c_row for c_row in cands
            if (not clean_h)
            or (not clean_text(c_row["heya_name"] or "").removesuffix("部屋"))
            or (clean_text(c_row["heya_name"] or "").removesuffix("部屋") == clean_h)
        ]
        matched_rid = int(compatible[0]["id"]) if len(compatible) == 1 else None
        if matched_rid is not None:
            conn.execute("UPDATE rikishi SET sumodb_id = ? WHERE id = ?", (sdb_id, matched_rid))
            sdb_to_rid[sdb_id] = matched_rid
            return matched_rid

    is_ret = 1 if tip.get("intai_basho") else 0
    cur = conn.execute(
        """
        INSERT INTO rikishi (
            sumodb_id, data_source, is_retired,
            shikona, shikona_search, shikona_kana,
            heya_id, heya_name, university,
            birth_date_raw, birth_date, shusshin,
            height_cm, weight_kg,
            debut_basho, intai_basho, highest_rank
        )
        VALUES (?, 'sumodb', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """,
        (
            sdb_id, is_ret,
            shikona, normalize_search_text(shikona), tip.get("kana"),
            heya_id, heya_name, university,
            tip.get("birth_date_raw"), tip.get("birth_date"), tip.get("shusshin"),
            tip.get("height_cm"), tip.get("weight_kg"),
            tip.get("debut_basho"), tip.get("intai_basho"), tip.get("highest_rank"),
        ),
    )
    rid = int(cur.lastrowid)
    sdb_to_rid[sdb_id] = rid
    return rid


def _fetch_jsa_division_rows(div_code: int) -> List[Dict[str, Any]]:
    """Fetch all official active ranked wrestlers in one division from JSA public SSR search form."""
    entries: List[Dict[str, Any]] = []
    seen_nsk: Set[int] = set()
    page = 1
    while page <= 8:
        html = http_post_form_text(
            f"{JSA_BASE}/ResultRikishiData/search/",
            {"kakuzuke_id": str(div_code), "pref_id": "", "p": str(page), "v": "50"},
            timeout=20,
            retries=3,
        )
        page_count = 0
        for tr_m in re.finditer(r"<tr[^>]*>(.*?)</tr>", html, re.S | re.I):
            tr = tr_m.group(1)
            pm = re.search(r"/ResultRikishiData/profile/(\d+)/", tr)
            if not pm:
                continue
            nsk_id = int(pm.group(1))
            if nsk_id in seen_nsk:
                continue
            seen_nsk.add(nsk_id)
            rm = re.search(r"<th[^>]*>(.*?)</th>", tr, re.S | re.I)
            full_rank = strip_tags(rm.group(1)) if rm else ""
            nm = re.search(r"<span[^>]*fntB[^>]*>(.*?)</span>", tr, re.S | re.I)
            shikona = strip_tags(nm.group(1)) if nm else ""
            km = re.search(r"<br\s*/?>\s*\(([^)]+)\)", tr, re.I)
            kana = clean_text(km.group(1)) if km else None
            pf = re.search(r"pref_id=(\d+)[^>]*>([^<]+)<", tr)
            pref_id = int(pf.group(1)) if pf else None
            pref_name = clean_text(pf.group(2)) if pf else None
            hy = re.search(r"/ResultRikishiDataSumoBeya/detail/(\d+)/[^>]*>([^<]+)<", tr)
            heya_id = int(hy.group(1)) if hy else None
            heya_name = clean_text(hy.group(2)) if hy else None
            if not full_rank or not shikona:
                continue
            entries.append({
                "division_code": div_code,
                "nsk_id": nsk_id,
                "full_rank_name": full_rank,
                "shikona": shikona,
                "kana": kana,
                "pref_id": pref_id,
                "pref_name": pref_name,
                "heya_id": heya_id,
                "heya_name": heya_name,
            })
            page_count += 1
        if page_count < 50:
            break
        page += 1
    return entries


def update_banzuke_from_jsa(
    conn: sqlite3.Connection,
    basho_id: str,
    jsa_name_jp: Optional[str],
    heya_to_id: Dict[str, int],
) -> Set[int]:
    """Fetch official first-hand 6-division Banzuke + Kaimei directly from JSA (sumo.or.jp) SSR pages."""
    touched_rids: Set[int] = set()
    div_results: Dict[int, List[Dict[str, Any]]] = {}
    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
        futs = {pool.submit(_fetch_jsa_division_rows, d): d for d in range(1, 7)}
        for fut in concurrent.futures.as_completed(futs):
            d = futs[fut]
            div_results[d] = fut.result()

    total_rows = sum(len(v) for v in div_results.values())
    if (
        total_rows < 400
        or len(div_results.get(1, [])) < 30
        or len(div_results.get(2, [])) < 20
        or any(not div_results.get(d) for d in range(1, 7))
    ):
        print(f"[CloudUpdate] Warning: JSA banzuke incomplete (total={total_rows}); skipping commit.", flush=True)
        return touched_rids

    yr, mo = int(basho_id[:4]), int(basho_id[4:6])
    title_jp = jsa_name_jp or f"{yr}年{mo}月場所"
    sumodb_label = _format_sumodb_label_from_id(basho_id)
    venue_jp = _MONTH_VENUE_JP.get(mo)

    existing_basho = conn.execute("SELECT 1 FROM basho WHERE basho_id = ?", (basho_id,)).fetchone()
    if existing_basho:
        conn.execute(
            """
            UPDATE basho SET
                name_jp = COALESCE(NULLIF(?, ''), name_jp),
                sumodb_label = COALESCE(sumodb_label, ?),
                venue_jp = COALESCE(venue_jp, ?)
            WHERE basho_id = ?
            """,
            (title_jp, sumodb_label, venue_jp, basho_id),
        )
    else:
        conn.execute(
            """
            INSERT INTO basho (basho_id, year, month, name_jp, sumodb_label, venue_jp)
            VALUES (?, ?, ?, ?, ?, ?)
            """,
            (basho_id, yr, mo, title_jp, sumodb_label, venue_jp),
        )

    nsk_to_row: Dict[int, Dict[str, Any]] = {}
    for r in conn.execute("SELECT id, nsk_id, shikona, shikona_kana FROM rikishi WHERE nsk_id IS NOT NULL").fetchall():
        nsk_to_row[int(r["nsk_id"])] = dict(r)

    prev_row = conn.execute("SELECT MAX(basho_id) FROM banzuke WHERE basho_id < ?", (basho_id,)).fetchone()
    prev_bid = prev_row[0] if prev_row else None
    prev_map: Dict[int, Tuple[int, Optional[int], str, Optional[str], Optional[str], Optional[str]]] = {}
    if prev_bid:
        for r in conn.execute(
            "SELECT rikishi_id, division_code, rank_value, COALESCE(rank_name, ''), side, rank_short_jp, record_raw FROM banzuke WHERE basho_id = ?",
            (prev_bid,),
        ).fetchall():
            prev_map[int(r[0])] = (int(r[1]), r[2], str(r[3] or ""), r[4], r[5], r[6])

    max_basho_in_db = conn.execute("SELECT MAX(basho_id) FROM basho").fetchone()[0] or basho_id
    is_latest_basho = basho_id >= max_basho_in_db
    div_name_to_rid: Dict[str, int] = {}

    for div_code in range(1, 7):
        rows = div_results.get(div_code, [])
        cur_order = 0
        last_base_rank = ""
        seen_sides: Set[str] = set()
        for item in rows:
            nsk_id = int(item["nsk_id"])
            side, rank_name, rank_short, num = _parse_jsa_rank(item["full_rank_name"], div_code)
            if rank_name != last_base_rank or side in seen_sides:
                cur_order += 1
                seen_sides = {side}
                last_base_rank = rank_name
            else:
                seen_sides.add(side)

            if div_code == 1:
                rv = (
                    100 + cur_order if rank_name in ("横綱", "横綱大関")
                    else 200 + cur_order if rank_name == "大関"
                    else 300 + cur_order if rank_name == "関脇"
                    else 400 + cur_order if rank_name == "小結"
                    else 500 + num
                )
            else:
                base_v = {2: 600, 3: 700, 4: 800, 5: 900, 6: 1000}[div_code]
                rv = base_v + num

            existing_r = nsk_to_row.get(nsk_id)
            jsa_name = item["shikona"]
            jsa_kana = item["kana"]
            heya_name = item["heya_name"]
            heya_id = item["heya_id"] or (heya_to_id.get(clean_text(heya_name)) if heya_name else None)

            # Reconcile ONLY genuinely recent/active Maezumo/SumoDB rookies (nsk_id IS NULL) — never pre-1958 historical ghosts!
            if existing_r is None:
                recent_cutoff = f"{int(basho_id[:4]) - 3}01"
                norm_j = normalize_search_text(jsa_name)
                if norm_j:
                    cands = conn.execute(
                        """
                        SELECT id, shikona, shikona_kana, heya_name FROM rikishi
                        WHERE nsk_id IS NULL AND is_retired = 0
                          AND (data_source IN ('live_sumodb', 'jsa')
                               OR (current_rank IS NOT NULL AND current_rank != '')
                               OR (debut_basho IS NOT NULL AND debut_basho >= ?))
                          AND (shikona_search = ? OR shikona = ? OR shikona LIKE ?)
                        """,
                        (recent_cutoff, norm_j, jsa_name, f"{jsa_name} %"),
                    ).fetchall()
                    clean_h = clean_text(heya_name).removesuffix("部屋") if heya_name else ""
                    compatible = [
                        c_row for c_row in cands
                        if (not clean_h)
                        or (not clean_text(c_row["heya_name"] or "").removesuffix("部屋"))
                        or (clean_text(c_row["heya_name"] or "").removesuffix("部屋") == clean_h)
                    ]
                    matched = compatible[0] if len(compatible) == 1 else None
                    if matched is not None:
                        m_rid = int(matched["id"])
                        conn.execute(
                            "UPDATE rikishi SET nsk_id = ?, official_profile_url = COALESCE(official_profile_url, ?) WHERE id = ?",
                            (nsk_id, f"/ResultRikishiData/profile/{nsk_id}/", m_rid),
                        )
                        existing_r = {"id": m_rid, "nsk_id": nsk_id, "shikona": matched["shikona"], "shikona_kana": matched["shikona_kana"]}
                        nsk_to_row[nsk_id] = existing_r

            if existing_r is not None:
                rid = int(existing_r["id"])
                ex_shikona = existing_r["shikona"] or ""
                ex_parts = ex_shikona.split(" ", 1)
                if _norm_shikona_glyphs(ex_parts[0]) == _norm_shikona_glyphs(jsa_name):
                    final_shikona = ex_shikona
                else:
                    # Shikona changed (改名): preserve given name suffix if present & append to shikona_history
                    final_shikona = f"{jsa_name} {ex_parts[1]}" if len(ex_parts) == 2 and ex_parts[1].strip() else jsa_name
                    conn.execute(
                        "UPDATE rikishi SET shikona = ?, shikona_search = ?, shikona_kana = COALESCE(?, shikona_kana) WHERE id = ?",
                        (final_shikona, normalize_search_text(final_shikona), jsa_kana, rid),
                    )
                    _append_shikona_history_db(conn, rid, basho_id, ex_parts[0], jsa_name, jsa_kana, final_shikona)
                    existing_r["shikona"] = final_shikona
            else:
                cur = conn.execute(
                    """
                    INSERT INTO rikishi (
                        nsk_id, data_source, official_profile_url, is_retired,
                        shikona, shikona_search, shikona_kana,
                        current_rank, heya_id, heya_name, shusshin, debut_basho, highest_rank
                    )
                    VALUES (?, 'jsa', ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        nsk_id,
                        f"/ResultRikishiData/profile/{nsk_id}/",
                        jsa_name,
                        normalize_search_text(jsa_name),
                        jsa_kana,
                        item["full_rank_name"],
                        heya_id,
                        heya_name,
                        item["pref_name"],
                        basho_id,
                        rank_name,
                    ),
                )
                rid = int(cur.lastrowid)
                final_shikona = jsa_name
                nsk_to_row[nsk_id] = {"id": rid, "nsk_id": nsk_id, "shikona": final_shikona, "shikona_kana": jsa_kana}

            touched_rids.add(rid)
            div_name_to_rid[jsa_name] = rid

            p_div, p_rv, p_rn, p_side, p_rank_s, p_rec = prev_map.get(rid, (0, None, "", None, None, None))
            prev_rank_disp = (f"{'東' if p_side == 'east' else '西'}{p_rank_s}" if p_rank_s and p_side in ("east", "west") else p_rank_s)
            if p_rv is None:
                mv, delta = "debut", None
            else:
                _, cur_norm = _rank_tier_and_norm(div_code, rv, rank_name)
                _, prv_norm = _rank_tier_and_norm(p_div, int(p_rv), p_rn)
                cur_slot = cur_norm * 2 + (1 if side == "west" else 0)
                prv_slot = prv_norm * 2 + (1 if p_side == "west" else 0)
                delta = prv_slot - cur_slot
                mv = "up" if delta > 0 else ("down" if delta < 0 else "same")

            conn.execute(
                """
                INSERT INTO banzuke (
                    basho_id, rikishi_id, division_code, side,
                    rank_name, full_rank_name, rank_short_jp, rank_order, rank_value,
                    shikona, shikona_kana, pref_id, pref_name, heya_name_at_basho,
                    prev_rank_jp, prev_record_raw, rank_movement, rank_delta
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(basho_id, rikishi_id) DO UPDATE SET
                    division_code=excluded.division_code,
                    side=excluded.side,
                    rank_name=excluded.rank_name,
                    full_rank_name=excluded.full_rank_name,
                    rank_short_jp=excluded.rank_short_jp,
                    rank_order=excluded.rank_order,
                    rank_value=excluded.rank_value,
                    shikona=excluded.shikona,
                    shikona_kana=COALESCE(excluded.shikona_kana, banzuke.shikona_kana),
                    pref_id=COALESCE(excluded.pref_id, banzuke.pref_id),
                    pref_name=COALESCE(excluded.pref_name, banzuke.pref_name),
                    heya_name_at_basho=COALESCE(excluded.heya_name_at_basho, banzuke.heya_name_at_basho),
                    prev_rank_jp=COALESCE(banzuke.prev_rank_jp, excluded.prev_rank_jp),
                    prev_record_raw=COALESCE(banzuke.prev_record_raw, excluded.prev_record_raw),
                    rank_movement=COALESCE(banzuke.rank_movement, excluded.rank_movement),
                    rank_delta=COALESCE(banzuke.rank_delta, excluded.rank_delta)
                """,
                (
                    basho_id, rid, div_code, side,
                    rank_name, item["full_rank_name"], rank_short, cur_order, rv,
                    final_shikona, jsa_kana, item["pref_id"], item["pref_name"], heya_name,
                    prev_rank_disp, p_rec, mv, delta,
                ),
            )

            if is_latest_basho:
                conn.execute(
                    """
                    UPDATE rikishi SET
                        current_rank = ?,
                        heya_id = COALESCE(?, heya_id),
                        heya_name = COALESCE(?, heya_name),
                        is_retired = 0
                    WHERE id = ?
                    """,
                    (item["full_rank_name"], heya_id, heya_name, rid),
                )

    # Self-compute is_new_highest_rank & is_division_debut from historical banzuke so JSA-only
    # cloud patches carry exact career-high red borders & 新 badges without waiting for SumoDB.
    hist_prior: Dict[int, Tuple[Optional[int], Optional[int]]] = {}
    for hr in conn.execute(
        """
        SELECT b.rikishi_id, b.division_code, b.rank_value, COALESCE(b.rank_name, '')
        FROM banzuke b
        WHERE b.basho_id < ? AND b.division_code BETWEEN 1 AND 6
          AND b.rikishi_id IN (SELECT rikishi_id FROM banzuke WHERE basho_id = ? AND division_code BETWEEN 1 AND 6)
        """,
        (basho_id, basho_id),
    ).fetchall():
        h_rid = int(hr[0])
        h_tier, h_norm = _rank_tier_and_norm(int(hr[1]), hr[2], str(hr[3] or ""))
        if h_tier > 10 or h_norm >= 99999:
            continue
        prev_n, prev_t = hist_prior.get(h_rid, (None, None))
        hist_prior[h_rid] = (
            h_norm if (prev_n is None or h_norm < prev_n) else prev_n,
            h_tier if (prev_t is None or h_tier < prev_t) else prev_t,
        )

    for br in conn.execute(
        "SELECT rikishi_id, division_code, rank_value, rank_name FROM banzuke WHERE basho_id = ? AND division_code BETWEEN 1 AND 6",
        (basho_id,),
    ).fetchall():
        rid, div_c, rv_raw, rname = int(br[0]), int(br[1]), br[2], str(br[3] or "")
        if "付出" in rname or rv_raw is None:
            continue
        cur_tier, cur_norm = _rank_tier_and_norm(div_c, int(rv_raw), rname)
        min_rv, min_t = hist_prior.get(rid, (None, None))
        is_new_hi = 1 if (min_rv is not None and cur_norm < int(min_rv)) else 0
        is_div_deb = 1 if (min_t is None or cur_tier < int(min_t)) else 0
        if is_new_hi or is_div_deb:
            conn.execute(
                """
                UPDATE banzuke
                SET is_new_highest_rank = MAX(is_new_highest_rank, ?),
                    is_division_debut = MAX(is_division_debut, ?)
                WHERE basho_id = ? AND rikishi_id = ?
                """,
                (is_new_hi, is_div_deb, basho_id, rid),
            )
            if is_latest_basho and rname and (is_new_hi or min_rv is None):
                sdb_hr = _format_sumodb_highest_rank(div_c, rname, int(rv_raw))
                if is_new_hi:
                    conn.execute(
                        """
                        UPDATE rikishi
                        SET highest_rank = ?,
                            highest_rank_sumodb = CASE WHEN highest_rank_sumodb IS NOT NULL THEN ? ELSE NULL END
                        WHERE id = ?
                        """,
                        (rname, sdb_hr, rid),
                    )
                else:
                    conn.execute(
                        """
                        UPDATE rikishi
                        SET highest_rank = ?,
                            highest_rank_sumodb = CASE WHEN highest_rank_sumodb IS NOT NULL THEN ? ELSE NULL END
                        WHERE id = ?
                          AND (highest_rank IS NULL OR highest_rank = '' OR highest_rank LIKE '%前相%' OR highest_rank = '番付外')
                        """,
                        (rname, sdb_hr, rid),
                    )

    # Fetch official JSA Kaimei (改名力士一覧) for this basho
    km_count = 0
    try:
        km_html = http_get_text(f"{JSA_BASE}/ResultBanzuke/kaimei_rikishi/", timeout=15, retries=2)
        m_dt = re.search(r"<p[^>]*class=['\"]mdDate['\"][^>]*>(.*?)</p>", km_html, re.S | re.I)
        km_bid = parse_jp_basho(strip_tags(m_dt.group(1))) if m_dt else None
        if km_bid == basho_id:
            parsed_km: List[Tuple[str, str, Optional[str], str]] = []
            for tr_m in re.finditer(r"<tr[^>]*>(.*?)</tr>", km_html, re.S | re.I):
                tds = re.findall(r"<td[^>]*>(.*?)</td>", tr_m.group(1), re.S | re.I)
                if len(tds) < 3:
                    continue
                rk_raw = strip_tags(tds[0])
                new_m = re.search(r"<span[^>]*fntB[^>]*>(.*?)</span>", tds[1], re.S | re.I)
                new_name = strip_tags(new_m.group(1)) if new_m else strip_tags(tds[1]).split("(")[0].strip()
                k_m = re.search(r"\(([^)]+)\)", strip_tags(tds[1]))
                kana = clean_text(k_m.group(1)) if k_m else None
                old_name = strip_tags(tds[2])
                if new_name and old_name:
                    parsed_km.append((rk_raw, new_name, kana, old_name))
            if parsed_km:
                conn.execute("DELETE FROM basho_kaimei WHERE basho_id = ?", (basho_id,))
                for idx, (rk_raw, new_name, kana, old_name) in enumerate(parsed_km, 1):
                    rid = div_name_to_rid.get(new_name)
                    sdb_id = None
                    if rid:
                        touched_rids.add(rid)
                        r_sdb = conn.execute("SELECT sumodb_id FROM rikishi WHERE id = ?", (rid,)).fetchone()
                        sdb_id = r_sdb[0] if r_sdb else None
                    raw_rk_clean = clean_text(rk_raw)
                    if any(tok in raw_rk_clean for tok in ("番付外", "前相", "新弟子")):
                        rk_short_disp = raw_rk_clean
                    else:
                        inferred_div = (
                            6 if ("序ノ口" in raw_rk_clean or "序の口" in raw_rk_clean)
                            else 5 if "序二段" in raw_rk_clean
                            else 4 if "三段目" in raw_rk_clean
                            else 3 if "幕下" in raw_rk_clean
                            else 2 if "十両" in raw_rk_clean
                            else 1
                        )
                        side, _, r_short, _ = _parse_jsa_rank(raw_rk_clean, inferred_div)
                        rk_short_disp = f"{'東' if side == 'east' else '西'}{r_short}"
                    conn.execute(
                        """
                        INSERT INTO basho_kaimei (basho_id, sort_order, rank_jp, sumodb_id, rikishi_id, new_shikona, kana, old_shikona)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                        (basho_id, idx, rk_short_disp, sdb_id, rid, new_name, kana, old_name),
                    )
                    if rid:
                        _append_shikona_history_db(conn, rid, basho_id, old_name, new_name, kana)
                    km_count += 1
    except Exception as e:
        print(f"[CloudUpdate] Info: JSA kaimei fetch skipped ({e})", flush=True)

    print(f"[CloudUpdate] JSA official Banzuke {basho_id}: {total_rows} wrestlers, {km_count} kaimei", flush=True)
    return touched_rids


def update_banzuke_and_events(
    conn: sqlite3.Connection,
    basho_id: str,
    sumodb_label: Optional[str],
    sdb_to_rid: Dict[int, int],
    heya_to_id: Dict[str, int],
) -> Set[int]:
    """Fetch SumoDB rich Banzuke page and upsert basho, banzuke, kaimei, shindeshi, intai, measurements."""
    url = f"{SUMODB_BASE}/Banzuke.aspx?b={basho_id}&heya=-1&shusshin=-1&l=j&h=on&su=on&w=on&ho=on&spr=on&sps=on"
    html = http_get_text(url)
    parsed = parse_banzuke_page(basho_id, html)
    touched_rids: Set[int] = set()
    if not parsed["entries"]:
        print(f"[CloudUpdate] Info: SumoDB Banzuke {basho_id} not yet published (0 entries); keeping JSA official data.", flush=True)
        return touched_rids

    yr = int(basho_id[:4])
    mo = int(basho_id[4:6])
    title_jp = parsed["title_jp"] or f"{yr}年{mo}月場所"

    existing_basho = conn.execute("SELECT 1 FROM basho WHERE basho_id = ?", (basho_id,)).fetchone()
    if existing_basho:
        conn.execute(
            """
            UPDATE basho SET
                sumodb_label = COALESCE(?, sumodb_label),
                name_jp = COALESCE(NULLIF(name_jp, ''), ?),
                venue_jp = COALESCE(?, venue_jp),
                date_range_jp = COALESCE(?, date_range_jp),
                start_date = COALESCE(?, start_date),
                end_date = COALESCE(?, end_date)
            WHERE basho_id = ?
            """,
            (sumodb_label, title_jp, parsed["venue_jp"], parsed["date_range_jp"], parsed["start_date"], parsed["end_date"], basho_id),
        )
    else:
        conn.execute(
            """
            INSERT INTO basho (basho_id, year, month, name_jp, sumodb_label, venue_jp, date_range_jp, start_date, end_date)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            (basho_id, yr, mo, title_jp, sumodb_label, parsed["venue_jp"], parsed["date_range_jp"], parsed["start_date"], parsed["end_date"]),
        )

    # Previous basho rank map for canonical half-rank rank_movement / rank_delta calculation
    prev_row = conn.execute("SELECT MAX(basho_id) FROM banzuke WHERE basho_id < ?", (basho_id,)).fetchone()
    prev_bid = prev_row[0] if prev_row else None
    prev_rv: Dict[int, Tuple[int, int, str, str]] = {}
    if prev_bid:
        for r in conn.execute("SELECT rikishi_id, division_code, rank_value, COALESCE(rank_name, ''), side FROM banzuke WHERE basho_id = ? AND rank_value IS NOT NULL", (prev_bid,)).fetchall():
            prev_rv[int(r[0])] = (int(r[1]), int(r[2]), str(r[3] or ""), str(r[4] or "east"))

    # Load existing banzuke rows for this basho to preserve official pref_id/pref_name/rank_name if present
    existing_bz: Dict[int, Dict[str, Any]] = {}
    for r in conn.execute("SELECT * FROM banzuke WHERE basho_id = ?", (basho_id,)).fetchall():
        existing_bz[int(r["rikishi_id"])] = dict(r)

    max_basho_in_db = conn.execute("SELECT MAX(basho_id) FROM basho").fetchone()[0] or basho_id
    is_latest_basho = basho_id >= max_basho_in_db

    for e in parsed["entries"]:
        sdb_id = int(e["sumodb_id"])
        rid = _resolve_or_create_rikishi(
            conn, sdb_to_rid, heya_to_id, sdb_id, e["shikona"], e.get("tooltip"), e.get("university")
        )
        touched_rids.add(rid)
        ex = existing_bz.get(rid, {})

        rv = int(e["rank_value"])
        p_info = prev_rv.get(rid)
        if p_info is None:
            mv, delta = "debut", None
        else:
            p_div, p_rv, p_rn, p_side = p_info
            _, cur_norm = _rank_tier_and_norm(int(e["division_code"]), rv, str(e.get("rank_name") or ""))
            _, prv_norm = _rank_tier_and_norm(p_div, p_rv, p_rn)
            cur_slot = cur_norm * 2 + (1 if e["side"] == "west" else 0)
            prv_slot = prv_norm * 2 + (1 if p_side == "west" else 0)
            delta = prv_slot - cur_slot
            mv = "up" if delta > 0 else ("down" if delta < 0 else "same")

        conn.execute(
            """
            INSERT INTO banzuke (
                basho_id, rikishi_id, division_code, side,
                rank_name, full_rank_name, rank_short_jp, rank_order, rank_value,
                shikona, shikona_kana, pref_id, pref_name,
                heya_name_at_basho, height_cm, weight_kg,
                record_raw, wins, losses, absences, hoshi_str,
                is_new_highest_rank, is_division_debut, is_retired_at_basho,
                award_marks, prev_rank_jp, prev_record_raw, rank_movement, rank_delta
            )
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(basho_id, rikishi_id) DO UPDATE SET
                division_code=excluded.division_code,
                side=excluded.side,
                rank_name=COALESCE(NULLIF(banzuke.rank_name, ''), excluded.rank_name),
                full_rank_name=COALESCE(NULLIF(banzuke.full_rank_name, ''), excluded.full_rank_name),
                rank_short_jp=excluded.rank_short_jp,
                rank_order=excluded.rank_order,
                rank_value=excluded.rank_value,
                shikona=COALESCE(NULLIF(banzuke.shikona, ''), excluded.shikona),
                shikona_kana=COALESCE(banzuke.shikona_kana, excluded.shikona_kana),
                pref_name=COALESCE(banzuke.pref_name, excluded.pref_name),
                heya_name_at_basho=COALESCE(excluded.heya_name_at_basho, banzuke.heya_name_at_basho),
                height_cm=COALESCE(excluded.height_cm, banzuke.height_cm),
                weight_kg=COALESCE(excluded.weight_kg, banzuke.weight_kg),
                record_raw=COALESCE(excluded.record_raw, banzuke.record_raw),
                wins=COALESCE(excluded.wins, banzuke.wins),
                losses=COALESCE(excluded.losses, banzuke.losses),
                absences=COALESCE(excluded.absences, banzuke.absences),
                hoshi_str=COALESCE(NULLIF(excluded.hoshi_str, ''), banzuke.hoshi_str),
                is_new_highest_rank=excluded.is_new_highest_rank,
                is_division_debut=excluded.is_division_debut,
                is_retired_at_basho=excluded.is_retired_at_basho,
                award_marks=COALESCE(NULLIF(excluded.award_marks, ''), banzuke.award_marks),
                prev_rank_jp=excluded.prev_rank_jp,
                prev_record_raw=excluded.prev_record_raw,
                rank_movement=excluded.rank_movement,
                rank_delta=excluded.rank_delta
            """,
            (
                basho_id, rid, int(e["division_code"]), e["side"],
                ex.get("rank_name") or e["rank_name"],
                ex.get("full_rank_name") or e["full_rank_name"],
                e["rank_short_jp"], int(e["rank_order"]), rv,
                ex.get("shikona") or e["shikona"],
                ex.get("shikona_kana") or (e.get("tooltip") or {}).get("kana"),
                ex.get("pref_id"), ex.get("pref_name") or (e.get("tooltip") or {}).get("shusshin"),
                e.get("heya_name_at_basho"), e.get("height_cm"), e.get("weight_kg"),
                e.get("record_raw"), e.get("wins"), e.get("losses"), e.get("absences"), e.get("sumodb_hoshi_str"),
                e.get("is_new_highest_rank", 0), e.get("is_division_debut", 0), e.get("is_retired_at_basho", 0),
                e.get("award_marks"), e.get("prev_rank_jp"), e.get("prev_record_raw"), mv, delta,
            ),
        )

        # Keep active rikishi summary & measurements fresh
        if is_latest_basho:
            new_heya = e.get("heya_name_at_basho")
            new_heya_id = heya_to_id.get(clean_text(new_heya)) if new_heya else None
            conn.execute(
                """
                UPDATE rikishi SET
                    current_rank = CASE WHEN ? = 1 THEN NULL ELSE ? END,
                    heya_id = COALESCE(?, heya_id),
                    heya_name = COALESCE(?, heya_name),
                    height_cm = COALESCE(?, height_cm),
                    weight_kg = COALESCE(?, weight_kg),
                    is_retired = CASE WHEN ? = 1 THEN 1 ELSE 0 END
                WHERE id = ?
                """,
                (e["is_retired_at_basho"], e["full_rank_name"], new_heya_id, new_heya, e["height_cm"], e["weight_kg"], e["is_retired_at_basho"], rid),
            )
            if e["is_new_highest_rank"]:
                clean_hr = re.sub(r"^[東西張出]+", "", e.get("rank_name") or e["full_rank_name"]).strip()
                sdb_hr = _format_sumodb_highest_rank(int(e["division_code"]), clean_hr or e["full_rank_name"], rv)
                conn.execute(
                    "UPDATE rikishi SET highest_rank = ?, highest_rank_sumodb = ? WHERE id = ?",
                    (clean_hr or e["full_rank_name"], sdb_hr, rid),
                )
        if e["height_cm"] is not None or e["weight_kg"] is not None:
            conn.execute(
                """
                INSERT INTO rikishi_measurements (rikishi_id, basho_id, height_cm, weight_kg)
                VALUES (?, ?, ?, ?)
                ON CONFLICT(rikishi_id, basho_id) DO UPDATE SET
                    height_cm=COALESCE(excluded.height_cm, rikishi_measurements.height_cm),
                    weight_kg=COALESCE(excluded.weight_kg, rikishi_measurements.weight_kg)
                """,
                (rid, basho_id, e["height_cm"], e["weight_kg"]),
            )

    # Kaimei / Shindeshi / Intai (delete prior rows for basho only when non-empty parsed list is present)
    if parsed["kaimei"]:
        conn.execute("DELETE FROM basho_kaimei WHERE basho_id = ?", (basho_id,))
    for km in parsed["kaimei"]:
        rid = sdb_to_rid.get(km["sumodb_id"]) if km["sumodb_id"] else None
        if rid:
            touched_rids.add(rid)
        conn.execute(
            """
            INSERT INTO basho_kaimei (basho_id, sort_order, rank_jp, sumodb_id, rikishi_id, new_shikona, kana, old_shikona)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(basho_id, sort_order) DO UPDATE SET
                rank_jp=excluded.rank_jp, sumodb_id=excluded.sumodb_id,
                rikishi_id=COALESCE(excluded.rikishi_id, basho_kaimei.rikishi_id),
                new_shikona=excluded.new_shikona, kana=excluded.kana, old_shikona=excluded.old_shikona
            """,
            (basho_id, km["sort_order"], km["rank_jp"], km["sumodb_id"], rid, km["new_shikona"], km["kana"], km["old_shikona"]),
        )
        if rid and km["new_shikona"]:
            _append_shikona_history_db(conn, rid, basho_id, km["old_shikona"], km["new_shikona"], km["kana"])
            if is_latest_basho:
                ex_r = conn.execute("SELECT shikona FROM rikishi WHERE id = ?", (rid,)).fetchone()
                ex_sh = str(ex_r[0] or "").strip() if ex_r else ""
                ex_parts = re.split(r"[\s\u3000]+", ex_sh, maxsplit=1)
                km_base = _base_shikona(km["new_shikona"])
                final_sh = (
                    ex_sh if (ex_parts and _norm_shikona_glyphs(ex_parts[0]) == _norm_shikona_glyphs(km_base))
                    else (f"{km_base} {ex_parts[1].strip()}" if len(ex_parts) == 2 and ex_parts[1].strip() else km["new_shikona"])
                )
                conn.execute(
                    """
                    UPDATE rikishi SET
                        shikona = ?,
                        shikona_search = ?,
                        shikona_kana = COALESCE(?, shikona_kana)
                    WHERE id = ?
                    """,
                    (final_sh, normalize_search_text(final_sh), km["kana"], rid),
                )
                conn.execute(
                    "UPDATE banzuke SET shikona = ? WHERE basho_id = ? AND rikishi_id = ?",
                    (final_sh, basho_id, rid),
                )

    if parsed["shindeshi"]:
        conn.execute("DELETE FROM basho_shindeshi WHERE basho_id = ?", (basho_id,))
    for sd in parsed["shindeshi"]:
        rid = sdb_to_rid.get(sd["sumodb_id"]) if sd["sumodb_id"] else None
        if rid:
            touched_rids.add(rid)
        conn.execute(
            """
            INSERT INTO basho_shindeshi (basho_id, sort_order, sumodb_id, rikishi_id, shikona, kana, heya_name, shusshin, birth_date_raw, birth_date)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(basho_id, sort_order) DO UPDATE SET
                sumodb_id=excluded.sumodb_id, rikishi_id=COALESCE(excluded.rikishi_id, basho_shindeshi.rikishi_id),
                shikona=excluded.shikona, kana=excluded.kana, heya_name=excluded.heya_name,
                shusshin=excluded.shusshin, birth_date_raw=excluded.birth_date_raw, birth_date=excluded.birth_date
            """,
            (basho_id, sd["sort_order"], sd["sumodb_id"], rid, sd["shikona"], sd["kana"], sd["heya_name"], sd["shusshin"], sd["birth_date_raw"], sd["birth_date"]),
        )

    if parsed["intai"]:
        conn.execute("DELETE FROM basho_intai WHERE basho_id = ?", (basho_id,))
    for it in parsed["intai"]:
        rid = sdb_to_rid.get(it["sumodb_id"]) if it["sumodb_id"] else None
        if rid:
            touched_rids.add(rid)
            conn.execute("UPDATE rikishi SET is_retired = 1, current_rank = NULL, intai_basho = COALESCE(intai_basho, ?) WHERE id = ?", (basho_id, rid))
        conn.execute(
            """
            INSERT INTO basho_intai (basho_id, sort_order, rank_jp, sumodb_id, rikishi_id, shikona, kana, heya_name, shusshin, birth_date_raw, birth_date, highest_rank)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(basho_id, sort_order) DO UPDATE SET
                rank_jp=excluded.rank_jp, sumodb_id=excluded.sumodb_id,
                rikishi_id=COALESCE(excluded.rikishi_id, basho_intai.rikishi_id),
                shikona=excluded.shikona, kana=excluded.kana, heya_name=excluded.heya_name,
                shusshin=excluded.shusshin, birth_date_raw=excluded.birth_date_raw,
                birth_date=excluded.birth_date, highest_rank=excluded.highest_rank
            """,
            (basho_id, it["sort_order"], it["rank_jp"], it["sumodb_id"], rid, it["shikona"], it["kana"], it["heya_name"], it["shusshin"], it["birth_date_raw"], it["birth_date"], it["highest_rank"]),
        )

    print(
        f"[CloudUpdate] Banzuke {basho_id}: entries={len(parsed['entries'])}, "
        f"kaimei={len(parsed['kaimei'])}, shindeshi={len(parsed['shindeshi'])}, intai={len(parsed['intai'])}",
        flush=True,
    )
    return touched_rids


def _compute_bout_date(conn: sqlite3.Connection, basho_id: str, store_day: int, is_playoff: int) -> Optional[str]:
    row = conn.execute("SELECT start_date, end_date FROM basho WHERE basho_id = ?", (basho_id,)).fetchone()
    if not row:
        return None
    st, en = row["start_date"], row["end_date"]
    try:
        if is_playoff == 1:
            if en:
                return en
            if st:
                return (datetime.date.fromisoformat(st) + datetime.timedelta(days=14)).isoformat()
        elif st and 1 <= store_day <= 15:
            return (datetime.date.fromisoformat(st) + datetime.timedelta(days=store_day - 1)).isoformat()
    except ValueError:
        return None
    return None


def update_torikumi_days(
    conn: sqlite3.Connection,
    basho_id: str,
    latest_day: int,
    has_playoff_opt: bool,
    prefetched_html: Optional[str],
    sdb_to_rid: Dict[int, int],
    heya_to_id: Dict[str, int],
) -> Tuple[int, Set[int]]:
    """Sync latest match day (and any missing/undecided earlier days + playoff) into torikumi."""
    if latest_day <= 0:
        return 0, set()

    kim_name_to_id = {
        str(r[0]): int(r[1])
        for r in conn.execute("SELECT name, torikumi_kimarite_id FROM kimarite WHERE torikumi_kimarite_id IS NOT NULL").fetchall()
    }
    kim_name_to_id["浴せ倒し"] = 3
    kim_name_to_id["たすき反り"] = 50
    div_map = {"幕内": 1, "十両": 2, "幕下": 3, "三段目": 4, "序二段": 5, "序ノ口": 6}

    # Decide which days to fetch: always latest_day + any day 1..latest_day that has 0 bouts or undecided bouts
    days_to_fetch: List[int] = []
    for d in range(1, min(latest_day, 15) + 1):
        cnt, undecided = conn.execute(
            "SELECT COUNT(*), SUM(CASE WHEN winner_side = 'none' OR winner_side IS NULL THEN 1 ELSE 0 END) "
            "FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = 0",
            (basho_id, d),
        ).fetchone()
        if d == latest_day or cnt == 0 or (undecided or 0) > 0:
            days_to_fetch.append(d)
    if has_playoff_opt or latest_day == 16:
        days_to_fetch.append(16)

    total_upserted = 0
    touched_rids: Set[int] = set()
    for d_param in days_to_fetch:
        if d_param == latest_day and prefetched_html:
            html = prefetched_html
        else:
            time.sleep(0.35)
            html = http_get_text(f"{SUMODB_BASE}/Results.aspx?b={basho_id}&d={d_param}&l=j")

        tables = re.findall(r"<table[^>]*class=['\"]tk_table['\"][^>]*>(.*?)</table>", html, re.S | re.I)
        if not tables:
            continue

        is_playoff = 1 if d_param == 16 else 0
        store_day = 15 if d_param == 16 else d_param
        bout_date = _compute_bout_date(conn, basho_id, store_day, is_playoff)
        if not bout_date:
            m_h2 = re.search(r"<h2[^>]*>(.*?)</h2>", html, re.S | re.I)
            if m_h2:
                md_jp = re.search(r"(\d{4})年\s*(\d{1,2})月\s*(\d{1,2})日", strip_tags(m_h2.group(1)))
                if md_jp:
                    bout_date = f"{int(md_jp.group(1)):04d}-{int(md_jp.group(2)):02d}-{int(md_jp.group(3)):02d}"

        # Parse all bouts into memory FIRST — never DELETE existing rows if HTML changed or parsed 0 bouts!
        parsed_day_bouts: List[tuple] = []
        for tbl_body in tables:
            trs = re.findall(r"<tr[^>]*>(.*?)</tr>", tbl_body, re.S | re.I)
            if len(trs) <= 1:
                continue
            hdr = strip_tags(trs[0])
            div_code = next((code for name, code in div_map.items() if name in hdr), None)
            if not div_code:
                continue

            bout_order = 0
            for tr in trs[1:]:
                tds = _parse_td_list(tr)
                if len(tds) < 5:
                    continue
                e_gif = tds[0][1].lower()
                w_gif = tds[4][1].lower()
                e_sdb, e_sh, _ = _extract_rikishi_link(tds[1][1])
                w_sdb, w_sh, _ = _extract_rikishi_link(tds[3][1])
                if not e_sdb or not w_sdb:
                    continue

                er_m = re.search(r"<font[^>]*>(.*?)</font>", tds[1][1], re.S | re.I)
                wr_m = re.search(r"<font[^>]*>(.*?)</font>", tds[3][1], re.S | re.I)
                e_rank = strip_tags(er_m.group(1)) if er_m else None
                w_rank = strip_tags(wr_m.group(1)) if wr_m else None

                erec_m = re.search(r"Rikishi_basho\.aspx[^>]*>(.*?)</a>", tds[1][1], re.S | re.I)
                wrec_m = re.search(r"Rikishi_basho\.aspx[^>]*>(.*?)</a>", tds[3][1], re.S | re.I)
                e_rec = strip_tags(erec_m.group(1)) if erec_m else None
                w_rec = strip_tags(wrec_m.group(1)) if wrec_m else None

                yt_m = re.search(r"href=['\"]([^'\"]*youtube\.com/embed/[^'\"]*)['\"]", tds[2][1], re.I)
                yt_url = yt_m.group(1) if yt_m else None
                kim_raw = strip_tags(re.sub(r"<a\b[^>]*>.*?</a>", "", tds[2][1], flags=re.S | re.I)) or None
                kim_txt = {
                    "浴せ倒し": "浴びせ倒し",
                    "たすき反り": "襷反り",
                    "ずぶねり": "頭捻り",
                    "つかみ投げ": "掴み投げ",
                }.get(kim_raw, kim_raw) if kim_raw else None
                kim_id = kim_name_to_id.get(kim_txt) if kim_txt else None

                bout_order += 1
                parsed_day_bouts.append((
                    div_code, bout_order, e_sdb, e_sh, e_rank, e_rec, e_gif,
                    w_sdb, w_sh, w_rank, w_rec, w_gif, kim_id, kim_txt, yt_url,
                ))

        if not parsed_day_bouts:
            continue

        conn.execute(
            "DELETE FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = ?",
            (basho_id, store_day, is_playoff),
        )
        for (
            div_code, bout_order, e_sdb, e_sh, e_rank, e_rec, e_gif,
            w_sdb, w_sh, w_rank, w_rec, w_gif, kim_id, kim_txt, yt_url,
        ) in parsed_day_bouts:
            e_rid = _resolve_or_create_rikishi(conn, sdb_to_rid, heya_to_id, e_sdb, e_sh)
            w_rid = _resolve_or_create_rikishi(conn, sdb_to_rid, heya_to_id, w_sdb, w_sh)
            touched_rids.add(e_rid)
            touched_rids.add(w_rid)

            winner_side, is_fusen, winner_rid = "none", 0, None
            if "fusensho" in e_gif:
                winner_side, is_fusen, winner_rid = "east", 1, e_rid
            elif "fusensho" in w_gif:
                winner_side, is_fusen, winner_rid = "west", 1, w_rid
            elif "shiro" in e_gif or "hansokugachi" in e_gif:
                winner_side, winner_rid = "east", e_rid
            elif "shiro" in w_gif or "hansokugachi" in w_gif:
                winner_side, winner_rid = "west", w_rid
            elif "hikiwake" in e_gif or "itamiwake" in e_gif or "azukari" in e_gif:
                winner_side = "draw"

            conn.execute(
                """
                INSERT INTO torikumi (
                    basho_id, division_code, day, bout_date, is_playoff, bout_order,
                    east_rikishi_id, east_rank, east_shikona, east_record_raw,
                    west_rikishi_id, west_rank, west_shikona, west_record_raw,
                    winner_side, winner_rikishi_id, is_fusensho,
                    kimarite_id, kimarite_name, youtube_url
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    basho_id, div_code, store_day, bout_date, is_playoff, bout_order,
                    e_rid, e_rank, e_sh, e_rec,
                    w_rid, w_rank, w_sh, w_rec,
                    winner_side, winner_rid, is_fusen,
                    kim_id, kim_txt, yt_url,
                ),
            )
            total_upserted += 1

    print(f"[CloudUpdate] Torikumi {basho_id}: fetched days={days_to_fetch}, bouts={total_upserted}", flush=True)
    return total_upserted, touched_rids


def _fetch_jsa_champions_and_sansho_for_basho(
    conn: sqlite3.Connection,
    bid: str,
) -> Tuple[int, int, Set[int]]:
    """Check JSA official (/ResultData/champions/ -> /ResultRikishiDataDaicho/champions/) first.
    Returns (yusho_count, sansho_count, fetched_yusho_divisions).
    """
    y_cnt, s_cnt = 0, 0
    html = ""
    try:
        live_html = http_get_text(f"{JSA_BASE}/ResultData/champions/", timeout=12, retries=2)
        m_dt = re.search(r"<p[^>]*class=['\"]mdDate['\"][^>]*>(.*?)</p>", live_html, re.S | re.I)
        live_bid = parse_jp_basho(strip_tags(m_dt.group(1))) if m_dt else None
        if live_bid == bid:
            html = live_html
        else:
            yr, mo = bid[:4], str(int(bid[4:6]))
            daicho_html = http_post_form_text(
                f"{JSA_BASE}/ResultRikishiDataDaicho/champions/",
                {"year": yr, "basho_month": mo, "contents": "champions"},
                timeout=12,
                retries=2,
                referer=f"{JSA_BASE}/ResultRikishiDataDaicho/search/",
            )
            m_d2 = re.search(r"<p[^>]*class=['\"]mdDate['\"][^>]*>(.*?)</p>", daicho_html, re.S | re.I)
            d2_bid = parse_jp_basho(strip_tags(m_d2.group(1))) if m_d2 else None
            if d2_bid == bid:
                html = daicho_html
    except Exception as e:
        print(f"[CloudUpdate] Warning: JSA champions fetch skipped for {bid}: {e}", flush=True)
        return 0, 0, set()

    if not html or "決定次第、掲載致します" in html:
        return 0, 0, set()

    div_name_map = {
        "幕内優勝": 1, "十両優勝": 2, "幕下優勝": 3,
        "三段目優勝": 4, "序二段優勝": 5, "序ノ口優勝": 6,
    }
    sansho_set = {"殊勲賞", "敢闘賞", "技能賞"}
    nsk_map: Dict[int, Tuple[int, Optional[int], Optional[str], str, Optional[str]]] = {}
    name_map: Dict[str, Tuple[int, Optional[int], Optional[str], str, Optional[str]]] = {}
    for r in conn.execute(
        """
        SELECT b.rikishi_id, b.side, COALESCE(b.rank_short_jp, b.rank_name), b.shikona,
               b.award_marks, r.nsk_id, r.sumodb_id
        FROM banzuke b
        LEFT JOIN rikishi r ON r.id = b.rikishi_id
        WHERE b.basho_id = ? AND b.division_code BETWEEN 1 AND 6
        """,
        (bid,),
    ).fetchall():
        rid, side, rs, sh, aw, nsk, sdb = int(r[0]), str(r[1] or ""), str(r[2] or ""), str(r[3] or ""), r[4], r[5], r[6]
        rank_disp = (f"東{rs}" if side == "east" else f"西{rs}" if side == "west" else rs) or None
        short_sh = sh.split(" ", 1)[0].strip()
        tup = (rid, int(sdb) if sdb is not None else None, rank_disp, short_sh, aw)
        if nsk is not None:
            nsk_map[int(nsk)] = tup
        if short_sh and short_sh not in name_map:
            name_map[short_sh] = tup

    yr_i, mo_i = int(bid[:4]), int(bid[4:6])
    era_label = f"令和{yr_i - 2018}年{mo_i}月" if yr_i >= 2019 else f"平成{yr_i - 1988}年{mo_i}月"

    yusho_rows = []
    sansho_rows = []
    placeholder_tokens = ("該当者", "決定次第", "なし", "無し", "-", "—", "－")
    for m in re.finditer(
        r'<h3[^>]*class=["\'][^"\']*mdTtl6[^"\']*["\'][^>]*>(.*?)</h3>\s*<table[^>]*class=["\'][^"\']*mdTable3[^"\']*["\'][^>]*>(.*?)</table>',
        html,
        re.S | re.I,
    ):
        aw_name = strip_tags(m.group(1))
        tbl = m.group(2)
        for m_th in re.finditer(r"<th[^>]*>(.*?)</th>", tbl, re.S | re.I):
            th_html = m_th.group(1)
            m_prof = re.search(r'href=["\']/ResultRikishiData/profile/(\d+)/?["\'][^>]*>(.*?)</a>', th_html, re.S | re.I)
            nsk_id = int(m_prof.group(1)) if m_prof else None
            shikona = strip_tags(m_prof.group(2)) if m_prof else strip_tags(th_html).split("（")[0].split("(")[0].strip()
            if not shikona or any(pt in shikona for pt in placeholder_tokens):
                continue
            th_txt = strip_tags(th_html)
            m_rec = re.search(r"[（(]([^）)]*勝[^）)]*)[）)]", th_txt)
            rec_raw = clean_text(m_rec.group(1)) if m_rec else None
            if aw_name in sansho_set:
                sansho_rows.append((aw_name, nsk_id, shikona, rec_raw))
            elif aw_name in div_name_map:
                yusho_rows.append((div_name_map[aw_name], nsk_id, shikona, rec_raw))

    fetched_yusho_divs: Set[int] = set()
    if yusho_rows:
        div_ord: Dict[int, int] = {}
        for div_c in {r[0] for r in yusho_rows}:
            conn.execute("DELETE FROM all_time_yusho WHERE basho_id = ? AND division_code = ?", (bid, div_c))
            fetched_yusho_divs.add(div_c)
        for div_c, nsk_id, shikona, rec_raw in yusho_rows:
            div_ord[div_c] = div_ord.get(div_c, 0) + 1
            info = nsk_map.get(nsk_id) if nsk_id else None
            if info is None:
                info = name_map.get(shikona)
            rid = info[0] if info else None
            sdb_id = info[1] if info else None
            rank_jp = info[2] if info else None
            disp_sh = info[3] if info else shikona
            has_po = 1 if conn.execute(
                "SELECT 1 FROM torikumi WHERE basho_id = ? AND division_code = ? AND is_playoff = 1 LIMIT 1",
                (bid, div_c),
            ).fetchone() else 0
            cnt_note = None
            if rid is not None and div_c <= 2:
                prev_c = conn.execute(
                    "SELECT COUNT(*) FROM all_time_yusho WHERE rikishi_id = ? AND division_code = ? AND basho_id < ?",
                    (rid, div_c, bid),
                ).fetchone()[0]
                cnt_note = f"{int(prev_c) + 1}回目"
            conn.execute(
                """
                INSERT INTO all_time_yusho (
                    basho_id, basho_label, division_code, division_name, sort_order,
                    sumodb_id, rikishi_id, rank_jp, shikona, yusho_count_note, record_raw, has_playoff
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (bid, era_label, div_c, DIVISION_CODE_TO_NAME[div_c], div_ord[div_c], sdb_id, rid, rank_jp, disp_sh, cnt_note, rec_raw, has_po),
            )
            if rid is not None:
                cur_aw = conn.execute(
                    "SELECT award_marks FROM banzuke WHERE basho_id = ? AND rikishi_id = ?",
                    (bid, rid),
                ).fetchone()
                ex = str(cur_aw[0] or "") if cur_aw else ""
                suffix = "".join(c for c in "技殊敢" if c in ex)
                conn.execute(
                    "UPDATE banzuke SET award_marks = ? WHERE basho_id = ? AND rikishi_id = ?",
                    ("優" + suffix, bid, rid),
                )
            y_cnt += 1

    if sansho_rows:
        conn.execute("DELETE FROM all_time_sansho WHERE basho_id = ?", (bid,))
        aw_ord: Dict[str, int] = {}
        sansho_by_rid: Dict[int, Set[str]] = {}
        for aw_name, nsk_id, shikona, _ in sansho_rows:
            aw_ord[aw_name] = aw_ord.get(aw_name, 0) + 1
            info = nsk_map.get(nsk_id) if nsk_id else None
            if info is None:
                info = name_map.get(shikona)
            rid = info[0] if info else None
            sdb_id = info[1] if info else None
            rank_jp = info[2] if info else None
            disp_sh = info[3] if info else shikona
            cnt_note = None
            if rid is not None:
                prev_c = conn.execute(
                    "SELECT COUNT(*) FROM all_time_sansho WHERE rikishi_id = ? AND award_name = ? AND basho_id < ?",
                    (rid, aw_name, bid),
                ).fetchone()[0]
                cnt_note = f"{int(prev_c) + 1}回目"
                ch = {"技能賞": "技", "殊勲賞": "殊", "敢闘賞": "敢"}[aw_name]
                sansho_by_rid.setdefault(rid, set()).add(ch)
            disp_txt = f"{(rank_jp + ' ') if rank_jp else ''}{disp_sh}{f' ({cnt_note})' if cnt_note else ''}"
            conn.execute(
                """
                INSERT INTO all_time_sansho (
                    basho_id, basho_label, award_name, sort_order,
                    sumodb_id, rikishi_id, rank_jp, shikona, award_count_note, display_text
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (bid, era_label, aw_name, aw_ord[aw_name], sdb_id, rid, rank_jp, disp_sh, cnt_note, disp_txt),
            )
            s_cnt += 1

        for rid, marks in sansho_by_rid.items():
            cur_aw = conn.execute(
                "SELECT award_marks FROM banzuke WHERE basho_id = ? AND rikishi_id = ?",
                (bid, rid),
            ).fetchone()
            ex = str(cur_aw[0] or "") if cur_aw else ""
            prefix = "".join(c for c in ex if c in "優同準")
            suffix = "".join(c for c in "技殊敢" if c in marks or c in ex)
            conn.execute(
                "UPDATE banzuke SET award_marks = ? WHERE basho_id = ? AND rikishi_id = ?",
                (prefix + suffix, bid, rid),
            )

    if y_cnt or s_cnt:
        print(f"[CloudUpdate] JSA Official Champions/Sansho {bid}: yusho={y_cnt} (divs={len(fetched_yusho_divs)}), sansho={s_cnt}", flush=True)
    return y_cnt, s_cnt, fetched_yusho_divs


def update_yusho_and_sansho_for_basho(
    conn: sqlite3.Connection,
    target_basho_ids: Set[str],
    sdb_to_rid: Dict[int, int],
) -> Tuple[int, int]:
    """Check JSA official first (faster on Senshuraku), then SumoDB Yusho.aspx & Sansho.aspx."""
    y_count = 0
    s_count = 0
    jsa_yusho_done: Set[str] = set()
    jsa_yusho_divs_by_bid: Dict[str, Set[int]] = {}
    jsa_sansho_done: Set[str] = set()
    for bid in sorted(target_basho_ids):
        jy, js, jdivs = _fetch_jsa_champions_and_sansho_for_basho(conn, bid)
        y_count += jy
        s_count += js
        jsa_yusho_divs_by_bid[bid] = jdivs
        if len(jdivs) >= 6:
            jsa_yusho_done.add(bid)
        if js > 0:
            jsa_sansho_done.add(bid)

    if not (target_basho_ids <= jsa_yusho_done):
      try:
        time.sleep(0.35)
        y_html = http_get_text(f"{SUMODB_BASE}/Yusho.aspx?l=j")
        m_yt = re.search(r"<table[^>]*class=['\"]yusho['\"][^>]*>(.*?)</table>", y_html, re.S | re.I)
        if m_yt:
            trs = re.findall(r"<tr[^>]*>(.*?)</tr>", m_yt.group(1), re.S | re.I)
            for tr in trs[1:]:
                tds = _parse_td_list(tr)
                if not tds:
                    continue
                bm = re.search(r"b=(\d{6})", tds[0][1])
                if not bm or bm.group(1) not in target_basho_ids:
                    continue
                bid = bm.group(1)
                if bid in jsa_yusho_done:
                    continue
                blabel = strip_tags(tds[0][1])
                done_divs = jsa_yusho_divs_by_bid.get(bid, set())
                expanded: List[Tuple[str, str]] = []
                for attrs, body, cs in tds[1:]:
                    expanded.append((attrs, body))
                    for _ in range(cs - 1):
                        expanded.append(("", ""))
                for div_idx in range(6):
                    cw, cr = div_idx * 2, div_idx * 2 + 1
                    if cw >= len(expanded):
                        break
                    div_code = div_idx + 1
                    if div_code in done_divs:
                        continue
                    win_html = expanded[cw][1]
                    rec_html = expanded[cr][1] if cr < len(expanded) else ""
                    if not strip_tags(win_html):
                        continue
                    div_name = DIVISION_CODE_TO_NAME[div_code]
                    rec_txt = strip_tags(rec_html) or None
                    has_po = 1 if "d=16" in rec_html else 0
                    parts = re.split(r"<br\s*/?>", win_html, flags=re.I)
                    parsed_div_winners = []
                    for part in parts:
                        pt = strip_tags(part)
                        if not pt or pt == "該当者無し":
                            continue
                        sdb_id, link_txt, _ = _extract_rikishi_link(part)
                        rid = sdb_to_rid.get(sdb_id) if sdb_id else None
                        cnt_m = re.search(r"\(([^)]+)\)\s*$", pt)
                        cnt_note = cnt_m.group(1) if cnt_m else None
                        toks = link_txt.split(" ", 1)
                        rank_jp = toks[0] if len(toks) == 2 else None
                        shikona = toks[1] if len(toks) == 2 else link_txt
                        parsed_div_winners.append((sdb_id, rid, rank_jp, shikona, cnt_note))
                    if not parsed_div_winners:
                        continue
                    conn.execute("DELETE FROM all_time_yusho WHERE basho_id = ? AND division_code = ?", (bid, div_code))
                    for sort_order, (sdb_id, rid, rank_jp, shikona, cnt_note) in enumerate(parsed_div_winners, 1):
                        conn.execute(
                            """
                            INSERT INTO all_time_yusho (
                                basho_id, basho_label, division_code, division_name, sort_order,
                                sumodb_id, rikishi_id, rank_jp, shikona, yusho_count_note, record_raw, has_playoff
                            )
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            ON CONFLICT(basho_id, division_code, sort_order) DO UPDATE SET
                                basho_label=excluded.basho_label, sumodb_id=excluded.sumodb_id,
                                rikishi_id=COALESCE(excluded.rikishi_id, all_time_yusho.rikishi_id),
                                rank_jp=excluded.rank_jp, shikona=excluded.shikona,
                                yusho_count_note=excluded.yusho_count_note, record_raw=excluded.record_raw,
                                has_playoff=excluded.has_playoff
                            """,
                            (bid, blabel, div_code, div_name, sort_order, sdb_id, rid, rank_jp, shikona, cnt_note, rec_txt, has_po),
                        )
                        if rid is not None:
                            cur_aw = conn.execute(
                                "SELECT award_marks FROM banzuke WHERE basho_id = ? AND rikishi_id = ?",
                                (bid, rid),
                            ).fetchone()
                            ex = str(cur_aw[0] or "") if cur_aw else ""
                            suffix = "".join(c for c in "技殊敢" if c in ex)
                            conn.execute(
                                "UPDATE banzuke SET award_marks = ? WHERE basho_id = ? AND rikishi_id = ?",
                                ("優" + suffix, bid, rid),
                            )
                        y_count += 1
      except Exception as e:
        print(f"[CloudUpdate] Warning: Yusho fetch skipped: {e}", flush=True)

    if not (target_basho_ids <= jsa_sansho_done):
      try:
        time.sleep(0.35)
        s_html = http_get_text(f"{SUMODB_BASE}/Sansho.aspx?l=j")
        m_st = None
        for tm in re.finditer(r"<table[^>]*>(.*?)</table>", s_html, re.S | re.I):
            if "技能賞" in tm.group(1) and "殊勲賞" in tm.group(1):
                m_st = tm
                break
        if m_st:
            trs = re.findall(r"<tr[^>]*>(.*?)</tr>", m_st.group(1), re.S | re.I)
            award_names = ["技能賞", "殊勲賞", "敢闘賞"]
            for tr in trs[1:]:
                tds = _parse_td_list(tr)
                if len(tds) < 4:
                    continue
                bm = re.search(r"b=(\d{6})", tds[0][1])
                if not bm or bm.group(1) not in target_basho_ids:
                    continue
                bid = bm.group(1)
                if bid in jsa_sansho_done:
                    continue
                blabel = strip_tags(tds[0][1])
                conn.execute("DELETE FROM all_time_sansho WHERE basho_id = ?", (bid,))
                for a_idx, award_name in enumerate(award_names):
                    cell = tds[a_idx + 1][1]
                    parts = re.split(r"<br\s*/?>", cell, flags=re.I)
                    sort_order = 0
                    for part in parts:
                        pt = strip_tags(part)
                        if not pt or pt == "該当者無し":
                            continue
                        sort_order += 1
                        sdb_id, link_txt, _ = _extract_rikishi_link(part)
                        rid = sdb_to_rid.get(sdb_id) if sdb_id else None
                        cnt_m = re.search(r"\(([^)]+)\)\s*$", pt)
                        cnt_note = cnt_m.group(1) if cnt_m else None
                        toks = link_txt.split(" ", 1)
                        rank_jp = toks[0] if len(toks) == 2 else None
                        shikona = toks[1] if len(toks) == 2 else link_txt
                        conn.execute(
                            """
                            INSERT INTO all_time_sansho (
                                basho_id, basho_label, award_name, sort_order,
                                sumodb_id, rikishi_id, rank_jp, shikona, award_count_note, display_text
                            )
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            ON CONFLICT(basho_id, award_name, sort_order) DO UPDATE SET
                                basho_label=excluded.basho_label, sumodb_id=excluded.sumodb_id,
                                rikishi_id=COALESCE(excluded.rikishi_id, all_time_sansho.rikishi_id),
                                rank_jp=excluded.rank_jp, shikona=excluded.shikona,
                                award_count_note=excluded.award_count_note, display_text=excluded.display_text
                            """,
                            (bid, blabel, award_name, sort_order, sdb_id, rid, rank_jp, shikona, cnt_note, pt),
                        )
                        if rid is not None:
                            ch = {"技能賞": "技", "殊勲賞": "殊", "敢闘賞": "敢"}.get(award_name, "")
                            if ch:
                                cur_aw = conn.execute(
                                    "SELECT award_marks FROM banzuke WHERE basho_id = ? AND rikishi_id = ?",
                                    (bid, rid),
                                ).fetchone()
                                ex = str(cur_aw[0] or "") if cur_aw else ""
                                prefix = "".join(c for c in ex if c in "優同準")
                                suffix = "".join(c for c in "技殊敢" if c == ch or c in ex)
                                conn.execute(
                                    "UPDATE banzuke SET award_marks = ? WHERE basho_id = ? AND rikishi_id = ?",
                                    (prefix + suffix, bid, rid),
                                )
                        s_count += 1
      except Exception as e:
        print(f"[CloudUpdate] Warning: Sansho fetch skipped: {e}", flush=True)

    print(f"[CloudUpdate] Yusho={y_count}, Sansho={s_count}", flush=True)
    return y_count, s_count


def _reconcile_basho_derived_fields(conn: sqlite3.Connection, basho_id: str) -> Set[int]:
    """Ensure kaimei history, highest_rank/highest_rank_sumodb, promo milestones, and heya roster stay in sync."""
    reconciled_rids: Set[int] = set()
    b_row = conn.execute("SELECT name_jp FROM basho WHERE basho_id = ?", (basho_id,)).fetchone()
    promo_label = str(b_row[0]).strip() if (b_row and b_row[0]) else f"{basho_id[:4]}年{int(basho_id[4:6])}月場所"
    max_bid_row = conn.execute("SELECT MAX(basho_id) FROM banzuke").fetchone()
    max_bid = str(max_bid_row[0] or "") if max_bid_row else ""
    is_latest = (not max_bid) or (basho_id >= max_bid)

    for km in conn.execute(
        "SELECT rikishi_id, old_shikona, new_shikona, kana FROM basho_kaimei WHERE basho_id = ? AND rikishi_id IS NOT NULL ORDER BY sort_order ASC",
        (basho_id,),
    ).fetchall():
        rid = int(km[0])
        later_km = conn.execute(
            "SELECT old_shikona, new_shikona FROM basho_kaimei WHERE rikishi_id = ? AND basho_id > ? ORDER BY basho_id DESC, sort_order DESC LIMIT 1",
            (rid, basho_id),
        ).fetchone()
        if later_km is not None:
            later_old = _base_shikona(later_km[0])
            later_new = _base_shikona(later_km[1])
            cur_h_row = conn.execute("SELECT shikona_history FROM rikishi WHERE id = ?", (rid,)).fetchone()
            h_toks = [_base_shikona(t) for t in str(cur_h_row[0] or "").split("→") if _base_shikona(t)] if cur_h_row else []
            last_h = h_toks[-1] if h_toks else ""
            prev_h = h_toks[-2] if len(h_toks) >= 2 else ""
            later_applied = (
                _norm_shikona_glyphs(last_h) == _norm_shikona_glyphs(later_new)
                and (not later_old or _norm_shikona_glyphs(prev_h) == _norm_shikona_glyphs(later_old))
            )
            old_b = _base_shikona(km[1])
            if later_applied or (h_toks and (not old_b or _norm_shikona_glyphs(last_h) != _norm_shikona_glyphs(old_b))):
                continue
        _append_shikona_history_db(conn, rid, basho_id, km[1], km[2], km[3])
        reconciled_rids.add(rid)

    bz_rows = conn.execute(
        """
        SELECT b.rikishi_id, b.division_code, b.rank_value, COALESCE(b.rank_name, ''),
               COALESCE(b.full_rank_name, ''), COALESCE(b.side, 'east'),
               COALESCE(b.shikona, ''), b.shikona_kana, COALESCE(b.is_division_debut, 0),
               r.highest_rank, r.highest_rank_sumodb, r.nsk_id, r.heya_id,
               r.shin_juryo_raw, r.shin_nyumaku_raw, r.shin_sanyaku_raw,
               r.ozeki_promo_raw, r.yokozuna_promo_raw
        FROM banzuke b
        JOIN rikishi r ON r.id = b.rikishi_id
        WHERE b.basho_id = ? AND b.division_code BETWEEN 1 AND 6
        """,
        (basho_id,),
    ).fetchall()

    for r in bz_rows:
        rid, div_c, rv, rname, full_rn, side, sh, kana, is_deb = (
            int(r[0]), int(r[1]), r[2], str(r[3] or ""), str(r[4] or ""),
            str(r[5] or "east"), str(r[6] or ""), r[7], int(r[8] or 0)
        )
        cur_hr, cur_hr_sdb = r[9], r[10]
        if rname and "付出" not in rname:
            clean_rn = re.sub(r"^[東西張出]+", "", clean_text(rname)).strip()
            cur_t, cur_n = _rank_tier_and_norm(div_c, rv, clean_rn)
            if cur_t <= 10 and cur_n < 99999:
                off_t, off_n = _parse_rank_str_tier_norm(cur_hr)
                sdb_t, sdb_n = _parse_rank_str_tier_norm(cur_hr_sdb)
                up_off = (cur_t, cur_n) < (off_t, off_n)
                up_sdb = bool(cur_hr_sdb) and ((cur_t, cur_n) < (sdb_t, sdb_n))
                if up_off or up_sdb:
                    new_off = clean_rn if up_off else cur_hr
                    new_sdb = _format_sumodb_highest_rank(div_c, clean_rn, rv) if up_sdb else cur_hr_sdb
                    conn.execute(
                        "UPDATE rikishi SET highest_rank = ?, highest_rank_sumodb = ? WHERE id = ?",
                        (new_off, new_sdb, rid),
                    )
                    reconciled_rids.add(rid)
                if is_deb == 1 and cur_t <= 6:
                    promo_col_map = {
                        6: ("shin_juryo_raw", r[13]),
                        5: ("shin_nyumaku_raw", r[14]),
                        4: ("shin_sanyaku_raw", r[15]),
                        3: ("shin_sanyaku_raw", r[15]),
                        2: ("ozeki_promo_raw", r[16]),
                        1: ("yokozuna_promo_raw", r[17]),
                    }
                    col_name, existing_val = promo_col_map.get(cur_t, (None, None))
                    if col_name and not (existing_val and str(existing_val).strip()):
                        conn.execute(
                            f"UPDATE rikishi SET {col_name} = ? WHERE id = ? AND ({col_name} IS NULL OR {col_name} = '')",
                            (promo_label, rid),
                        )
                        reconciled_rids.add(rid)

    if is_latest and len(bz_rows) >= 400:
        now_ts = now_iso()
        for r in bz_rows:
            div_c, rv, rname, full_rn, side, sh, kana = int(r[1]), r[2], str(r[3] or ""), str(r[4] or ""), str(r[5] or "east"), str(r[6] or ""), r[7]
            nsk_id, heya_id = r[11], r[12]
            if nsk_id is None or heya_id is None:
                continue
            div_name = DIVISION_CODE_TO_NAME.get(div_c, "幕内")
            side_code = 2 if side == "west" else 1
            _, norm_rv = _rank_tier_and_norm(div_c, rv, rname)
            sort_ord = norm_rv * 2 + (side_code - 1)
            rank_disp = full_rn or f"{'西' if side_code == 2 else '東'}{rname}"
            base_sh = _base_shikona(sh) or sh.strip()
            ex = conn.execute("SELECT heya_id FROM heya_rikishi_roster WHERE nsk_id = ? LIMIT 1", (int(nsk_id),)).fetchone()
            if ex and int(ex[0]) != int(heya_id):
                conn.execute("DELETE FROM heya_rikishi_roster WHERE nsk_id = ?", (int(nsk_id),))
            conn.execute(
                """
                INSERT INTO heya_rikishi_roster (
                    heya_id, nsk_id, division, division_code, side_code,
                    rank_name, shikona, shikona_kana, profile_url, hoshitori_url, sort_order, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, ?)
                ON CONFLICT(heya_id, nsk_id) DO UPDATE SET
                    division=excluded.division,
                    division_code=excluded.division_code,
                    side_code=excluded.side_code,
                    rank_name=excluded.rank_name,
                    shikona=excluded.shikona,
                    shikona_kana=COALESCE(excluded.shikona_kana, heya_rikishi_roster.shikona_kana),
                    sort_order=excluded.sort_order,
                    updated_at=excluded.updated_at
                """,
                (int(heya_id), int(nsk_id), div_name, div_c, side_code, rank_disp, base_sh, kana, f"/ResultRikishiData/profile/{int(nsk_id)}/", sort_ord, now_ts),
            )
        conn.execute(
            "DELETE FROM heya_rikishi_roster WHERE nsk_id IN (SELECT nsk_id FROM rikishi WHERE nsk_id IS NOT NULL AND is_retired = 1)"
        )

    return reconciled_rids


def _recompute_banzuke_and_rikishi_aggregates(conn: sqlite3.Connection, basho_id: str) -> Set[int]:
    """Recompute banzuke W/L/hoshi from torikumi (when ahead of SumoDB Banzuke) and refresh rikishi career/makuuchi/award counters."""
    # 1. Backfill banzuke W/L/hoshi from torikumi whenever torikumi has more decided bouts than banzuke
    t_rows = conn.execute(
        """
        SELECT day, east_rikishi_id, west_rikishi_id, winner_side, is_fusensho,
               east_rank, west_rank, division_code, kimarite_name
        FROM torikumi
        WHERE basho_id = ? AND is_playoff = 0
        ORDER BY day ASC, bout_order ASC
        """,
        (basho_id,),
    ).fetchall()
    if t_rows:
        per_rik: Dict[int, Dict[int, str]] = {}
        wl_counts: Dict[int, List[int]] = {}  # rid -> [wins, losses, draws]
        decided_days_by_div: Dict[int, Set[int]] = {}
        undecided_on_day_by_rik: Dict[int, Set[int]] = {}
        undecided_day15_divs: Set[int] = set()
        for tr in t_rows:
            day, e_rid, w_rid, ws, fusen, e_rk, w_rk, div_c, kim = (
                int(tr[0]), int(tr[1]), int(tr[2]), str(tr[3] or "none"),
                int(tr[4] or 0), str(tr[5] or ""), str(tr[6] or ""), int(tr[7] or 1), str(tr[8] or "")
            )
            is_f = fusen == 1 or kim.strip() == "不戦"
            is_hansoku = kim.strip() == "反則"
            if ws == "east":
                is_kb = (div_c == 1 and not is_f and not is_hansoku and "横" in w_rk and "前" in e_rk and not any(x in e_rk for x in ("横", "大", "関", "小", "相撲")))
                e_ch = "★" if is_kb else ("□" if is_f else "○")
                w_ch = "■" if is_f else "●"
                wl_counts.setdefault(e_rid, [0, 0, 0])[0] += 1
                wl_counts.setdefault(w_rid, [0, 0, 0])[1] += 1
            elif ws == "west":
                is_kb = (div_c == 1 and not is_f and not is_hansoku and "横" in e_rk and "前" in w_rk and not any(x in w_rk for x in ("横", "大", "関", "小", "相撲")))
                w_ch = "★" if is_kb else ("□" if is_f else "○")
                e_ch = "■" if is_f else "●"
                wl_counts.setdefault(w_rid, [0, 0, 0])[0] += 1
                wl_counts.setdefault(e_rid, [0, 0, 0])[1] += 1
            elif is_f:
                e_ch, w_ch = "■", "■"
                wl_counts.setdefault(e_rid, [0, 0, 0])[1] += 1
                wl_counts.setdefault(w_rid, [0, 0, 0])[1] += 1
            elif ws == "draw":
                e_ch, w_ch = "△", "△"
                wl_counts.setdefault(e_rid, [0, 0, 0])[2] += 1
                wl_counts.setdefault(w_rid, [0, 0, 0])[2] += 1
            else:
                undecided_on_day_by_rik.setdefault(e_rid, set()).add(day)
                undecided_on_day_by_rik.setdefault(w_rid, set()).add(day)
                if day == 15:
                    undecided_day15_divs.add(div_c)
                continue
            decided_days_by_div.setdefault(div_c, set()).add(day)
            per_rik.setdefault(e_rid, {})[day] = e_ch
            per_rik.setdefault(w_rid, {})[day] = w_ch

        for rid, day_map in per_rik.items():
            bz = conn.execute(
                "SELECT wins, losses, absences, hoshi_str, record_raw, division_code, is_retired_at_basho FROM banzuke WHERE basho_id = ? AND rikishi_id = ?",
                (basho_id, rid),
            ).fetchone()
            if not bz:
                continue
            cur_dec = int(bz[0] or 0) + int(bz[1] or 0)
            cur_abs = int(bz[2] or 0)
            cur_hoshi = str(bz[3] or "")
            cur_rec = str(bz[4] or "")
            div_c = int(bz[5] or 1)
            is_ret_at_b = int(bz[6] or 0) == 1
            w_cnt, l_cnt, d_cnt = wl_counts.get(rid, [0, 0, 0])
            new_dec = w_cnt + l_cnt

            div_days = decided_days_by_div.get(div_c, set())
            target_day = max(div_days) if div_days else max(day_map.keys())
            rik_undec = undecided_on_day_by_rik.get(rid, set())
            eff_day = target_day - 1 if (target_day in rik_undec and target_day not in day_map) else target_day
            eff_day = max(eff_day, max(day_map.keys()))
            contiguous = all(d in div_days for d in range(1, eff_day + 1))
            abs_cnt = cur_abs
            if div_c in (1, 2):
                hoshi = "".join(day_map.get(d, "-") for d in range(1, eff_day + 1))
                if contiguous:
                    abs_cnt = max(0, eff_day - new_dec - d_cnt)
            else:
                hoshi = "".join(day_map.get(d, "-") for d in range(1, eff_day + 1))
                if eff_day == 15 and div_c not in undecided_day15_divs and contiguous:
                    abs_cnt = max(0, 7 - new_dec - d_cnt)

            has_rich_suffix = any(ch in cur_rec for ch in "優同準殊敢技引分")
            should_update = (new_dec > cur_dec) or (
                new_dec == cur_dec
                and not is_ret_at_b
                and not has_rich_suffix
                and (abs_cnt > cur_abs or (contiguous and len(hoshi) > len(cur_hoshi)))
            )
            if should_update:
                rec_raw = f"{w_cnt}勝{l_cnt}敗{f'{abs_cnt}休' if abs_cnt > 0 else ''}"
                conn.execute(
                    "UPDATE banzuke SET wins = ?, losses = ?, absences = ?, hoshi_str = ?, record_raw = ? WHERE basho_id = ? AND rikishi_id = ?",
                    (w_cnt, l_cnt, abs_cnt, hoshi, rec_raw, basho_id, rid),
                )

        # 1b. Self-compute post-Senshuraku 優 / 同 / 準 award_marks when Makuuchi Day 15 is finished
        makuuchi_days = decided_days_by_div.get(1, set())
        makuuchi_finished = (
            15 in makuuchi_days
            and 1 not in undecided_day15_divs
            and all(d in makuuchi_days for d in range(1, 16))
        )
        if makuuchi_finished:
            auth_champ_by_div: Dict[int, int] = {}
            for dc_row in conn.execute(
                "SELECT division_code, rikishi_id FROM all_time_yusho WHERE basho_id = ? AND rikishi_id IS NOT NULL",
                (basho_id,),
            ).fetchall():
                dc_val = int(dc_row[0])
                if 1 <= dc_val <= 6 and dc_val not in auth_champ_by_div:
                    auth_champ_by_div[dc_val] = int(dc_row[1])

            po_dec: Dict[int, int] = {}
            po_undec: Dict[int, int] = {}
            po_prev_winner: Dict[int, int] = {}
            po_final_winner: Dict[int, int] = {}
            for po in conn.execute(
                """
                SELECT division_code, winner_rikishi_id, winner_side, is_fusensho
                FROM torikumi
                WHERE basho_id = ? AND is_playoff = 1
                ORDER BY day ASC, bout_order ASC
                """,
                (basho_id,),
            ).fetchall():
                p_div = int(po[0] or 1)
                p_win = int(po[1]) if po[1] is not None else None
                p_ws = str(po[2] or "").strip()
                p_f = int(po[3] or 0) == 1
                if p_win is not None or p_ws == "draw" or p_f:
                    po_dec[p_div] = po_dec.get(p_div, 0) + 1
                    if p_win is not None:
                        if p_div in po_final_winner:
                            po_prev_winner[p_div] = po_final_winner[p_div]
                        po_final_winner[p_div] = p_win
                else:
                    po_undec[p_div] = po_undec.get(p_div, 0) + 1

            bz_by_div: Dict[int, List[Tuple[int, int, str]]] = {}
            for bz_r in conn.execute(
                "SELECT division_code, rikishi_id, COALESCE(wins, 0), COALESCE(award_marks, '') FROM banzuke WHERE basho_id = ? AND division_code BETWEEN 1 AND 6",
                (basho_id,),
            ).fetchall():
                dc_v, r_id, w_v, aw_v = int(bz_r[0]), int(bz_r[1]), int(bz_r[2]), str(bz_r[3] or "")
                eff_w = wl_counts.get(r_id, [w_v, 0, 0])[0] if r_id in wl_counts else w_v
                bz_by_div.setdefault(dc_v, []).append((r_id, eff_w, aw_v))

            for div_c in range(1, 7):
                if div_c in undecided_day15_divs:
                    continue
                entries = bz_by_div.get(div_c, [])
                if not entries:
                    continue
                max_w = max(w_v for _, w_v, _ in entries)
                if max_w <= 0:
                    continue
                leaders = [(r_id, aw_v) for r_id, w_v, aw_v in entries if w_v == max_w]
                leader_ids = {r_id for r_id, _ in leaders}
                updates: Dict[int, Tuple[str, str]] = {}  # rid -> (prefix, existing_aw)
                if len(leaders) == 1:
                    r_id, aw_v = leaders[0]
                    updates[r_id] = ("優", aw_v)
                    if div_c == 1:
                        lower_wins = [w_v for _, w_v, _ in entries if w_v < max_w]
                        sec_w = max(lower_wins) if lower_wins else 0
                        if sec_w > 0:
                            for r2, w2, aw2 in entries:
                                if w2 == sec_w:
                                    updates[r2] = ("準", aw2)
                elif len(leaders) > 1:
                    fw = po_final_winner.get(div_c)
                    verified_po = (
                        fw
                        if (
                            po_undec.get(div_c, 0) == 0
                            and fw in leader_ids
                            and po_dec.get(div_c, 0) >= len(leaders) - 1
                            and (len(leaders) not in (3, 5, 6) or fw == po_prev_winner.get(div_c))
                        )
                        else None
                    )
                    auth_c = auth_champ_by_div.get(div_c)
                    champ = auth_c if auth_c in leader_ids else verified_po
                    if champ is not None:
                        for r_id, aw_v in leaders:
                            updates[r_id] = ("優" if r_id == champ else "同", aw_v)

                for r_id, (prefix, existing_aw) in updates.items():
                    sansho_part = "".join(ch for ch in existing_aw if ch not in "優同準")
                    merged_aw = f"{prefix}{sansho_part}"
                    if merged_aw != existing_aw:
                        conn.execute(
                            "UPDATE banzuke SET award_marks = ? WHERE basho_id = ? AND rikishi_id = ?",
                            (merged_aw, basho_id, r_id),
                        )

    # 2. Recompute rikishi career/makuuchi/yusho/sansho/kinboshi counters for everyone touched in basho_id
    rids: Set[int] = set()
    for sql in (
        "SELECT DISTINCT rikishi_id FROM banzuke WHERE basho_id = ?",
        "SELECT DISTINCT rikishi_id FROM all_time_yusho WHERE basho_id = ? AND rikishi_id IS NOT NULL",
        "SELECT DISTINCT rikishi_id FROM all_time_sansho WHERE basho_id = ? AND rikishi_id IS NOT NULL",
    ):
        for r in conn.execute(sql, (basho_id,)).fetchall():
            rids.add(int(r[0]))
    if not rids:
        return rids

    rid_list = sorted(rids)
    for start in range(0, len(rid_list), 400):
        sub = rid_list[start:start + 400]
        ph = ",".join("?" for _ in sub)
        for row in conn.execute(
            f"""
            SELECT rikishi_id,
                   SUM(CASE WHEN division_code BETWEEN 1 AND 6 AND rank_name != '番付外' AND rank_name NOT LIKE '%前相%' AND (rank_value IS NULL OR rank_value < 1200) THEN COALESCE(wins, 0) ELSE 0 END),
                   SUM(CASE WHEN division_code BETWEEN 1 AND 6 AND rank_name != '番付外' AND rank_name NOT LIKE '%前相%' AND (rank_value IS NULL OR rank_value < 1200) THEN COALESCE(losses, 0) ELSE 0 END),
                   SUM(CASE WHEN division_code BETWEEN 1 AND 6 AND rank_name != '番付外' AND rank_name NOT LIKE '%前相%' AND (rank_value IS NULL OR rank_value < 1200) THEN COALESCE(absences, 0) ELSE 0 END),
                   SUM(CASE WHEN division_code != 8 AND rank_name != '番付外' AND (rank_value IS NULL OR rank_value < 1200) AND (wins IS NOT NULL OR losses IS NOT NULL OR absences IS NOT NULL OR division_code = 7) THEN 1 ELSE 0 END),
                   SUM(CASE WHEN division_code = 1 AND rank_name != '番付外' AND (rank_value IS NULL OR rank_value < 1200) THEN COALESCE(wins, 0) ELSE 0 END),
                   SUM(CASE WHEN division_code = 1 AND rank_name != '番付外' AND (rank_value IS NULL OR rank_value < 1200) THEN COALESCE(losses, 0) ELSE 0 END),
                   SUM(CASE WHEN division_code = 1 AND rank_name != '番付外' AND (rank_value IS NULL OR rank_value < 1200) THEN COALESCE(absences, 0) ELSE 0 END),
                   SUM(CASE WHEN division_code = 1 AND rank_name != '番付外' AND (rank_value IS NULL OR rank_value < 1200) AND (wins IS NOT NULL OR losses IS NOT NULL OR absences IS NOT NULL) THEN 1 ELSE 0 END),
                   SUM(CASE WHEN division_code = 1 AND (award_marks LIKE '%準%' OR award_marks LIKE '%同%') THEN 1 ELSE 0 END),
                   MAX(CASE WHEN division_code BETWEEN 1 AND 6 AND rank_name != '番付外' AND rank_name NOT LIKE '%前相%' AND (rank_value IS NULL OR rank_value < 1200) AND (wins IS NOT NULL OR losses IS NOT NULL) THEN 1 ELSE 0 END)
            FROM banzuke
            WHERE rikishi_id IN ({ph})
            GROUP BY rikishi_id
            """,
            tuple(sub),
        ).fetchall():
            if int(row[10] or 0) != 1:
                continue
            rid, cw, cl, ca, cb, mw, ml, ma, mb, jun_y = [int(row[i] or 0) for i in range(10)]
            c_raw = f"{cw}勝{cl}敗{f'{ca}休' if ca > 0 else ''}({cb}場所)"
            m_raw = f"{mw}勝{ml}敗{f'{ma}休' if ma > 0 else ''}({mb}場所)"
            conn.execute(
                """
                UPDATE rikishi SET
                    career_wins = ?, career_losses = ?, career_absences = ?, career_basho_count = ?,
                    career_record_raw = ?,
                    makuuchi_wins = CASE WHEN ? > 0 THEN ? ELSE makuuchi_wins END,
                    makuuchi_losses = CASE WHEN ? > 0 THEN ? ELSE makuuchi_losses END,
                    makuuchi_absences = CASE WHEN ? > 0 THEN ? ELSE makuuchi_absences END,
                    makuuchi_basho_count = CASE WHEN ? > 0 THEN ? ELSE makuuchi_basho_count END,
                    makuuchi_record_raw = CASE WHEN ? > 0 THEN ? ELSE makuuchi_record_raw END,
                    jun_yusho_makuuchi = ?
                WHERE id = ? AND (debut_basho IS NULL OR debut_basho >= '195801')
                """,
                (cw, cl, ca, cb, c_raw, mb, mw, mb, ml, mb, ma, mb, mb, mb, m_raw, jun_y, rid),
            )
        conn.execute(
            f"""
            UPDATE rikishi SET
                yusho_makuuchi = MAX(COALESCE(yusho_makuuchi, 0), (SELECT COUNT(*) FROM all_time_yusho y WHERE y.rikishi_id = rikishi.id AND y.division_code = 1)),
                yusho_juryo = MAX(COALESCE(yusho_juryo, 0), (SELECT COUNT(*) FROM all_time_yusho y WHERE y.rikishi_id = rikishi.id AND y.division_code = 2)),
                yusho_makushita = MAX(COALESCE(yusho_makushita, 0), (SELECT COUNT(*) FROM all_time_yusho y WHERE y.rikishi_id = rikishi.id AND y.division_code = 3)),
                yusho_sandanme = MAX(COALESCE(yusho_sandanme, 0), (SELECT COUNT(*) FROM all_time_yusho y WHERE y.rikishi_id = rikishi.id AND y.division_code = 4)),
                yusho_jonidan = MAX(COALESCE(yusho_jonidan, 0), (SELECT COUNT(*) FROM all_time_yusho y WHERE y.rikishi_id = rikishi.id AND y.division_code = 5)),
                yusho_jonokuchi = MAX(COALESCE(yusho_jonokuchi, 0), (SELECT COUNT(*) FROM all_time_yusho y WHERE y.rikishi_id = rikishi.id AND y.division_code = 6)),
                shukun_count = MAX(COALESCE(shukun_count, 0), (SELECT COUNT(*) FROM all_time_sansho s WHERE s.rikishi_id = rikishi.id AND s.award_name LIKE '%殊勲%')),
                kanto_count = MAX(COALESCE(kanto_count, 0), (SELECT COUNT(*) FROM all_time_sansho s WHERE s.rikishi_id = rikishi.id AND s.award_name LIKE '%敢闘%')),
                gino_count = MAX(COALESCE(gino_count, 0), (SELECT COUNT(*) FROM all_time_sansho s WHERE s.rikishi_id = rikishi.id AND s.award_name LIKE '%技能%'))
            WHERE id IN ({ph})
            """,
            tuple(sub),
        )

    for (k_rid,) in conn.execute(
        """
        SELECT DISTINCT t.winner_rikishi_id
        FROM torikumi t
        WHERE t.basho_id = ? AND t.division_code = 1 AND t.is_playoff = 0 AND t.is_fusensho = 0
          AND COALESCE(t.kimarite_name, '') != '反則'
          AND t.winner_rikishi_id IS NOT NULL
          AND ((t.winner_rikishi_id = t.east_rikishi_id AND t.west_rank LIKE '%横%' AND t.east_rank NOT LIKE '%横%' AND t.east_rank NOT LIKE '%大関%' AND t.east_rank NOT LIKE '%関脇%' AND t.east_rank NOT LIKE '%小結%')
            OR (t.winner_rikishi_id = t.west_rikishi_id AND t.east_rank LIKE '%横%' AND t.west_rank NOT LIKE '%横%' AND t.west_rank NOT LIKE '%大関%' AND t.west_rank NOT LIKE '%関脇%' AND t.west_rank NOT LIKE '%小結%'))
        """,
        (basho_id,),
    ).fetchall():
        conn.execute(
            """
            UPDATE rikishi SET kinboshi_count = MAX(COALESCE(kinboshi_count, 0), (
                SELECT COUNT(*) FROM torikumi t
                WHERE t.division_code = 1 AND t.is_playoff = 0 AND t.is_fusensho = 0
                  AND COALESCE(t.kimarite_name, '') != '反則'
                  AND t.winner_rikishi_id = ?
                  AND ((t.east_rikishi_id = ? AND t.west_rank LIKE '%横%' AND t.east_rank NOT LIKE '%横%' AND t.east_rank NOT LIKE '%大関%' AND t.east_rank NOT LIKE '%関脇%' AND t.east_rank NOT LIKE '%小結%')
                    OR (t.west_rikishi_id = ? AND t.east_rank LIKE '%横%' AND t.west_rank NOT LIKE '%横%' AND t.west_rank NOT LIKE '%大関%' AND t.west_rank NOT LIKE '%関脇%' AND t.west_rank NOT LIKE '%小結%'))
            )) WHERE id = ?
            """,
            (k_rid, k_rid, k_rid, k_rid),
        )
    return rids


def enrich_basho_from_sumo_api(conn: sqlite3.Connection, basho_id: str) -> None:
    """Enrich basho ISO dates, Japanese date_range_jp & venue_en from sumo-api.com (non-fatal)."""
    try:
        raw = http_get_text(f"{SUMO_API_BASE}/basho/{basho_id}", timeout=15, retries=2)
        obj = json.loads(raw)
        st = (obj.get("startDate") or "")[:10] or None
        en = (obj.get("endDate") or "")[:10] or None
        loc = obj.get("location") or None
        dr_jp = _format_jp_date_range(st, en)
        if st or en or loc or dr_jp:
            conn.execute(
                """
                UPDATE basho SET
                    start_date = COALESCE(start_date, ?),
                    end_date = COALESCE(end_date, ?),
                    date_range_jp = COALESCE(date_range_jp, ?),
                    venue_en = COALESCE(venue_en, ?)
                WHERE basho_id = ?
                """,
                (st, en, dr_jp, loc, basho_id),
            )
    except Exception as e:
        print(f"[CloudUpdate] Info: sumo-api enrichment skipped ({e})", flush=True)


def _rows_to_dicts(conn: sqlite3.Connection, sql: str, params: tuple = ()) -> List[Dict[str, Any]]:
    cur = conn.execute(sql, params)
    cols = [d[0] for d in cur.description]
    return [dict(zip(cols, row)) for row in cur.fetchall()]


def export_patch_from_release_db(
    release_db: Path,
    release_dir: Path,
    basho_ids: List[str],
    touched_rids: Set[int],
    include_heya: bool = False,
    force: bool = False,
) -> Optional[Path]:
    conn = sqlite3.connect(str(release_db))
    conn.row_factory = sqlite3.Row
    ph = ",".join("?" for _ in basho_ids)
    b_tup = tuple(basho_ids)
    primary_basho = max(basho_ids)

    tables_payload: Dict[str, List[Dict[str, Any]]] = {
        "basho": _rows_to_dicts(conn, f"SELECT * FROM basho WHERE basho_id IN ({ph})", b_tup),
        "basho_awards": _rows_to_dicts(conn, f"SELECT * FROM basho_awards WHERE basho_id IN ({ph})", b_tup),
        "basho_kaimei": _rows_to_dicts(conn, f"SELECT * FROM basho_kaimei WHERE basho_id IN ({ph})", b_tup),
        "basho_shindeshi": _rows_to_dicts(conn, f"SELECT * FROM basho_shindeshi WHERE basho_id IN ({ph})", b_tup),
        "basho_intai": _rows_to_dicts(conn, f"SELECT * FROM basho_intai WHERE basho_id IN ({ph})", b_tup),
        "all_time_yusho": _rows_to_dicts(conn, f"SELECT * FROM all_time_yusho WHERE basho_id IN ({ph})", b_tup),
        "all_time_sansho": _rows_to_dicts(conn, f"SELECT * FROM all_time_sansho WHERE basho_id IN ({ph})", b_tup),
        "banzuke": _rows_to_dicts(conn, f"SELECT * FROM banzuke WHERE basho_id IN ({ph})", b_tup),
        "torikumi": _rows_to_dicts(conn, f"SELECT * FROM torikumi WHERE basho_id IN ({ph})", b_tup),
        "rikishi_measurements": _rows_to_dicts(conn, f"SELECT * FROM rikishi_measurements WHERE basho_id IN ({ph})", b_tup),
        "rikishi_shikona_history": _rows_to_dicts(conn, f"SELECT * FROM rikishi_shikona_history WHERE basho_id IN ({ph})", b_tup),
    }

    for r in tables_payload["banzuke"]:
        if r.get("rikishi_id") is not None:
            touched_rids.add(int(r["rikishi_id"]))
    for r in tables_payload["torikumi"]:
        if r.get("east_rikishi_id") is not None:
            touched_rids.add(int(r["east_rikishi_id"]))
        if r.get("west_rikishi_id") is not None:
            touched_rids.add(int(r["west_rikishi_id"]))

    sorted_rids = sorted(touched_rids)
    new_images: List[Dict[str, str]] = []
    if sorted_rids:
        r_ph = ",".join("?" for _ in sorted_rids)
        r_tup = tuple(sorted_rids)
        rik_rows = _rows_to_dicts(conn, f"SELECT * FROM rikishi WHERE id IN ({r_ph})", r_tup)
        tables_payload["rikishi"] = rik_rows
        seen_img: Set[str] = set()
        for rr in rik_rows:
            for lp_col, url_col, base in [
                ("photo_local_path", "photo_url", JSA_BASE),
                ("thumb_local_path", "thumb_url", JSA_BASE),
                ("sumodb_photo_local_path", "sumodb_photo_url", ""),
                ("tegata_local_path", "tegata_url", ""),
            ]:
                lp, u = rr.get(lp_col), rr.get(url_col)
                if lp and u and lp not in seen_img:
                    full_u = u if str(u).startswith("http") else (base + (u if str(u).startswith("/") else "/" + str(u)))
                    new_images.append({"local_path": str(lp), "url": full_u})
                    seen_img.add(str(lp))

        # Refresh FTS5 in local release_db too (including rikishi_shikona_history)
        with conn:
            conn.execute(f"DELETE FROM rikishi_fts WHERE rikishi_id IN ({r_ph})", r_tup)
            hist_map: Dict[int, List[str]] = {}
            for hr in conn.execute(
                f"SELECT rikishi_id, shikona_jp, shikona_kana, shikona_en, old_shikona_jp FROM rikishi_shikona_history WHERE rikishi_id IN ({r_ph})",
                r_tup,
            ).fetchall():
                hist_map.setdefault(int(hr[0]), []).extend([x for x in hr[1:] if x])
            rk_fts = conn.execute(
                f"""
                SELECT id, shikona, shikona_search, shikona_kana, shikona_en,
                       real_name, real_name_sumodb, shikona_history, shikona_history_sumodb,
                       toshiyori_history, heya_name, heya_en, shusshin, university
                FROM rikishi WHERE id IN ({r_ph})
                """,
                r_tup,
            ).fetchall()
            fts_batch = [(r[0], _build_fts_tokens(list(r[1:]) + hist_map.get(int(r[0]), []))) for r in rk_fts]
            conn.executemany("INSERT INTO rikishi_fts (rikishi_id, tokens) VALUES (?, ?)", fts_batch)

    if include_heya:
        tables_payload["heya"] = _rows_to_dicts(conn, "SELECT * FROM heya")
        tables_payload["heya_staff"] = _rows_to_dicts(conn, "SELECT * FROM heya_staff")
        tables_payload["heya_rikishi_roster"] = _rows_to_dicts(conn, "SELECT * FROM heya_rikishi_roster")

    # Content fingerprint to skip duplicate off-season patches
    fp_bytes = json.dumps(tables_payload, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode("utf-8")
    content_hash = hashlib.sha256(fp_bytes).hexdigest()
    meta_key = f"cloud_patch_hash:{primary_basho}"
    prev_hash_row = conn.execute("SELECT value FROM scrape_meta WHERE key = ?", (meta_key,)).fetchone()
    prev_hash = prev_hash_row[0] if prev_hash_row else None

    if prev_hash == content_hash and not force:
        print(f"[CloudUpdate] No data changes for {primary_basho} (hash={content_hash[:12]}). Skipping duplicate patch.", flush=True)
        conn.close()
        return None

    stamp = datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    patch_id = f"{primary_basho}_{stamp}"
    patch_doc = {
        "format": "grandsumo_patch_v1",
        "patch_id": patch_id,
        "basho_id": primary_basho,
        "basho_ids": basho_ids,
        "created_at": now_iso(),
        "tables": tables_payload,
        "fts_rebuild_rikishi_ids": sorted_rids,
        "new_images": new_images,
    }

    patches_dir = release_dir / "patches"
    patches_dir.mkdir(parents=True, exist_ok=True)
    patch_file = patches_dir / f"patch_{patch_id}.json.gz"
    raw_bytes = json.dumps(patch_doc, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    with gzip.open(patch_file, "wb", compresslevel=6) as f:
        f.write(raw_bytes)

    with conn:
        conn.execute(
            "INSERT INTO scrape_meta(key, value, updated_at) VALUES (?, ?, ?) "
            "ON CONFLICT(key) DO UPDATE SET value=excluded.value, updated_at=excluded.updated_at",
            (meta_key, content_hash, now_iso()),
        )
    ok = conn.execute("PRAGMA quick_check").fetchone()[0]
    conn.close()
    if ok != "ok":
        raise RuntimeError(f"SQLite quick_check failed after update: {ok}")

    # Update manifest.json cleanly
    mf_path = release_dir / "manifest.json"
    mf = json.loads(mf_path.read_text(encoding="utf-8")) if mf_path.exists() else {}
    patches_list = mf.get("patches") or []
    entry = {
        "patch_id": patch_id,
        "basho_id": primary_basho,
        "file": patch_file.name,
        "size_bytes": patch_file.stat().st_size,
        "size_kb": round(patch_file.stat().st_size / 1024.0, 1),
        "sha256": sha256_file(patch_file),
        "created_at": patch_doc["created_at"],
        "row_summary": {k: len(v) for k, v in tables_payload.items() if v},
    }
    # Keep at most 30 recent patches in manifest
    patches_list = [p for p in patches_list if p.get("patch_id") != patch_id]
    patches_list.append(entry)
    patches_list = patches_list[-30:]
    mf["patches"] = patches_list
    mf["latest_patch_id"] = patch_id
    mf["latest_basho_id"] = max(str(mf.get("latest_basho_id") or ""), primary_basho)
    mf["updated_at"] = patch_doc["created_at"]
    mf_path.write_text(json.dumps(mf, ensure_ascii=False, indent=2), encoding="utf-8")

    print(
        f"[CloudUpdate] Exported {patch_file.name} ({entry['size_kb']} KB gz) | rows={entry['row_summary']}",
        flush=True,
    )
    return patch_file


def main() -> None:
    ap = argparse.ArgumentParser(description="Direct sumo_release.db cloud incremental updater.")
    ap.add_argument("--release-dir", default="data/release")
    ap.add_argument("--basho", default=None, help="Explicit YYYYMM basho override")
    ap.add_argument("--include-heya", action="store_true", help="Also export heya/staff/roster tables in patch")
    ap.add_argument("--rebuild-base", action="store_true", help="Re-compress updated sumo_release.db -> sumo_release.db.gz")
    ap.add_argument("--force", action="store_true", help="Force patch export even if content hash matches")
    args = ap.parse_args()

    release_dir = Path(args.release_dir)
    release_db = release_dir / "sumo_release.db"
    if not release_db.exists():
        raise FileNotFoundError(f"Release DB not found: {release_db}")

    t0 = time.time()
    latest_basho, latest_label, latest_day, has_po, prefetched_res, jsa_basho, jsa_name_jp = discover_latest_state()
    target_basho = args.basho or latest_basho
    if args.basho and args.basho != latest_basho:
        latest_day, prefetched_res = 15, None
        try:
            chk_html = http_get_text(f"{SUMODB_BASE}/Results.aspx?b={target_basho}&d=15&l=j")
            m_rd = re.search(r"<select[^>]*id=['\"]xday['\"][^>]*>(.*?)</select>", chk_html, re.S | re.I)
            has_po = bool(m_rd and re.search(r"value=['\"]?16['\"]?", m_rd.group(1)))
            prefetched_res = chk_html
        except Exception:
            has_po = False

    print(
        f"=== CloudUpdate target={target_basho} ({latest_label}) jsa={jsa_basho} latest_day={latest_day} po={has_po} ===",
        flush=True,
    )

    conn = sqlite3.connect(str(release_db))
    conn.row_factory = sqlite3.Row
    sdb_to_rid = {
        int(r[0]): int(r[1])
        for r in conn.execute("SELECT sumodb_id, id FROM rikishi WHERE sumodb_id IS NOT NULL").fetchall()
    }
    heya_to_id: Dict[str, int] = {}
    for r in conn.execute("SELECT heya_id, short_name, name FROM heya").fetchall():
        heya_to_id[clean_text(r["short_name"])] = int(r["heya_id"])
        heya_to_id[clean_text(r["name"])] = int(r["heya_id"])

    with conn:
        touched: Set[int] = set()
        jsa_ok = False
        existing_bz_count = conn.execute("SELECT COUNT(*) FROM banzuke WHERE basho_id = ?", (target_basho,)).fetchone()[0]
        if jsa_basho == target_basho and existing_bz_count < 400:
            try:
                jsa_touched = update_banzuke_from_jsa(conn, target_basho, jsa_name_jp, heya_to_id)
                touched.update(jsa_touched)
                jsa_ok = bool(jsa_touched)
            except Exception as e:
                print(f"[CloudUpdate] Warning: JSA official banzuke sync failed ({e}); continuing with SumoDB.", flush=True)
        try:
            touched.update(update_banzuke_and_events(conn, target_basho, latest_label, sdb_to_rid, heya_to_id))
        except Exception as e:
            if not jsa_ok and existing_bz_count == 0:
                raise
            print(f"[CloudUpdate] Warning: SumoDB banzuke sync skipped ({e}); preserving JSA official data.", flush=True)
        enrich_basho_from_sumo_api(conn, target_basho)
        if latest_day > 0:
            _, t_rids = update_torikumi_days(conn, target_basho, latest_day, has_po, prefetched_res, sdb_to_rid, heya_to_id)
            touched.update(t_rids)
            day15_decided = conn.execute(
                "SELECT COUNT(*) FROM torikumi WHERE basho_id = ? AND division_code = 1 AND day = 15 AND is_playoff = 0 AND winner_side IN ('east', 'west')",
                (target_basho,),
            ).fetchone()[0]
            if latest_day >= 15 and day15_decided >= 10:
                update_yusho_and_sansho_for_basho(conn, {target_basho}, sdb_to_rid)
        touched.update(_recompute_banzuke_and_rikishi_aggregates(conn, target_basho))
        touched.update(_reconcile_basho_derived_fields(conn, target_basho))
    conn.close()

    patch_path = export_patch_from_release_db(
        release_db=release_db,
        release_dir=release_dir,
        basho_ids=[target_basho],
        touched_rids=touched,
        include_heya=args.include_heya,
        force=args.force,
    )

    if args.rebuild_base:
        mf_path = release_dir / "manifest.json"
        mf = json.loads(mf_path.read_text(encoding="utf-8")) if mf_path.exists() else {}
        baked_patch_id = mf.get("latest_patch_id")
        conn_stamp = sqlite3.connect(str(release_db))
        with conn_stamp:
            conn_stamp.execute(
                "CREATE INDEX IF NOT EXISTS idx_torikumi_kimarite_rec ON torikumi(kimarite_name, basho_id DESC, is_playoff DESC, day DESC)"
            )
            conn_stamp.execute(
                "CREATE INDEX IF NOT EXISTS idx_torikumi_basho_playoff_day ON torikumi(basho_id, is_playoff, day, division_code)"
            )
            conn_stamp.execute(
                "CREATE INDEX IF NOT EXISTS idx_all_time_yusho_div_basho ON all_time_yusho(division_code, basho_id DESC)"
            )
            if baked_patch_id:
                # Stamp all manifest patches up to baked_patch_id inside the base DB so fresh downloads don't re-apply them!
                now_ts = now_iso()
                for pe in (mf.get("patches") or []):
                    pid = pe.get("patch_id")
                    if not pid:
                        continue
                    conn_stamp.execute(
                        "INSERT INTO scrape_meta(key, value, updated_at) VALUES (?, ?, ?) "
                        "ON CONFLICT(key) DO UPDATE SET value=excluded.value, updated_at=excluded.updated_at",
                        (f"patch_applied:{pid}", pe.get("basho_id") or target_basho, now_ts),
                    )
                    if pid == baked_patch_id:
                        break
        conn_stamp.close()

        gz_out = release_dir / "sumo_release.db.gz"
        compress_db_gz(release_db, gz_out)
        if mf_path.exists():
            arts = mf.setdefault("artifacts", {})
            arts["sumo_release.db.gz"] = {
                "file": "sumo_release.db.gz",
                "size_bytes": gz_out.stat().st_size,
                "size_mb": round(gz_out.stat().st_size / (1024 * 1024), 2),
                "sha256": sha256_file(gz_out),
            }
            if baked_patch_id:
                mf["base_db_patch_id"] = baked_patch_id
            mf["updated_at"] = now_iso()
            mf_path.write_text(json.dumps(mf, ensure_ascii=False, indent=2), encoding="utf-8")

    print(f"=== CloudUpdate complete in {time.time() - t0:.2f}s (patch={patch_path.name if patch_path else 'none'}) ===", flush=True)


if __name__ == "__main__":
    main()
