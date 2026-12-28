"""Direct Release-DB Cloud Incremental Updater & Patch Publisher (grandsumo_patch_v1).

Runs directly against `data/release/sumo_release.db` (75 MB gzipped on GitHub Releases)
using ONLY Python 3 standard library — designed for automated GitHub Actions runs
(fast 30-min match-day sync + comprehensive daily/weekly 3-source sync) as well as
1-command local updates.

Synthesizes ALL 3 authoritative sources with strict priority rules:
  1. JSA Official (sumo.or.jp):
     - Fastest Banzuke + Kaimei + Intai + Shindeshi + Champions/Sansho
     - Active Rikishi Profiles (--include-profiles): height/weight (also synced to
       rikishi_measurements), tokuiwaza, full shikona/kana, real_name, promos,
       questionnaire, related rikishi, and portrait ETag change detection
     - Official Heya + Staff + Full Roster (--include-heya)
  2. SumoDB (sumodb.sumogames.de):
     - Full 8-division Banzuke (Maezumo/Banzukegai, prev_rank, hoshi, university, awards)
     - Live 6-division daily Torikumi + Day 16 playoffs
     - All-time Yusho & Sansho fallback + Rikishi.aspx deep metadata (shikona_history_sumodb,
       university, toshiyori_history, career breakdowns)
  3. Sumo-API (sumo-api.com/api):
     - Basho ISO dates & venue_en
     - One-shot active rikishi master (sumo_api_id / sumodb_id cross-linking, English names,
       historical measurement fallback)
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
from scrape_heya import extract_main_content, parse_heya_detail, parse_heya_index, parse_staff_profile_page
from scrape_rikishi import is_valid_rikishi_profile, parse_rikishi_profile
from scrape_sumodb_banzuke import _extract_rikishi_link, _parse_td_list, parse_banzuke_page
from scrape_sumodb_rikishi import parse_rikishi_page as parse_sumodb_rikishi_page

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


def http_head_signature(url: str, timeout: int = 12) -> Optional[str]:
    """Return a compact remote change fingerprint (ETag or Last-Modified|Content-Length) via HEAD."""
    try:
        req = urllib.request.Request(url, method="HEAD", headers={"User-Agent": UA})
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            etag = (resp.headers.get("ETag") or "").strip().strip('"')
            if etag:
                return f"etag:{etag}"
            lm = (resp.headers.get("Last-Modified") or "").strip()
            cl = (resp.headers.get("Content-Length") or "").strip()
            if lm or cl:
                return f"lm:{lm}|cl:{cl}"
    except Exception:
        return None
    return None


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
    except Exception as e:
        print(f"[CloudUpdate] Warning: SumoDB Banzuke.aspx discovery failed ({e}); continuing with Results.aspx / JSA.", flush=True)
    time.sleep(0.35)
    try:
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
        print(f"[CloudUpdate] Warning: SumoDB Results.aspx discovery failed ({e}); relying on Banzuke / JSA.", flush=True)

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
    norm_s = normalize_search_text(_base_shikona(shikona))
    if norm_s:
        cands = conn.execute(
            """
            SELECT id, heya_name, shikona FROM rikishi
            WHERE sumodb_id IS NULL AND is_retired = 0
              AND (data_source IN ('live_sumodb', 'jsa')
                   OR (current_rank IS NOT NULL AND current_rank != '')
                   OR (debut_basho IS NOT NULL AND debut_basho >= '202001'))
              AND (shikona_search = ? OR shikona_search LIKE ? OR shikona = ? OR shikona LIKE ?)
            """,
            (norm_s, f"{norm_s}%", shikona, f"{shikona}%"),
        ).fetchall()
        clean_h = clean_text(heya_name).removesuffix("部屋") if heya_name else ""
        compatible = [
            c_row for c_row in cands
            if _norm_shikona_glyphs(_base_shikona(c_row["shikona"] or "")) == _norm_shikona_glyphs(_base_shikona(shikona))
            and (
                (not clean_h)
                or (not clean_text(c_row["heya_name"] or "").removesuffix("部屋"))
                or (clean_text(c_row["heya_name"] or "").removesuffix("部屋") == clean_h)
            )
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
                norm_j = normalize_search_text(_base_shikona(jsa_name))
                if norm_j:
                    cands = conn.execute(
                        """
                        SELECT id, shikona, shikona_kana, heya_name FROM rikishi
                        WHERE nsk_id IS NULL AND is_retired = 0
                          AND (data_source IN ('live_sumodb', 'jsa')
                               OR (current_rank IS NOT NULL AND current_rank != '')
                               OR (debut_basho IS NOT NULL AND debut_basho >= ?)
                               OR (data_source = 'sumodb' AND (
                                   EXISTS (SELECT 1 FROM banzuke b WHERE b.rikishi_id = rikishi.id AND b.basho_id >= ?)
                                   OR EXISTS (SELECT 1 FROM torikumi t WHERE (t.east_rikishi_id = rikishi.id OR t.west_rikishi_id = rikishi.id) AND t.basho_id >= ?)
                               )))
                          AND (shikona_search = ? OR shikona_search LIKE ? OR shikona = ? OR shikona LIKE ?)
                        """,
                        (recent_cutoff, recent_cutoff, recent_cutoff, norm_j, f"{norm_j}%", jsa_name, f"{jsa_name}%"),
                    ).fetchall()
                    clean_h = clean_text(heya_name).removesuffix("部屋") if heya_name else ""
                    compatible = [
                        c_row for c_row in cands
                        if _norm_shikona_glyphs(_base_shikona(c_row["shikona"] or "")) == _norm_shikona_glyphs(_base_shikona(jsa_name))
                        and (
                            (not clean_h)
                            or (not clean_text(c_row["heya_name"] or "").removesuffix("部屋"))
                            or (clean_text(c_row["heya_name"] or "").removesuffix("部屋") == clean_h)
                        )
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
                        shikona, shikona_search, shikona_kana, shikona_history,
                        current_rank, heya_id, heya_name, shusshin, debut_basho, highest_rank
                    )
                    VALUES (?, 'jsa', ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        nsk_id,
                        f"/ResultRikishiData/profile/{nsk_id}/",
                        jsa_name,
                        normalize_search_text(jsa_name),
                        jsa_kana,
                        jsa_name,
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
                        current_rank = CASE
                            WHEN is_retired = 1 AND (intai_basho IS NULL OR intai_basho >= ?) THEN NULL
                            ELSE ?
                        END,
                        heya_id = COALESCE(?, heya_id),
                        heya_name = COALESCE(?, heya_name),
                        is_retired = CASE
                            WHEN is_retired = 1 AND (intai_basho IS NULL OR intai_basho >= ?) THEN 1
                            ELSE 0
                        END
                    WHERE id = ?
                    """,
                    (basho_id, item["full_rank_name"], heya_id, heya_name, basho_id, rid),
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
                ex_km_cnt = conn.execute("SELECT COUNT(*) FROM basho_kaimei WHERE basho_id = ?", (basho_id,)).fetchone()[0]
                if len(parsed_km) >= int(ex_km_cnt or 0):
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
                else:
                    print(f"[CloudUpdate] Warning: JSA kaimei {basho_id} has fewer rows ({len(parsed_km)} < {ex_km_cnt}); keeping existing.", flush=True)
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
                height_cm=COALESCE(banzuke.height_cm, excluded.height_cm),
                weight_kg=COALESCE(banzuke.weight_kg, excluded.weight_kg),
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

        # Keep active rikishi summary & measurements fresh (never clobber fresher JSA height/weight,
        # never overwrite JSA Kanji rank with SumoDB Arabic, and never un-retire a mid-/post-basho JSA retiree!)
        if is_latest_basho:
            new_heya = e.get("heya_name_at_basho")
            new_heya_id = heya_to_id.get(clean_text(new_heya)) if new_heya else None
            canonical_full_rank = ex.get("full_rank_name") or e["full_rank_name"]
            canonical_rank_name = ex.get("rank_name") or e.get("rank_name") or e["full_rank_name"]
            conn.execute(
                """
                UPDATE rikishi SET
                    current_rank = CASE
                        WHEN ? = 1 OR (is_retired = 1 AND (intai_basho IS NULL OR intai_basho >= ?)) THEN NULL
                        ELSE ?
                    END,
                    heya_id = COALESCE(?, heya_id),
                    heya_name = COALESCE(?, heya_name),
                    height_cm = COALESCE(height_cm, ?),
                    weight_kg = COALESCE(weight_kg, ?),
                    is_retired = CASE
                        WHEN ? = 1 OR (is_retired = 1 AND (intai_basho IS NULL OR intai_basho >= ?)) THEN 1
                        ELSE 0
                    END
                WHERE id = ?
                """,
                (
                    e["is_retired_at_basho"], basho_id, canonical_full_rank,
                    new_heya_id, new_heya, e["height_cm"], e["weight_kg"],
                    e["is_retired_at_basho"], basho_id, rid,
                ),
            )
            if e["is_new_highest_rank"]:
                clean_hr = re.sub(r"^[東西張出]+", "", canonical_rank_name).strip()
                sdb_hr = _format_sumodb_highest_rank(int(e["division_code"]), clean_hr or canonical_full_rank, rv)
                conn.execute(
                    "UPDATE rikishi SET highest_rank = ?, highest_rank_sumodb = ? WHERE id = ?",
                    (clean_hr or canonical_full_rank, sdb_hr, rid),
                )
        if e["height_cm"] is not None or e["weight_kg"] is not None:
            conn.execute(
                """
                INSERT INTO rikishi_measurements (rikishi_id, basho_id, height_cm, weight_kg)
                VALUES (?, ?, ?, ?)
                ON CONFLICT(rikishi_id, basho_id) DO UPDATE SET
                    height_cm=COALESCE(rikishi_measurements.height_cm, excluded.height_cm),
                    weight_kg=COALESCE(rikishi_measurements.weight_kg, excluded.weight_kg)
                """,
                (rid, basho_id, e["height_cm"], e["weight_kg"]),
            )

    # Kaimei / Shindeshi / Intai (replace only when new source has >= existing rows so lagging sources never shrink lists)
    if parsed["kaimei"]:
        ex_km = int(conn.execute("SELECT COUNT(*) FROM basho_kaimei WHERE basho_id = ?", (basho_id,)).fetchone()[0] or 0)
        if len(parsed["kaimei"]) >= ex_km:
            conn.execute("DELETE FROM basho_kaimei WHERE basho_id = ?", (basho_id,))
            for km in parsed["kaimei"]:
                rid = sdb_to_rid.get(km["sumodb_id"]) if km["sumodb_id"] else None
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
                        ex_r = conn.execute("SELECT shikona, shikona_kana FROM rikishi WHERE id = ?", (rid,)).fetchone()
                        ex_sh = str(ex_r[0] or "").strip() if ex_r else ""
                        ex_kn = ex_r[1] if ex_r else None
                        ex_parts = re.split(r"[\s\u3000]+", ex_sh, maxsplit=1)
                        km_base = _base_shikona(km["new_shikona"])
                        final_sh = (
                            ex_sh if (ex_parts and _norm_shikona_glyphs(ex_parts[0]) == _norm_shikona_glyphs(km_base))
                            else (f"{km_base} {ex_parts[1].strip()}" if len(ex_parts) == 2 and ex_parts[1].strip() else km["new_shikona"])
                        )
                        new_kn = km["kana"] if km["kana"] else ex_kn
                        if final_sh != ex_sh or new_kn != ex_kn:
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
                            touched_rids.add(rid)
                        conn.execute(
                            "UPDATE banzuke SET shikona = ? WHERE basho_id = ? AND rikishi_id = ?",
                            (final_sh, basho_id, rid),
                        )
        else:
            print(f"[CloudUpdate] Warning: SumoDB kaimei {basho_id} fewer rows ({len(parsed['kaimei'])} < {ex_km}); keeping existing.", flush=True)

    if parsed["shindeshi"]:
        ex_sd = int(conn.execute("SELECT COUNT(*) FROM basho_shindeshi WHERE basho_id = ?", (basho_id,)).fetchone()[0] or 0)
        if len(parsed["shindeshi"]) >= ex_sd:
            conn.execute("DELETE FROM basho_shindeshi WHERE basho_id = ?", (basho_id,))
            for sd in parsed["shindeshi"]:
                rid = sdb_to_rid.get(sd["sumodb_id"]) if sd["sumodb_id"] else None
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
        else:
            print(f"[CloudUpdate] Warning: SumoDB shindeshi {basho_id} fewer rows ({len(parsed['shindeshi'])} < {ex_sd}); keeping existing.", flush=True)

    if parsed["intai"]:
        ex_it = int(conn.execute("SELECT COUNT(*) FROM basho_intai WHERE basho_id = ?", (basho_id,)).fetchone()[0] or 0)
        for it in parsed["intai"]:
            rid = sdb_to_rid.get(it["sumodb_id"]) if it["sumodb_id"] else None
            if rid:
                cur_ret = conn.execute(
                    """
                    UPDATE rikishi
                    SET is_retired = 1, current_rank = NULL, intai_basho = COALESCE(intai_basho, ?)
                    WHERE id = ?
                      AND (COALESCE(is_retired, 0) != 1 OR current_rank IS NOT NULL OR intai_basho IS NULL)
                    """,
                    (basho_id, rid),
                )
                if cur_ret.rowcount > 0:
                    touched_rids.add(rid)
        if len(parsed["intai"]) >= ex_it:
            conn.execute("DELETE FROM basho_intai WHERE basho_id = ?", (basho_id,))
            for it in parsed["intai"]:
                rid = sdb_to_rid.get(it["sumodb_id"]) if it["sumodb_id"] else None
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
        else:
            print(f"[CloudUpdate] Warning: SumoDB intai {basho_id} fewer rows ({len(parsed['intai'])} < {ex_it}); keeping existing.", flush=True)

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

        # Replace per division (never wipe divisions missing from a partial HTML page) and never regress decided results
        bouts_by_div: Dict[int, List[tuple]] = {}
        for row_t in parsed_day_bouts:
            bouts_by_div.setdefault(int(row_t[0]), []).append(row_t)

        for div_code, div_bouts in bouts_by_div.items():
            parsed_dec = 0
            for bt in div_bouts:
                eg, wg = bt[6], bt[11]
                if any(tok in eg or tok in wg for tok in ("fusensho", "shiro", "hansokugachi", "hikiwake", "itamiwake", "azukari")):
                    parsed_dec += 1
            ex_dec = int(conn.execute(
                "SELECT SUM(CASE WHEN (winner_side IS NOT NULL AND winner_side != '' AND winner_side != 'none') OR is_fusensho = 1 THEN 1 ELSE 0 END) "
                "FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = ? AND division_code = ?",
                (basho_id, store_day, is_playoff, div_code),
            ).fetchone()[0] or 0)
            if parsed_dec < ex_dec:
                print(
                    f"[CloudUpdate] Warning: Torikumi {basho_id} d={store_day} po={is_playoff} div={div_code} "
                    f"regressed ({parsed_dec} < {ex_dec} decided); keeping existing.",
                    flush=True,
                )
                continue

            conn.execute(
                "DELETE FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = ? AND division_code = ?",
                (basho_id, store_day, is_playoff, div_code),
            )
            for (
                div_code, bout_order, e_sdb, e_sh, e_rank, e_rec, e_gif,
                w_sdb, w_sh, w_rank, w_rec, w_gif, kim_id, kim_txt, yt_url,
            ) in div_bouts:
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
                parsed_sansho: List[tuple] = []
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
                        parsed_sansho.append((award_name, sort_order, sdb_id, rid, rank_jp, shikona, cnt_note, pt))
                if not parsed_sansho:
                    continue
                ex_s_cnt = int(conn.execute("SELECT COUNT(*) FROM all_time_sansho WHERE basho_id = ?", (bid,)).fetchone()[0] or 0)
                if len(parsed_sansho) < ex_s_cnt:
                    print(f"[CloudUpdate] Warning: SumoDB sansho {bid} fewer rows ({len(parsed_sansho)} < {ex_s_cnt}); keeping existing.", flush=True)
                    continue
                conn.execute("DELETE FROM all_time_sansho WHERE basho_id = ?", (bid,))
                for award_name, sort_order, sdb_id, rid, rank_jp, shikona, cnt_note, pt in parsed_sansho:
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


def _reconcile_basho_derived_fields(conn: sqlite3.Connection, basho_id: str, skip_roster: bool = False) -> Set[int]:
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

    if is_latest and not skip_roster and len(bz_rows) >= 400:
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

        max_decided_any = max((max(ds) for ds in decided_days_by_div.values() if ds), default=0)
        makuuchi_days_pre = decided_days_by_div.get(1, set())
        makuuchi_contiguous_pre = bool(makuuchi_days_pre) and all(d in makuuchi_days_pre for d in range(1, max(makuuchi_days_pre) + 1))

        for bz in conn.execute(
            "SELECT rikishi_id, wins, losses, absences, hoshi_str, record_raw, division_code, is_retired_at_basho FROM banzuke WHERE basho_id = ? AND division_code BETWEEN 1 AND 6",
            (basho_id,),
        ).fetchall():
            rid = int(bz[0])
            cur_dec = int(bz[1] or 0) + int(bz[2] or 0)
            cur_abs = int(bz[3] or 0)
            cur_hoshi = str(bz[4] or "")
            cur_rec = str(bz[5] or "")
            div_c = int(bz[6] or 1)
            is_ret_at_b = int(bz[7] or 0) == 1
            div_days = decided_days_by_div.get(div_c, set())
            if not div_days:
                continue
            day_map = per_rik.get(rid, {})
            w_cnt, l_cnt, d_cnt = wl_counts.get(rid, [0, 0, 0])
            new_dec = w_cnt + l_cnt

            target_day = max(div_days) if div_c in (1, 2) else max_decided_any
            rik_undec = undecided_on_day_by_rik.get(rid, set())
            eff_day = target_day - 1 if (target_day in rik_undec and target_day not in day_map) else target_day
            if day_map:
                eff_day = max(eff_day, max(day_map.keys()))
            if eff_day <= 0:
                continue
            contiguous = (
                all(d in div_days for d in range(1, eff_day + 1))
                if div_c in (1, 2)
                else (makuuchi_contiguous_pre and max(makuuchi_days_pre) >= eff_day)
            )
            # Match Android recomputeBanzukeFromTorikumi: skip lower-division 0-bout rows until Day 15 completes
            if new_dec == 0 and d_cnt == 0 and div_c >= 3 and not (eff_day == 15 and contiguous and div_c not in undecided_day15_divs):
                continue

            abs_cnt = cur_abs
            if div_c in (1, 2):
                # Use '休' for absent Sekitori days when days 1..eff_day are contiguous (matches Android)
                fill_ch = "休" if contiguous else "-"
                hoshi = "".join(day_map.get(d, fill_ch) for d in range(1, eff_day + 1))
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
                and (
                    abs_cnt > cur_abs
                    or (contiguous and len(hoshi) > len(cur_hoshi))
                    or (new_dec == 0 and d_cnt == 0 and abs_cnt > 0 and bz[1] is None)
                )
            )
            if should_update:
                if new_dec == 0 and d_cnt == 0 and abs_cnt > 0:
                    rec_raw = "全休" if ((div_c in (1, 2) and eff_day >= 15) or (div_c >= 3 and eff_day >= 15)) else f"{abs_cnt}休"
                else:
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

    # Ensure metric columns exist even when running against older base DB snapshots
    _rikishi_cols = {r[1] for r in conn.execute("PRAGMA table_info(rikishi)")}
    for _cname, _ctype in (
        ("career_win_rate", "REAL"),
        ("makuuchi_win_rate", "REAL"),
        ("max_consecutive_bouts", "INTEGER"),
        ("max_makuuchi_consecutive_bouts", "INTEGER"),
    ):
        if _cname not in _rikishi_cols:
            conn.execute(f"ALTER TABLE rikishi ADD COLUMN {_cname} {_ctype}")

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
            c_wr = round(100.0 * cw / (cw + cl), 2) if (cw + cl) > 0 else None
            m_wr = round(100.0 * mw / (mw + ml), 2) if (mw + ml) > 0 else None
            conn.execute(
                """
                UPDATE rikishi SET
                    career_wins = ?, career_losses = ?, career_absences = ?, career_basho_count = ?,
                    career_record_raw = ?,
                    career_win_rate = ?,
                    makuuchi_wins = CASE WHEN ? > 0 THEN ? ELSE makuuchi_wins END,
                    makuuchi_losses = CASE WHEN ? > 0 THEN ? ELSE makuuchi_losses END,
                    makuuchi_absences = CASE WHEN ? > 0 THEN ? ELSE makuuchi_absences END,
                    makuuchi_basho_count = CASE WHEN ? > 0 THEN ? ELSE makuuchi_basho_count END,
                    makuuchi_record_raw = CASE WHEN ? > 0 THEN ? ELSE makuuchi_record_raw END,
                    makuuchi_win_rate = CASE WHEN ? > 0 THEN ? ELSE makuuchi_win_rate END,
                    jun_yusho_makuuchi = ?
                WHERE id = ? AND (debut_basho >= '195801' OR (debut_basho IS NULL AND (SELECT MIN(basho_id) FROM banzuke WHERE rikishi_id = rikishi.id) >= '195801'))
                """,
                (cw, cl, ca, cb, c_raw, c_wr, mb, mw, mb, ml, mb, ma, mb, mb, mb, m_raw, mb, m_wr, jun_y, rid),
            )
        # Recompute official JSA consecutive bout streaks for affected wrestlers
        _held_rows = conn.execute(
            "SELECT basho_id FROM banzuke GROUP BY basho_id HAVING SUM(COALESCE(wins, 0)) > 0 ORDER BY basho_id"
        ).fetchall()
        _held_idx = {str(r[0]): i for i, r in enumerate(_held_rows)}
        _latest_held = str(_held_rows[-1][0]) if _held_rows else None
        _latest_in_prog = False
        if _latest_held:
            _fin_cnt = conn.execute(
                "SELECT COUNT(*) FROM banzuke WHERE basho_id = ? AND division_code = 1 AND (COALESCE(wins, 0) + COALESCE(losses, 0) + COALESCE(absences, 0)) >= 15",
                (_latest_held,),
            ).fetchone()[0]
            _latest_in_prog = (_fin_cnt == 0)
        _covid_exempt = {
            (6, "202207"), (1782, "202207"), (2256, "202207"), (2497, "202207"),
            (2098, "202101"), (381, "202009"), (381, "202207"), (405, "202103"),
            (405, "202205"), (575, "202107"), (1335, "202103"), (1365, "202103"),
            (1665, "202103"), (1665, "202105"),
        }
        _fought_chars = set("○●□★☆△◇")
        _brows = conn.execute(
            f"""
            SELECT rikishi_id, basho_id, division_code,
                   COALESCE(wins, 0), COALESCE(losses, 0), COALESCE(absences, 0), hoshi_str
            FROM banzuke
            WHERE rikishi_id IN ({ph}) AND division_code IN (1, 2, 3, 4, 5, 6, 8)
            ORDER BY rikishi_id, basho_id
            """,
            sub,
        ).fetchall()
        _cur_rid = None
        _cur_all = _best_all = _cur_maku = _best_maku = 0
        _prev_hidx = -1
        _upd_streaks = []
        for _rid, _bid, _div, _w, _l, _ab, _hoshi in _brows:
            if _rid != _cur_rid:
                if _cur_rid is not None:
                    _upd_streaks.append((_best_all or None, _best_maku or None, _cur_rid))
                _cur_rid = _rid
                _cur_all = _best_all = _cur_maku = _best_maku = 0
                _prev_hidx = -1
            _hidx = _held_idx.get(str(_bid))
            if _hidx is None:
                continue
            if _prev_hidx >= 0 and (_hidx - _prev_hidx) > 1:
                _cur_all = _cur_maku = 0
            _prev_hidx = _hidx
            if _div == 8:
                _cur_all = _cur_maku = 0
                continue
            _is_cov = (_rid, _bid) in _covid_exempt
            if _w == 0 and _l == 0 and _ab == 0:
                _ongoing_unstarted = _latest_in_prog and str(_bid) == _latest_held and (not _hoshi or ("休" not in _hoshi and "■" not in _hoshi))
                if not _is_cov and not _ongoing_unstarted:
                    _cur_all = _cur_maku = 0
                continue
            _fp = _hoshi.count("■") if _hoshi else 0
            _fought = max(0, _w + _l - _fp)
            _dec_lim = _w + _l + _ab
            if _is_cov or (_ab == 0 and _fp == 0):
                _cur_all += _fought
                if _cur_all > _best_all:
                    _best_all = _cur_all
            elif _hoshi:
                if _div <= 2:
                    _dpos = 0
                    for _ch in _hoshi:
                        if _ch in _fought_chars:
                            _dpos += 1
                            _cur_all += 1
                            if _cur_all > _best_all:
                                _best_all = _cur_all
                        elif _ch in ("■", "休"):
                            _dpos += 1
                            _cur_all = 0
                        elif _ch == "-":
                            if _ab > 0 and _dpos < _dec_lim:
                                _cur_all = 0
                            _dpos += 1
                elif _fp > 0:
                    for _ch in _hoshi.split("■", 1)[0]:
                        if _ch in _fought_chars:
                            _cur_all += 1
                            if _cur_all > _best_all:
                                _best_all = _cur_all
                    _cur_all = 0
                else:
                    _cur_all = 0
            else:
                _cur_all = 0
            if _div == 1:
                if _is_cov or (_ab == 0 and _fp == 0):
                    _cur_maku += _fought
                    if _cur_maku > _best_maku:
                        _best_maku = _cur_maku
                elif _hoshi:
                    _dpos = 0
                    for _ch in _hoshi:
                        if _ch in _fought_chars:
                            _dpos += 1
                            _cur_maku += 1
                            if _cur_maku > _best_maku:
                                _best_maku = _cur_maku
                        elif _ch in ("■", "休"):
                            _dpos += 1
                            _cur_maku = 0
                        elif _ch == "-":
                            if _ab > 0 and _dpos < _dec_lim:
                                _cur_maku = 0
                            _dpos += 1
                else:
                    _cur_maku = 0
            else:
                _cur_maku = 0
        if _cur_rid is not None:
            _upd_streaks.append((_best_all or None, _best_maku or None, _cur_rid))
        if _upd_streaks:
            conn.executemany(
                "UPDATE rikishi SET max_consecutive_bouts = ?, max_makuuchi_consecutive_bouts = ? WHERE id = ?",
                _upd_streaks,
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


def enrich_active_rikishi_from_sumo_api(
    conn: sqlite3.Connection,
    target_basho: str,
) -> Tuple[Set[int], Set[Tuple[int, str]]]:
    """Single-request Sumo-API active master sync: cross-links sumo_api_id/sumodb_id,
    backfills English metadata, full shikonaJp when missing given name, and missing
    historical rikishi_measurements (INSERT OR IGNORE, never clobbering JSA/SumoDB).
    """
    touched: Set[int] = set()
    extra_meas: Set[Tuple[int, str]] = set()
    records: List[Dict[str, Any]] = []
    try:
        skip = 0
        total = None
        for _ in range(15):
            raw = http_get_text(
                f"{SUMO_API_BASE}/rikishis?intai=false&measurements=true&shikonas=true&limit=100&skip={skip}",
                timeout=25,
                retries=2,
            )
            data = json.loads(raw)
            if total is None:
                total = int(data.get("total") or 0)
            batch = data.get("records") or []
            if not batch:
                break
            records.extend(batch)
            skip += len(batch)
            if total and skip >= total:
                break
    except Exception as e:
        print(f"[CloudUpdate] Info: sumo-api active rikishi enrichment skipped ({e})", flush=True)
        if not records:
            return touched, extra_meas

    if not records:
        return touched, extra_meas

    by_nsk: Dict[int, sqlite3.Row] = {}
    by_sdb: Dict[int, sqlite3.Row] = {}
    by_api: Dict[int, sqlite3.Row] = {}
    for r in conn.execute(
        """
        SELECT id, nsk_id, sumodb_id, sumo_api_id, shikona, shikona_en, current_rank_en,
               heya_en, shusshin_en, birth_date, debut_basho, height_cm, weight_kg
        FROM rikishi
        """
    ).fetchall():
        if r["nsk_id"] is not None:
            by_nsk[int(r["nsk_id"])] = r
        if r["sumodb_id"] is not None:
            by_sdb[int(r["sumodb_id"])] = r
        if r["sumo_api_id"] is not None:
            by_api[int(r["sumo_api_id"])] = r

    linked = 0
    meas_added = 0
    for rec in records:
        api_id = int(rec.get("id") or 0)
        if api_id <= 0:
            continue
        nsk_raw = rec.get("nskId")
        nsk_id = int(nsk_raw) if (nsk_raw and int(nsk_raw) > 0) else None
        sdb_raw = rec.get("sumodbId")
        sdb_id = int(sdb_raw) if (sdb_raw and int(sdb_raw) > 0) else None

        ex = (
            by_nsk.get(nsk_id) if nsk_id else None
        ) or (
            by_sdb.get(sdb_id) if sdb_id else None
        ) or by_api.get(api_id)
        if ex is None:
            continue
        rid = int(ex["id"])

        updates: Dict[str, Any] = {}
        if ex["sumo_api_id"] is None and api_id not in by_api:
            updates["sumo_api_id"] = api_id
            by_api[api_id] = ex
            linked += 1
        if sdb_id is not None and ex["sumodb_id"] is None and sdb_id not in by_sdb:
            updates["sumodb_id"] = sdb_id
            by_sdb[sdb_id] = ex
            linked += 1
        if nsk_id is not None and ex["nsk_id"] is None and nsk_id not in by_nsk:
            updates["nsk_id"] = nsk_id
            by_nsk[nsk_id] = ex

        sh_en = clean_text(rec.get("shikonaEn") or "") or None
        rk_en = clean_text(rec.get("currentRank") or "") or None
        hy_en = clean_text(rec.get("heya") or "") or None
        ss_en = clean_text(rec.get("shusshin") or "") or None
        if sh_en and not ex["shikona_en"]:
            updates["shikona_en"] = sh_en
        if rk_en and rk_en != ex["current_rank_en"]:
            updates["current_rank_en"] = rk_en
        if hy_en and not ex["heya_en"]:
            updates["heya_en"] = hy_en
        if ss_en and not ex["shusshin_en"]:
            updates["shusshin_en"] = ss_en

        sh_jp = clean_text(rec.get("shikonaJp") or "").replace("\u3000", " ")
        cur_sh = str(ex["shikona"] or "").strip()
        if (
            sh_jp
            and " " in sh_jp
            and cur_sh
            and " " not in cur_sh
            and "\u3000" not in cur_sh
            and _norm_shikona_glyphs(_base_shikona(sh_jp)) == _norm_shikona_glyphs(_base_shikona(cur_sh))
        ):
            given = sh_jp.split(" ", 1)[1].strip()
            if given:
                full_sh = f"{cur_sh} {given}"
                updates["shikona"] = full_sh
                updates["shikona_search"] = normalize_search_text(full_sh)

        h_val = rec.get("height")
        w_val = rec.get("weight")
        if h_val and float(h_val) > 0 and ex["height_cm"] is None:
            updates["height_cm"] = float(h_val)
        if w_val and float(w_val) > 0 and ex["weight_kg"] is None:
            updates["weight_kg"] = float(w_val)

        if updates:
            set_sql = ", ".join(f"{k} = ?" for k in updates)
            conn.execute(f"UPDATE rikishi SET {set_sql} WHERE id = ?", (*updates.values(), rid))
            touched.add(rid)

        for mh in (rec.get("measurementHistory") or []):
            mbid = str(mh.get("bashoId") or "").strip()
            if len(mbid) != 6 or not mbid.isdigit():
                continue
            mh_h = float(mh["height"]) if mh.get("height") and float(mh["height"]) > 0 else None
            mh_w = float(mh["weight"]) if mh.get("weight") and float(mh["weight"]) > 0 else None
            if mh_h is None and mh_w is None:
                continue
            cur_m = conn.execute(
                "SELECT 1 FROM rikishi_measurements WHERE rikishi_id = ? AND basho_id = ?",
                (rid, mbid),
            ).fetchone()
            if cur_m is None:
                conn.execute(
                    "INSERT OR IGNORE INTO rikishi_measurements (rikishi_id, basho_id, height_cm, weight_kg) VALUES (?, ?, ?, ?)",
                    (rid, mbid, mh_h, mh_w),
                )
                extra_meas.add((rid, mbid))
                meas_added += 1

    print(
        f"[CloudUpdate] Sumo-API active master: records={len(records)}, linked_ids={linked}, "
        f"updated_rikishi={len(touched)}, new_measurements={meas_added}",
        flush=True,
    )
    return touched, extra_meas


def update_intai_and_shindeshi_from_jsa(
    conn: sqlite3.Connection,
    target_basho: str,
) -> Tuple[Set[int], Set[str]]:
    """Fetch official JSA Intai (引退力士情報) & Shindeshi (新弟子検査合格者一覧) pages so
    newly retired wrestlers are immediately marked is_retired=1 before SumoDB publishes.
    """
    touched: Set[int] = set()
    intai_bashos: Set[str] = set()

    # 1. Official Intai page (/ResultRikishiData/intai_rikishi/)
    try:
        html = http_get_text(f"{JSA_BASE}/ResultRikishiData/intai_rikishi/", timeout=15, retries=2)
        main_html = extract_main_content(html)
        dt_matches = list(
            re.finditer(
                r"<(?:span|p)[^>]*class=['\"][^'\"]*mdDate[^'\"]*['\"][^>]*>(.*?)</(?:span|p)>",
                main_html,
                re.S | re.I,
            )
        )
        for m_idx, m_dt in enumerate(dt_matches):
            intai_bid = parse_jp_basho(strip_tags(m_dt.group(1)))
            if not intai_bid:
                continue
            sec_end = dt_matches[m_idx + 1].start() if m_idx + 1 < len(dt_matches) else len(main_html)
            sec_html = main_html[m_dt.end():sec_end]
            parsed_retirees: List[Dict[str, Any]] = []
            for tr_m in re.finditer(r"<tr[^>]*>(.*?)</tr>", sec_html, re.S | re.I):
                tds = re.findall(r"<td[^>]*>(.*?)</td>", tr_m.group(1), re.S | re.I)
                if len(tds) < 3:
                    continue
                rk_raw = strip_tags(tds[0])
                name_td = tds[1]
                heya_raw = strip_tags(tds[2])
                code_m = re.search(r"/banzuke_small/(\d+)_", name_td)
                photo_code = code_m.group(1) if code_m else None
                kana_m = re.search(r"[（(]([^）)]+)[）)]", strip_tags(name_td))
                kana = clean_text(kana_m.group(1)) if kana_m else None
                if not kana:
                    alt_m = re.search(r'alt=["\']([^"\']+)["\']', name_td)
                    kana = clean_text(alt_m.group(1)) if alt_m else None
                if not photo_code and not kana:
                    continue
                parsed_retirees.append({
                    "rank_raw": rk_raw,
                    "photo_code": photo_code,
                    "kana": kana,
                    "heya": heya_raw,
                })

            if parsed_retirees:
                matched_rows: List[Tuple[Dict[str, Any], Optional[sqlite3.Row]]] = []
                for item in parsed_retirees:
                    found = None
                    if item["photo_code"]:
                        found = conn.execute(
                            """
                            SELECT id, nsk_id, sumodb_id, shikona, shikona_kana, heya_name,
                                   shusshin, birth_date_raw, birth_date, highest_rank, is_retired, intai_basho
                            FROM rikishi
                            WHERE photo_url LIKE ? OR thumb_url LIKE ?
                            LIMIT 1
                            """,
                            (f"%/{item['photo_code']}.%", f"%/{item['photo_code']}.%"),
                        ).fetchone()
                    if found is None and item["kana"]:
                        clean_h = clean_text(item["heya"]).removesuffix("部屋")
                        cands = conn.execute(
                            """
                            SELECT id, nsk_id, sumodb_id, shikona, shikona_kana, heya_name,
                                   shusshin, birth_date_raw, birth_date, highest_rank, is_retired, intai_basho
                            FROM rikishi
                            WHERE (shikona_kana = ? OR shikona_kana LIKE ?)
                              AND (is_retired = 0 OR intai_basho = ?)
                            """,
                            (item["kana"], f"{item['kana']} %", intai_bid),
                        ).fetchall()
                        compat = [
                            c for c in cands
                            if not clean_h or clean_text(c["heya_name"] or "").removesuffix("部屋") == clean_h
                        ]
                        if len(compat) == 1:
                            found = compat[0]
                    matched_rows.append((item, found))

                retired_marked = 0
                for item, found in matched_rows:
                    if found is None:
                        continue
                    rid = int(found["id"])
                    if int(found["is_retired"] or 0) != 1 or not found["intai_basho"]:
                        conn.execute(
                            "UPDATE rikishi SET is_retired = 1, current_rank = NULL, intai_basho = COALESCE(intai_basho, ?) WHERE id = ?",
                            (intai_bid, rid),
                        )
                        touched.add(rid)
                        retired_marked += 1
                    if found["nsk_id"] is not None:
                        conn.execute("DELETE FROM heya_rikishi_roster WHERE nsk_id = ?", (int(found["nsk_id"]),))

                # Populate basho_intai when SumoDB has fewer insertable entries for intai_bid
                insertable_rows = [
                    (item, found, (_base_shikona(found["shikona"]) if (found and found["shikona"]) else (item["kana"] or "")))
                    for item, found in matched_rows
                ]
                insertable_rows = [(item, found, sh_name) for item, found, sh_name in insertable_rows if sh_name]
                ex_cnt = conn.execute("SELECT COUNT(*) FROM basho_intai WHERE basho_id = ?", (intai_bid,)).fetchone()[0]
                if len(insertable_rows) > int(ex_cnt or 0):
                    conn.execute("DELETE FROM basho_intai WHERE basho_id = ?", (intai_bid,))
                    for idx, (item, found, sh_name) in enumerate(insertable_rows, 1):
                        rk_clean = clean_text(item["rank_raw"])
                        if any(tok in rk_clean for tok in ("番付外", "前相", "新弟子")):
                            rk_disp = rk_clean
                        else:
                            inferred_div = (
                                6 if ("序ノ口" in rk_clean or "序の口" in rk_clean)
                                else 5 if "序二段" in rk_clean
                                else 4 if "三段目" in rk_clean
                                else 3 if "幕下" in rk_clean
                                else 2 if "十両" in rk_clean
                                else 1
                            )
                            side, _, rs, _ = _parse_jsa_rank(rk_clean, inferred_div)
                            rk_disp = f"{'東' if side == 'east' else '西'}{rs}"
                        conn.execute(
                            """
                            INSERT INTO basho_intai (
                                basho_id, sort_order, rank_jp, sumodb_id, rikishi_id,
                                shikona, kana, heya_name, shusshin, birth_date_raw, birth_date, highest_rank
                            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """,
                            (
                                intai_bid, idx, rk_disp,
                                (int(found["sumodb_id"]) if found and found["sumodb_id"] is not None else None),
                                (int(found["id"]) if found else None),
                                sh_name,
                                item["kana"] or (found["shikona_kana"] if found else None),
                                item["heya"] or (found["heya_name"] if found else None),
                                (found["shusshin"] if found else None),
                                (found["birth_date_raw"] if found else None),
                                (found["birth_date"] if found else None),
                                (found["highest_rank"] if found else None),
                            ),
                        )
                    intai_bashos.add(intai_bid)
                print(
                    f"[CloudUpdate] JSA Intai {intai_bid}: parsed={len(parsed_retirees)}, newly_marked={retired_marked}",
                    flush=True,
                )
    except Exception as e:
        print(f"[CloudUpdate] Info: JSA intai fetch skipped ({e})", flush=True)

    # 2. Official Shindeshi page (/ResultRikishiData/shin_deshi/)
    try:
        sd_html = http_get_text(f"{JSA_BASE}/ResultRikishiData/shin_deshi/", timeout=15, retries=2)
        if "決定次第、掲載致します" not in sd_html:
            m_dt = re.search(r"<p[^>]*class=['\"][^'\"]*mdDate[^'\"]*['\"][^>]*>(.*?)</p>", sd_html, re.S | re.I)
            sd_bid = parse_jp_basho(strip_tags(m_dt.group(1))) if m_dt else None
            if sd_bid == target_basho:
                ex_sd = conn.execute("SELECT COUNT(*) FROM basho_shindeshi WHERE basho_id = ?", (target_basho,)).fetchone()[0]
                if int(ex_sd or 0) == 0:
                    parsed_sd: List[Tuple[str, Optional[str], Optional[str]]] = []
                    for tr_m in re.finditer(r"<tr[^>]*>(.*?)</tr>", sd_html, re.S | re.I):
                        tds = re.findall(r"<td[^>]*>(.*?)</td>", tr_m.group(1), re.S | re.I)
                        if len(tds) >= 2:
                            nm = strip_tags(tds[0])
                            hy = strip_tags(tds[1]) if len(tds) >= 2 else None
                            sh = strip_tags(tds[2]) if len(tds) >= 3 else None
                            if nm:
                                parsed_sd.append((nm, hy or None, sh or None))
                    if parsed_sd:
                        for idx, (nm, hy, sh) in enumerate(parsed_sd, 1):
                            conn.execute(
                                """
                                INSERT OR IGNORE INTO basho_shindeshi (
                                    basho_id, sort_order, shikona, heya_name, shusshin
                                ) VALUES (?, ?, ?, ?, ?)
                                """,
                                (target_basho, idx, nm, hy, sh),
                            )
                        print(f"[CloudUpdate] JSA Shindeshi {target_basho}: {len(parsed_sd)} rows", flush=True)
    except Exception as e:
        print(f"[CloudUpdate] Info: JSA shindeshi fetch skipped ({e})", flush=True)

    return touched, intai_bashos


def update_active_profiles_from_jsa(
    conn: sqlite3.Connection,
    target_basho: str,
    image_etags: Dict[str, str],
    check_all_etags: bool = False,
) -> Tuple[Set[int], Set[int], Set[int], List[Dict[str, Any]]]:
    """Concurrently fetch JSA official profile pages (/ResultRikishiData/profile/{nsk_id}/) for
    all active wrestlers (plus recently departed wrestlers to catch silent retirements).
    Updates height/weight (also synced to rikishi_measurements & banzuke), tokuiwaza, full
    shikona/kana, real_name, birth_date, shusshin, promo milestones, retirement status,
    questionnaire, related rikishi, and portrait ETag change detection.
    """
    valid_heya_ids = {int(r[0]) for r in conn.execute("SELECT heya_id FROM heya").fetchall()}
    prev_row = conn.execute("SELECT MAX(basho_id) FROM banzuke WHERE basho_id < ?", (target_basho,)).fetchone()
    prev_bid = prev_row[0] if prev_row else None

    target_rids: Set[int] = set()
    for sql, params in [
        ("SELECT id FROM rikishi WHERE is_retired = 0 AND nsk_id IS NOT NULL", ()),
        ("SELECT DISTINCT b.rikishi_id FROM banzuke b JOIN rikishi r ON r.id = b.rikishi_id WHERE b.basho_id = ? AND r.nsk_id IS NOT NULL", (target_basho,)),
        ("SELECT DISTINCT r.id FROM heya_rikishi_roster hr JOIN rikishi r ON r.nsk_id = hr.nsk_id", ()),
    ]:
        for r in conn.execute(sql, params).fetchall():
            target_rids.add(int(r[0]))
    if prev_bid:
        for r in conn.execute(
            """
            SELECT DISTINCT b.rikishi_id FROM banzuke b
            JOIN rikishi r ON r.id = b.rikishi_id
            WHERE b.basho_id = ? AND r.nsk_id IS NOT NULL AND r.is_retired = 0
              AND b.rikishi_id NOT IN (SELECT rikishi_id FROM banzuke WHERE basho_id = ?)
            """,
            (prev_bid, target_basho),
        ).fetchall():
            target_rids.add(int(r[0]))

    if not target_rids:
        return set(), set(), set(), []

    target_bz_rids = {
        int(r[0])
        for r in conn.execute(
            "SELECT DISTINCT rikishi_id FROM banzuke WHERE basho_id = ?",
            (target_basho,),
        ).fetchall()
    }
    sekitori_rids = {
        int(r[0])
        for r in conn.execute(
            "SELECT DISTINCT rikishi_id FROM banzuke WHERE basho_id = ? AND division_code IN (1, 2)",
            (target_basho,),
        ).fetchall()
    }

    r_ph = ",".join("?" for _ in target_rids)
    cur_rows: Dict[int, Dict[str, Any]] = {}
    for r in conn.execute(
        f"""
        SELECT id, nsk_id, is_retired, shikona, shikona_kana, current_rank,
               real_name, shikona_history, heya_id, heya_name, heya_url,
               birth_date_raw, birth_date, shusshin, height_cm, weight_kg, tokuiwaza,
               debut_raw, debut_basho, shin_juryo_raw, shin_juryo_basho,
               shin_nyumaku_raw, shin_nyumaku_basho, shin_sanyaku_raw, shin_sanyaku_basho,
               ozeki_promo_raw, ozeki_promo_basho, yokozuna_promo_raw, yokozuna_promo_basho,
               highest_rank, intai_raw, intai_basho,
               photo_url, photo_local_path, thumb_url, thumb_local_path
        FROM rikishi WHERE id IN ({r_ph}) AND nsk_id IS NOT NULL
        """,
        tuple(target_rids),
    ).fetchall():
        cur_rows[int(r["id"])] = dict(r)

    def _fetch_one(item: Tuple[int, int]) -> Tuple[int, int, Optional[str]]:
        rid, nsk_id = item
        try:
            html = http_get_text(f"{JSA_BASE}/ResultRikishiData/profile/{nsk_id}/", timeout=15, retries=2)
            return rid, nsk_id, html
        except Exception:
            return rid, nsk_id, None

    fetch_items = [(rid, int(row["nsk_id"])) for rid, row in cur_rows.items()]
    fetched_html: Dict[int, str] = {}
    failed_items: List[Tuple[int, int]] = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
        for rid, nsk_id, html in pool.map(_fetch_one, fetch_items):
            if html and is_valid_rikishi_profile(html):
                fetched_html[rid] = html
            else:
                failed_items.append((rid, nsk_id))
    # Retry transient failures sequentially (capped so an outage never stalls CI)
    for rid, nsk_id in failed_items[:30]:
        time.sleep(0.6)
        _, _, html = _fetch_one((rid, nsk_id))
        if html and is_valid_rikishi_profile(html):
            fetched_html[rid] = html

    touched_rids: Set[int] = set()
    qa_changed_nsks: Set[int] = set()
    rel_changed_nsks: Set[int] = set()
    photo_check_candidates: List[Tuple[int, str, str, Optional[str], Optional[str], bool]] = []
    # (rid, photo_lp, photo_full_url, thumb_lp, thumb_full_url, must_force)

    hw_updated = 0
    retired_detected = 0

    for rid, html in fetched_html.items():
        ex = cur_rows[rid]
        nsk_id = int(ex["nsk_id"])
        prof, qa_rows, _, rel_rows = parse_rikishi_profile(nsk_id, html, valid_heya_ids)
        if not prof.get("shikona"):
            continue

        updates: Dict[str, Any] = {}

        # Full shikona: update when JSA has a fuller name (with given name) or base matches/changed
        p_sh = clean_text(prof["shikona"]).replace("\u3000", " ")
        ex_sh = clean_text(ex["shikona"] or "").replace("\u3000", " ")
        base_changed = bool(p_sh and ex_sh and _norm_shikona_glyphs(_base_shikona(p_sh)) != _norm_shikona_glyphs(_base_shikona(ex_sh)))
        if p_sh and p_sh != ex_sh:
            # Prefer full name with space; never strip an existing given name if JSA lacks one for same base
            if (" " in p_sh) or (" " not in ex_sh) or base_changed:
                updates["shikona"] = p_sh
                updates["shikona_search"] = normalize_search_text(p_sh)

        if prof.get("shikona_kana") and prof["shikona_kana"] != ex["shikona_kana"]:
            if base_changed or not ex["shikona_kana"] or len(prof["shikona_kana"]) >= len(ex["shikona_kana"]):
                updates["shikona_kana"] = prof["shikona_kana"]

        # Authoritative JSA profile fields (always keep freshest official value!)
        for col in (
            "real_name", "birth_date_raw", "birth_date", "shusshin",
            "tokuiwaza", "heya_id", "heya_name", "heya_url",
            "debut_raw", "debut_basho",
            "shin_juryo_raw", "shin_juryo_basho",
            "shin_nyumaku_raw", "shin_nyumaku_basho",
            "shin_sanyaku_raw", "shin_sanyaku_basho",
            "ozeki_promo_raw", "ozeki_promo_basho",
            "yokozuna_promo_raw", "yokozuna_promo_basho",
        ):
            val = prof.get(col)
            if val is not None and val != "" and val != ex.get(col):
                updates[col] = val

        # Highest rank: only upgrade (never downgrade) or fill if blank
        if prof.get("highest_rank"):
            p_t, p_n = _parse_rank_str_tier_norm(prof["highest_rank"])
            e_t, e_n = _parse_rank_str_tier_norm(ex.get("highest_rank"))
            if (p_t, p_n) < (e_t, e_n):
                updates["highest_rank"] = prof["highest_rank"]

        # Shikona history: adopt official if longer or previously blank
        if prof.get("shikona_history"):
            ex_h = (ex.get("shikona_history") or "").strip()
            p_h = prof["shikona_history"].strip()
            if not ex_h or (len(p_h.split("→")) >= len(ex_h.split("→")) and p_h != ex_h):
                updates["shikona_history"] = p_h

        # Retirement detection from JSA profile
        if int(prof.get("is_retired") or 0) == 1 or prof.get("intai_basho"):
            if int(ex.get("is_retired") or 0) != 1:
                updates["is_retired"] = 1
                updates["current_rank"] = None
                retired_detected += 1
            if prof.get("intai_raw") and prof["intai_raw"] != ex.get("intai_raw"):
                updates["intai_raw"] = prof["intai_raw"]
            if prof.get("intai_basho") and prof["intai_basho"] != ex.get("intai_basho"):
                updates["intai_basho"] = prof["intai_basho"]
            conn.execute("DELETE FROM heya_rikishi_roster WHERE nsk_id = ?", (nsk_id,))

        # Height & Weight: JSA Official Profile is authoritative for active wrestlers!
        p_h = prof.get("height_cm")
        p_w = prof.get("weight_kg")
        if p_h is not None and p_h > 0 and p_h != ex.get("height_cm"):
            updates["height_cm"] = p_h
        if p_w is not None and p_w > 0 and p_w != ex.get("weight_kg"):
            updates["weight_kg"] = p_w
        is_ret_now = (int(prof.get("is_retired") or 0) == 1) or bool(prof.get("intai_basho")) or (int(ex.get("is_retired") or 0) == 1)
        retired_before_target = (
            is_ret_now
            and (rid not in target_bz_rids)
            and (not prof.get("intai_basho") or str(prof["intai_basho"]) < target_basho)
        )
        if (p_h is not None or p_w is not None) and not retired_before_target:
            ex_m = conn.execute(
                "SELECT height_cm, weight_kg FROM rikishi_measurements WHERE rikishi_id = ? AND basho_id = ?",
                (rid, target_basho),
            ).fetchone()
            new_m_h = p_h if (p_h is not None and p_h > 0) else (ex_m[0] if ex_m else None)
            new_m_w = p_w if (p_w is not None and p_w > 0) else (ex_m[1] if ex_m else None)
            if ex_m is None or ex_m[0] != new_m_h or ex_m[1] != new_m_w:
                conn.execute(
                    """
                    INSERT INTO rikishi_measurements (rikishi_id, basho_id, height_cm, weight_kg)
                    VALUES (?, ?, ?, ?)
                    ON CONFLICT(rikishi_id, basho_id) DO UPDATE SET
                        height_cm=excluded.height_cm,
                        weight_kg=excluded.weight_kg
                    """,
                    (rid, target_basho, new_m_h, new_m_w),
                )
                hw_updated += 1
                touched_rids.add(rid)
            # Keep target_basho banzuke row in sync too
            conn.execute(
                """
                UPDATE banzuke SET
                    height_cm = COALESCE(?, height_cm),
                    weight_kg = COALESCE(?, weight_kg)
                WHERE basho_id = ? AND rikishi_id = ?
                """,
                (new_m_h, new_m_w, target_basho, rid),
            )

        # Portraits: derive canonical local path from current JSA photo URL; never overwrite real portrait with placeholder
        p_photo = prof.get("photo_url")
        p_thumb = prof.get("thumb_url")
        _is_placeholder_photo = bool(p_photo) and ("no_photo" in p_photo.lower() or "no_image" in p_photo.lower())
        _ex_photo_lp = str(ex.get("photo_local_path") or "")
        _has_real_existing = bool(_ex_photo_lp) and ("no_photo" not in _ex_photo_lp.lower() and "no_image" not in _ex_photo_lp.lower())
        if p_photo and not (_is_placeholder_photo and _has_real_existing):
            def _jsa_img_lp(u: str, fallback_dir: str) -> str:
                if "/img/sumo_data/" in u:
                    return "images/" + u.split("/img/sumo_data/", 1)[1].lstrip("/")
                fn = Path(urllib.parse.urlparse(u).path).name or f"{nsk_id}.jpg"
                return f"images/{fallback_dir}/{fn}"
            photo_lp = _jsa_img_lp(p_photo, "rikishi/270x474")
            thumb_lp = _jsa_img_lp(p_thumb, "rikishi/60x60") if p_thumb else None
            url_changed = (p_photo != ex.get("photo_url")) or (photo_lp != ex.get("photo_local_path"))
            if p_photo != ex.get("photo_url"):
                updates["photo_url"] = p_photo
            if photo_lp != ex.get("photo_local_path"):
                updates["photo_local_path"] = photo_lp
            if p_thumb and p_thumb != ex.get("thumb_url"):
                updates["thumb_url"] = p_thumb
            if thumb_lp and thumb_lp != ex.get("thumb_local_path"):
                updates["thumb_local_path"] = thumb_lp
            full_photo_u = p_photo if p_photo.startswith("http") else f"{JSA_BASE}{p_photo}"
            full_thumb_u = (p_thumb if p_thumb.startswith("http") else f"{JSA_BASE}{p_thumb}") if p_thumb else None
            if url_changed or check_all_etags or rid in sekitori_rids:
                photo_check_candidates.append((rid, photo_lp, full_photo_u, thumb_lp, full_thumb_u, url_changed))

        if updates:
            set_sql = ", ".join(f"{k} = ?" for k in updates)
            conn.execute(f"UPDATE rikishi SET {set_sql} WHERE id = ?", (*updates.values(), rid))
            touched_rids.add(rid)

        # Questionnaire diff & replace
        if qa_rows:
            ex_qa = [
                (int(r[0]), str(r[1]), str(r[2]))
                for r in conn.execute(
                    "SELECT sort_order, question, answer FROM rikishi_questionnaire WHERE nsk_id = ? ORDER BY sort_order ASC",
                    (nsk_id,),
                ).fetchall()
            ]
            new_qa = [(int(q["sort_order"]), str(q["question"]), str(q["answer"])) for q in qa_rows]
            if new_qa != ex_qa:
                conn.execute("DELETE FROM rikishi_questionnaire WHERE nsk_id = ?", (nsk_id,))
                conn.executemany(
                    "INSERT INTO rikishi_questionnaire (nsk_id, sort_order, question, answer) VALUES (?, ?, ?, ?)",
                    [(nsk_id, s, q, a) for s, q, a in new_qa],
                )
                qa_changed_nsks.add(nsk_id)

        # Related rikishi diff & replace
        if rel_rows:
            ex_rel = [
                (str(r[0]), str(r[1]), int(r[2]), int(r[3]), r[4], str(r[5]), r[6])
                for r in conn.execute(
                    """
                    SELECT relation_type, section_title, sort_order, target_nsk_id,
                           target_rank, target_shikona, target_info
                    FROM rikishi_related WHERE source_nsk_id = ?
                    ORDER BY relation_type, sort_order, target_nsk_id
                    """,
                    (nsk_id,),
                ).fetchall()
            ]
            new_rel_cmp = sorted(
                [
                    (
                        str(rr["relation_type"]), str(rr["section_title"]), int(rr["sort_order"]),
                        int(rr["target_nsk_id"]), rr["target_rank"], str(rr["target_shikona"]), rr["target_info"],
                    )
                    for rr in rel_rows
                ],
                key=lambda x: (x[0], x[2], x[3]),
            )
            if new_rel_cmp != ex_rel:
                conn.execute("DELETE FROM rikishi_related WHERE source_nsk_id = ?", (nsk_id,))
                conn.executemany(
                    """
                    INSERT OR REPLACE INTO rikishi_related (
                        source_nsk_id, relation_type, section_title, sort_order,
                        target_nsk_id, target_profile_url, target_rank, target_shikona,
                        target_info, target_heya_id, target_heya_url, target_thumb_url
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    [
                        (
                            nsk_id, rr["relation_type"], rr["section_title"], rr["sort_order"],
                            rr["target_nsk_id"], rr["target_profile_url"], rr["target_rank"], rr["target_shikona"],
                            rr["target_info"], rr["target_heya_id"], rr["target_heya_url"], rr["target_thumb_url"],
                        )
                        for rr in rel_rows
                    ],
                )
                rel_changed_nsks.add(nsk_id)

    # Lightweight concurrent HEAD checks for portrait replacement detection (ETag / Last-Modified)
    changed_images: List[Dict[str, Any]] = []
    if photo_check_candidates:
        def _head_one(cand: Tuple[int, str, str, Optional[str], Optional[str], bool]) -> Tuple[Tuple[int, str, str, Optional[str], Optional[str], bool], Optional[str]]:
            return cand, http_head_signature(cand[2], timeout=10)

        with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
            for cand, sig in pool.map(_head_one, photo_check_candidates):
                rid, photo_lp, photo_u, thumb_lp, thumb_u, must_force = cand
                prev_sig = image_etags.get(photo_lp)
                # First-time ETag seed records the baseline without triggering 70+ unnecessary re-downloads
                # unless the URL/path itself is brand new (must_force=True) or ETag changed from a known baseline!
                sig_changed = bool(sig and prev_sig and sig != prev_sig)
                if sig:
                    image_etags[photo_lp] = sig
                if must_force or sig_changed:
                    changed_images.append({"local_path": photo_lp, "url": photo_u, "force": True})
                    if thumb_lp and thumb_u:
                        changed_images.append({"local_path": thumb_lp, "url": thumb_u, "force": True})
                    touched_rids.add(rid)

    print(
        f"[CloudUpdate] JSA Profiles: fetched={len(fetched_html)}/{len(fetch_items)}, "
        f"updated_rikishi={len(touched_rids)}, meas_synced={hw_updated}, "
        f"retired={retired_detected}, qa_changed={len(qa_changed_nsks)}, "
        f"rel_changed={len(rel_changed_nsks)}, changed_imgs={len(changed_images)}",
        flush=True,
    )
    return touched_rids, qa_changed_nsks, rel_changed_nsks, changed_images


def update_heya_and_staff_from_jsa(
    conn: sqlite3.Connection,
    image_etags: Dict[str, str],
    check_all_etags: bool = False,
) -> Tuple[bool, List[Dict[str, Any]]]:
    """Fetch official JSA Heya index + all ~45 detail pages to refresh heya, heya_rikishi_roster,
    and heya_staff (preserving existing staff detail/photo columns and fetching profile pages for
    any newly appointed oyakata/gyoji/yobidashi/tokoyama).
    """
    changed_images: List[Dict[str, Any]] = []
    try:
        idx_html = http_get_text(f"{JSA_BASE}/ResultRikishiData/sumo_beya/", timeout=20, retries=2)
        heya_list = parse_heya_index(idx_html)
    except Exception as e:
        print(f"[CloudUpdate] Warning: JSA heya index fetch skipped ({e})", flush=True)
        return False, changed_images

    if len(heya_list) < 35:
        print(f"[CloudUpdate] Warning: JSA heya index incomplete ({len(heya_list)}); skipping.", flush=True)
        return False, changed_images

    def _fetch_heya(hm: Dict[str, Any]) -> Tuple[Dict[str, Any], Optional[str]]:
        try:
            return hm, http_get_text(f"{JSA_BASE}{hm['official_url']}", timeout=20, retries=2)
        except Exception:
            return hm, None

    fetched_heyas: List[Tuple[Dict[str, Any], str]] = []
    failed_heyas: List[Dict[str, Any]] = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
        for hm, html in pool.map(_fetch_heya, heya_list):
            if html:
                fetched_heyas.append((hm, html))
            else:
                failed_heyas.append(hm)
    # Sequential retry pass for transient failures (a dropped page must never wipe that stable's staff)
    for hm in failed_heyas:
        time.sleep(2.0)
        _, html = _fetch_heya(hm)
        if html:
            fetched_heyas.append((hm, html))
        else:
            print(f"[CloudUpdate] Warning: JSA heya page failed twice, keeping previous data: {hm.get('official_url')}", flush=True)

    if len(fetched_heyas) < 35:
        print(f"[CloudUpdate] Warning: JSA heya details incomplete ({len(fetched_heyas)}/{len(heya_list)}); skipping.", flush=True)
        return False, changed_images

    # Snapshot existing heya_staff to preserve rich profile-page columns & IDs
    ex_staff_by_prof: Dict[Tuple[str, int], Dict[str, Any]] = {}
    ex_staff_by_key: Dict[Tuple[int, str, str], Dict[str, Any]] = {}
    max_staff_id = 0
    ex_staff_by_id: Dict[int, Dict[str, Any]] = {}
    for r in conn.execute("SELECT * FROM heya_staff").fetchall():
        d = dict(r)
        ex_staff_by_id[int(d["id"])] = d
        max_staff_id = max(max_staff_id, int(d["id"]))
        if d.get("official_profile_type") and d.get("official_profile_id") is not None:
            ex_staff_by_prof[(str(d["official_profile_type"]), int(d["official_profile_id"]))] = d
        ex_staff_by_key[(int(d["heya_id"]), str(d["role"]), str(d["name"]))] = d

    # Snapshot shikona -> nsk_id for auto-linking new staff to former rikishi
    rik_by_real_bd: Dict[Tuple[str, str], int] = {}
    rik_by_photo_code: Dict[str, int] = {}
    for r in conn.execute("SELECT nsk_id, real_name, birth_date, photo_url FROM rikishi WHERE nsk_id IS NOT NULL").fetchall():
        nid = int(r["nsk_id"])
        if r["real_name"] and r["birth_date"]:
            rik_by_real_bd[(normalize_search_text(r["real_name"]), str(r["birth_date"]))] = nid
        if r["photo_url"]:
            m_pc = re.search(r"/(\d+)\.[A-Za-z]+$", str(r["photo_url"]))
            if m_pc:
                rik_by_photo_code[m_pc.group(1)] = nid

    ts = now_iso()
    new_staff_rows: List[Dict[str, Any]] = []
    new_staff_to_fetch: List[Dict[str, Any]] = []
    used_staff_ids: Set[int] = set()
    active_heya_ids: Set[int] = set()

    for hm, html in fetched_heyas:
        h_row, staff_rows, roster_rows = parse_heya_detail(hm, html)
        # Every stable has at least a 師匠; an empty parse means a broken/maintenance page -> keep old data
        if not any(sr.get("role") == "shisho" for sr in staff_rows):
            print(f"[CloudUpdate] Warning: JSA heya page parsed without 師匠, keeping previous data: {hm.get('official_url')}", flush=True)
            continue
        active_heya_ids.add(int(h_row["heya_id"]))
        conn.execute(
            """
            INSERT INTO heya (
                heya_id, name, short_name, postal_code, address, area_group,
                display_order, official_url, extra_fields_json, updated_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(heya_id) DO UPDATE SET
                name=excluded.name, short_name=excluded.short_name,
                postal_code=excluded.postal_code, address=excluded.address,
                area_group=excluded.area_group, display_order=excluded.display_order,
                official_url=excluded.official_url, extra_fields_json=excluded.extra_fields_json,
                updated_at=excluded.updated_at
            """,
            (
                h_row["heya_id"], h_row["name"], h_row["short_name"], h_row["postal_code"],
                h_row["address"], h_row["area_group"], h_row["display_order"],
                h_row["official_url"], h_row["extra_fields_json"], ts,
            ),
        )

        # Full official roster for this heya (includes Maezumo & Banzukegai; prune stale stable on transfer)
        prev_roster_cnt = int(
            conn.execute("SELECT COUNT(*) FROM heya_rikishi_roster WHERE heya_id = ?", (h_row["heya_id"],)).fetchone()[0] or 0
        )
        if not roster_rows and prev_roster_cnt >= 2:
            print(
                f"[CloudUpdate] Warning: JSA heya {h_row['short_name']} parsed 0 roster (had {prev_roster_cnt}); keeping previous roster.",
                flush=True,
            )
        else:
            conn.execute("DELETE FROM heya_rikishi_roster WHERE heya_id = ?", (h_row["heya_id"],))
            for rr in roster_rows:
                conn.execute(
                    "DELETE FROM heya_rikishi_roster WHERE nsk_id = ? AND heya_id != ?",
                    (rr["nsk_id"], rr["heya_id"]),
                )
                conn.execute(
                    """
                    INSERT OR REPLACE INTO heya_rikishi_roster (
                        heya_id, nsk_id, division, division_code, side_code,
                        rank_name, shikona, shikona_kana, profile_url, hoshitori_url, sort_order, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        rr["heya_id"], rr["nsk_id"], rr["division"], rr["division_code"],
                        rr["side_code"], rr["rank_name"], rr["shikona"], rr["shikona_kana"],
                        rr["profile_url"], rr["hoshitori_url"], rr["sort_order"], ts,
                    ),
                )

        for sr in staff_rows:
            ex = None
            if sr.get("official_profile_type") and sr.get("official_profile_id") is not None:
                ex = ex_staff_by_prof.get((str(sr["official_profile_type"]), int(sr["official_profile_id"])))
            if ex is None:
                ex = ex_staff_by_key.get((int(sr["heya_id"]), str(sr["role"]), str(sr["name"])))

            if ex is not None:
                merged = dict(ex)
                if int(merged["id"]) in used_staff_ids:
                    max_staff_id += 1
                    merged["id"] = max_staff_id
                used_staff_ids.add(int(merged["id"]))
                merged["heya_id"] = sr["heya_id"]
                merged["role"] = sr["role"]
                merged["role_jp"] = sr["role_jp"]
                merged["sort_order"] = sr["sort_order"]
                merged["name"] = sr["name"]
                if sr.get("name_kana"):
                    merged["name_kana"] = sr["name_kana"]
                if sr.get("title_grade"):
                    merged["title_grade"] = sr["title_grade"]
                if sr.get("official_profile_type"):
                    merged["official_profile_type"] = sr["official_profile_type"]
                if sr.get("official_profile_id") is not None:
                    merged["official_profile_id"] = sr["official_profile_id"]
                if sr.get("official_profile_url"):
                    merged["official_profile_url"] = sr["official_profile_url"]
                for k in ("real_name", "birth_date_raw", "birth_date", "shusshin", "shusshin_heya_page", "debut_raw", "debut_basho", "former_highest_rank", "former_shikona", "former_shikona_kana"):
                    if sr.get(k):
                        merged[k] = sr[k]
                merged["updated_at"] = ts
                new_staff_rows.append(merged)
                # Backfill profile page if a prior run failed to fetch its photo/details
                if (
                    merged.get("official_profile_url")
                    and merged.get("official_profile_type")
                    and (not merged.get("photo_local_path") or not merged.get("real_name"))
                ):
                    new_staff_to_fetch.append(merged)
            else:
                max_staff_id += 1
                used_staff_ids.add(max_staff_id)
                fresh = {col: None for col in (
                    "id", "heya_id", "role", "role_jp", "sort_order",
                    "official_profile_type", "official_profile_id", "official_profile_url",
                    "name", "name_kana", "title_grade", "real_name", "birth_date_raw", "birth_date",
                    "shusshin", "shusshin_heya_page", "debut_raw", "debut_basho",
                    "hired_date_raw", "hired_date", "name_history", "photo_url", "photo_local_path",
                    "former_rikishi_photo_url", "former_rikishi_photo_local_path",
                    "former_heya", "former_highest_rank", "former_shikona", "former_shikona_kana",
                    "former_shikona_history", "height_cm", "weight_kg", "tokuiwaza",
                    "shin_juryo_raw", "shin_juryo_basho", "shin_nyumaku_raw", "shin_nyumaku_basho",
                    "shin_sanyaku_raw", "shin_sanyaku_basho", "ozeki_promo_raw", "ozeki_promo_basho",
                    "yokozuna_promo_raw", "yokozuna_promo_basho", "intai_raw", "intai_basho",
                    "career_record_raw", "career_wins", "career_losses", "career_absences", "career_basho_count",
                    "makuuchi_record_raw", "makuuchi_wins", "makuuchi_losses", "makuuchi_absences", "makuuchi_basho_count",
                    "awards_raw", "yusho_makuuchi", "shukun_count", "kanto_count", "gino_count",
                    "yusho_juryo", "yusho_makushita", "yusho_sandanme", "yusho_jonidan", "yusho_jonokuchi",
                    "kinboshi_count", "kimarite_tendency_json", "special_pages_json", "extra_fields_json",
                    "linked_rikishi_nsk_id", "updated_at",
                )}
                fresh.update({k: v for k, v in sr.items() if k in fresh})
                fresh["id"] = max_staff_id
                fresh["updated_at"] = ts
                if sr.get("real_name") and sr.get("birth_date"):
                    fresh["linked_rikishi_nsk_id"] = rik_by_real_bd.get((normalize_search_text(sr["real_name"]), str(sr["birth_date"])))
                new_staff_rows.append(fresh)
                if fresh.get("official_profile_url") and fresh.get("official_profile_type"):
                    new_staff_to_fetch.append(fresh)

    # Carry over previous staff of listed stables whose page could not be fetched/parsed this run
    listed_heya_ids = {int(hm["heya_id"]) for hm in heya_list}
    for d in sorted(ex_staff_by_id.values(), key=lambda x: int(x["id"])):
        hid_keep = int(d["heya_id"])
        if hid_keep in listed_heya_ids and hid_keep not in active_heya_ids:
            kept = dict(d)
            if int(kept["id"]) in used_staff_ids:
                max_staff_id += 1
                kept["id"] = max_staff_id
            used_staff_ids.add(int(kept["id"]))
            new_staff_rows.append(kept)

    # When every listed stable was scraped cleanly, prune closed stables from heya & active roster
    # so a closed stable never leaves an orphan row in heya without a shisho (which would block heya_staff export).
    if len(active_heya_ids) == len(heya_list) and len(active_heya_ids) >= 35:
        h_ph = ",".join("?" for _ in active_heya_ids)
        active_tup = tuple(sorted(active_heya_ids))
        conn.execute(f"DELETE FROM heya_rikishi_roster WHERE heya_id NOT IN ({h_ph})", active_tup)
        conn.execute(f"DELETE FROM heya WHERE heya_id NOT IN ({h_ph})", active_tup)

    # Fetch individual profile pages for any newly appointed staff members (usually 0..10)
    if new_staff_to_fetch:
        def _fetch_staff_prof(st: Dict[str, Any]) -> Tuple[Dict[str, Any], Optional[str]]:
            try:
                return st, http_get_text(f"{JSA_BASE}{st['official_profile_url']}", timeout=15, retries=2)
            except Exception:
                return st, None

        with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
            staff_prof_results = list(pool.map(_fetch_staff_prof, new_staff_to_fetch[:60]))
        for idx_sp, (st, sp_html) in enumerate(staff_prof_results):
            if not sp_html:
                time.sleep(1.0)
                _, sp_html = _fetch_staff_prof(st)
                staff_prof_results[idx_sp] = (st, sp_html)
        for st, sp_html in staff_prof_results:
            if not sp_html:
                continue
            parsed_sp = parse_staff_profile_page(str(st["official_profile_type"]), sp_html)
            for k, v in parsed_sp.items():
                if k in st and v is not None:
                    st[k] = v
            if parsed_sp.get("photo_url"):
                sp_u = str(parsed_sp["photo_url"])
                if "/img/sumo_data/" in sp_u:
                    lp = "images/" + sp_u.split("/img/sumo_data/", 1)[1].lstrip("/")
                else:
                    ext = Path(urllib.parse.urlparse(sp_u).path).suffix or ".jpg"
                    lp = f"images/{st['official_profile_type']}/270x474/{st['official_profile_id']}{ext}"
                st["photo_local_path"] = lp
                full_u = sp_u if sp_u.startswith("http") else f"{JSA_BASE}{sp_u}"
                changed_images.append({"local_path": lp, "url": full_u, "force": True})
            if parsed_sp.get("former_rikishi_photo_url"):
                fp_u = str(parsed_sp["former_rikishi_photo_url"])
                if "/img/sumo_data/" in fp_u:
                    flp = "images/" + fp_u.split("/img/sumo_data/", 1)[1].lstrip("/")
                else:
                    ext = Path(urllib.parse.urlparse(fp_u).path).suffix or ".jpg"
                    flp = f"images/rikishi/270x474/former_{st['official_profile_id']}{ext}"
                st["former_rikishi_photo_local_path"] = flp
                full_fu = fp_u if fp_u.startswith("http") else f"{JSA_BASE}{fp_u}"
                changed_images.append({"local_path": flp, "url": full_fu, "force": True})
                if not st.get("linked_rikishi_nsk_id"):
                    m_pc = re.search(r"/(\d+)\.[A-Za-z]+$", fp_u)
                    if m_pc and m_pc.group(1) in rik_by_photo_code:
                        st["linked_rikishi_nsk_id"] = rik_by_photo_code[m_pc.group(1)]
            if not st.get("linked_rikishi_nsk_id") and st.get("real_name") and st.get("birth_date"):
                st["linked_rikishi_nsk_id"] = rik_by_real_bd.get(
                    (normalize_search_text(str(st["real_name"])), str(st["birth_date"]))
                )

    # On weekly ETag sweeps, HEAD-check existing staff portraits to detect in-place JSA photo replacements
    if check_all_etags and new_staff_rows:
        staff_img_cands: List[Tuple[str, str]] = []
        seen_s_lp: Set[str] = set()
        for st in new_staff_rows:
            for lp_k, u_k in (("photo_local_path", "photo_url"), ("former_rikishi_photo_local_path", "former_rikishi_photo_url")):
                lp_v = str(st.get(lp_k) or "").strip()
                u_v = str(st.get(u_k) or "").strip()
                if lp_v and u_v and lp_v not in seen_s_lp:
                    seen_s_lp.add(lp_v)
                    full_u = u_v if u_v.startswith("http") else f"{JSA_BASE}{u_v}"
                    staff_img_cands.append((lp_v, full_u))

        def _head_staff_img(item: Tuple[str, str]) -> Tuple[str, str, Optional[str]]:
            lp_v, full_u = item
            return lp_v, full_u, http_head_signature(full_u, timeout=10)

        if staff_img_cands:
            with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
                for lp_v, full_u, fp in pool.map(_head_staff_img, staff_img_cands):
                    if not fp:
                        continue
                    prev_fp = image_etags.get(lp_v)
                    image_etags[lp_v] = fp
                    if prev_fp and prev_fp != fp:
                        changed_images.append({"local_path": lp_v, "url": full_u, "force": True})

    shisho_heyas = {int(r["heya_id"]) for r in new_staff_rows if r.get("role") == "shisho"}
    missing_shisho = listed_heya_ids - shisho_heyas
    prev_total_staff = len(ex_staff_by_id)
    if (
        len(new_staff_rows) >= 100
        and not missing_shisho
        and (prev_total_staff == 0 or len(new_staff_rows) >= int(prev_total_staff * 0.8))
    ):
        conn.execute("DELETE FROM heya_staff")
        cols = list(new_staff_rows[0].keys())
        col_sql = ", ".join(cols)
        ph_sql = ", ".join("?" for _ in cols)
        conn.executemany(
            f"INSERT INTO heya_staff ({col_sql}) VALUES ({ph_sql})",
            [tuple(row.get(c) for c in cols) for row in new_staff_rows],
        )
    else:
        print(
            f"[CloudUpdate] Warning: heya_staff integrity guard blocked replace "
            f"(new={len(new_staff_rows)}, prev={prev_total_staff}, missing_shisho={sorted(missing_shisho)}).",
            flush=True,
        )

    print(
        f"[CloudUpdate] JSA Heya/Staff: heyas={len(fetched_heyas)}, staff={len(new_staff_rows)}, "
        f"new_staff_profiles={len(new_staff_to_fetch)}",
        flush=True,
    )
    return True, changed_images


def enrich_active_sumodb_profiles(
    conn: sqlite3.Connection,
    target_basho: str,
    limit: int = 30,
) -> Tuple[Set[int], Set[Tuple[int, str]]]:
    """Politely fetch SumoDB Rikishi.aspx for active wrestlers missing shikona_history_sumodb,
    or Sekitori missing career breakdowns, or wrestlers with a recent kaimei not yet synced to
    shikona_history_sumodb. Never overwrites fresher JSA height/weight.
    """
    touched: Set[int] = set()
    extra_meas: Set[Tuple[int, str]] = set()
    cands = conn.execute(
        """
        SELECT r.id, r.sumodb_id, r.shikona, r.shikona_history_sumodb, r.real_name_sumodb,
               r.university, r.toshiyori_history, r.highest_rank_sumodb, r.highest_rank_basho,
               r.sumodb_career_breakdown_json, r.sumodb_extra_fields_json,
               r.sumodb_photo_url, r.tegata_url
        FROM rikishi r
        WHERE r.sumodb_id IS NOT NULL AND r.is_retired = 0
          AND ((r.current_rank IS NOT NULL AND r.current_rank != '') OR r.nsk_id IS NOT NULL)
          AND (
            r.shikona_history_sumodb IS NULL OR TRIM(r.shikona_history_sumodb) = ''
            OR (r.id IN (SELECT rikishi_id FROM banzuke WHERE basho_id = ? AND division_code IN (1, 2))
                AND (r.sumodb_career_breakdown_json IS NULL OR TRIM(r.sumodb_career_breakdown_json) = ''))
            OR r.id IN (SELECT rikishi_id FROM basho_kaimei WHERE basho_id = ? AND rikishi_id IS NOT NULL)
          )
        LIMIT ?
        """,
        (target_basho, target_basho, limit),
    ).fetchall()
    if not cands:
        return touched, extra_meas

    fetched = 0
    for row in cands:
        rid = int(row["id"])
        sdb_id = int(row["sumodb_id"])
        try:
            time.sleep(0.35)
            html = http_get_text(f"{SUMODB_BASE}/Rikishi.aspx?r={sdb_id}&l=j", timeout=15, retries=2)
            parsed = parse_sumodb_rikishi_page(sdb_id, html)
            if not parsed:
                continue
            fetched += 1
        except Exception:
            continue

        updates: Dict[str, Any] = {}
        if parsed.get("shikona_history_sumodb") and parsed["shikona_history_sumodb"] != row["shikona_history_sumodb"]:
            updates["shikona_history_sumodb"] = parsed["shikona_history_sumodb"]
        if parsed.get("real_name_sumodb") and not row["real_name_sumodb"]:
            updates["real_name_sumodb"] = parsed["real_name_sumodb"]
        if parsed.get("university") and not row["university"]:
            updates["university"] = parsed["university"]
        if parsed.get("toshiyori_history") and parsed["toshiyori_history"] != row["toshiyori_history"]:
            updates["toshiyori_history"] = parsed["toshiyori_history"]
        if parsed.get("highest_rank_sumodb") and not row["highest_rank_sumodb"]:
            updates["highest_rank_sumodb"] = parsed["highest_rank_sumodb"]
        if parsed.get("highest_rank_basho") and not row["highest_rank_basho"]:
            updates["highest_rank_basho"] = parsed["highest_rank_basho"]
        if parsed.get("breakdowns"):
            bd_json = json.dumps(parsed["breakdowns"], ensure_ascii=False)
            if bd_json != row["sumodb_career_breakdown_json"]:
                updates["sumodb_career_breakdown_json"] = bd_json
        if parsed.get("extra_fields"):
            ef_json = json.dumps(parsed["extra_fields"], ensure_ascii=False)
            if ef_json != row["sumodb_extra_fields_json"]:
                updates["sumodb_extra_fields_json"] = ef_json
        if parsed.get("photo_url") and not row["sumodb_photo_url"]:
            pu = str(parsed["photo_url"]).strip()
            updates["sumodb_photo_url"] = pu
            fname = Path(urllib.parse.urlparse(pu).path).name
            if fname:
                updates["sumodb_photo_local_path"] = f"images/sumodb/rikishi/{fname}"
        if parsed.get("tegata_url") and not row["tegata_url"]:
            tu = str(parsed["tegata_url"]).strip()
            updates["tegata_url"] = tu
            fname = Path(urllib.parse.urlparse(tu).path).name
            if fname:
                updates["tegata_local_path"] = f"images/sumodb/tegata/{fname}"

        if updates:
            set_sql = ", ".join(f"{k} = ?" for k in updates)
            conn.execute(f"UPDATE rikishi SET {set_sql} WHERE id = ?", (*updates.values(), rid))
            touched.add(rid)

        for mbid, mh, mw in (parsed.get("measurements") or []):
            if mbid == target_basho:
                continue  # Never override current-basho JSA official height/weight
            cur_m = conn.execute(
                "SELECT 1 FROM rikishi_measurements WHERE rikishi_id = ? AND basho_id = ?",
                (rid, mbid),
            ).fetchone()
            if cur_m is None:
                conn.execute(
                    "INSERT OR IGNORE INTO rikishi_measurements (rikishi_id, basho_id, height_cm, weight_kg) VALUES (?, ?, ?, ?)",
                    (rid, mbid, mh, mw),
                )
                extra_meas.add((rid, mbid))

    if fetched:
        print(f"[CloudUpdate] SumoDB Rikishi.aspx enrichment: fetched={fetched}/{len(cands)}, updated={len(touched)}", flush=True)
    return touched, extra_meas


def _rows_to_dicts(conn: sqlite3.Connection, sql: str, params: tuple = ()) -> List[Dict[str, Any]]:
    cur = conn.execute(sql, params)
    cols = [d[0] for d in cur.description]
    return [dict(zip(cols, row)) for row in cur.fetchall()]


def _hash_payload_obj(obj: Any) -> str:
    raw = json.dumps(obj, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode("utf-8")
    return hashlib.sha256(raw).hexdigest()


def _hash_table_rows(tbl: str, rows: List[Dict[str, Any]]) -> str:
    """Deterministic content hash ignoring volatile updated_at audit timestamps and auto-increment torikumi.id."""
    skip_keys = {"updated_at", "id"} if tbl == "torikumi" else {"updated_at"}
    normalized = [
        {k: v for k, v in r.items() if k not in skip_keys}
        for r in rows
    ]
    return _hash_payload_obj(normalized)


_BASHO_SCOPED_PATCH_TABLES = {
    "banzuke", "basho_awards", "basho_kaimei", "basho_shindeshi", "basho_intai",
    "all_time_yusho", "all_time_sansho", "rikishi_shikona_history",
}
_ALLOWED_REPLAY_TABLES = {
    "basho", "rikishi", "banzuke", "torikumi",
    "basho_awards", "basho_kaimei", "basho_shindeshi", "basho_intai",
    "all_time_yusho", "all_time_sansho",
    "rikishi_measurements", "rikishi_shikona_history",
    "rikishi_questionnaire", "rikishi_related",
    "heya", "heya_staff", "heya_rikishi_roster",
    "kimarite", "kimarite_top_rikishi", "kimarite_rare_winners",
    "rekidai_yokozuna_ozeki",
}


def _rebuild_fts_for_rids(conn: sqlite3.Connection, rids: List[int]) -> None:
    """Rebuild rikishi_fts rows for the specified rikishi IDs inside the caller's transaction."""
    if not rids:
        return
    r_ph = ",".join("?" for _ in rids)
    r_tup = tuple(rids)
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
    if fts_batch:
        conn.executemany("INSERT INTO rikishi_fts (rikishi_id, tokens) VALUES (?, ?)", fts_batch)


def replay_pending_patches(
    conn: sqlite3.Connection,
    manifest: Dict[str, Any],
    release_dir: Path,
    prior_patches_dir: Optional[Path] = None,
) -> int:
    """Replay any published patches in manifest.json newer than base_db_patch_id that are not yet
    baked into sumo_release.db before running a new scrape. Prevents fast match-day runs on a
    weekly base DB from reverting previous daily profile updates or emitting ping-pong duplicate
    patches, and guarantees --rebuild-base never loses earlier basho/profile updates or FTS rows.
    """
    patches_list = manifest.get("patches") or []
    if not patches_list:
        return 0
    ps_ids = [str(pe.get("patch_id") or "").strip() for pe in patches_list]
    base_pid = str(manifest.get("base_db_patch_id") or "").strip()
    start_idx = (ps_ids.index(base_pid) + 1) if (base_pid and base_pid in ps_ids) else 0
    applied = {
        str(r[0]).removeprefix("patch_applied:")
        for r in conn.execute("SELECT key FROM scrape_meta WHERE key LIKE 'patch_applied:%'").fetchall()
    }
    search_dirs = [d for d in (prior_patches_dir, release_dir / "_prior_patches", release_dir / "patches", release_dir) if d is not None]
    replayed = 0
    missing = 0
    replayed_fts_rids: Set[int] = set()
    for pe in patches_list[start_idx:]:
        pid = str(pe.get("patch_id") or "").strip()
        fn = str(pe.get("file") or "").strip()
        if not pid or pid in applied or not fn:
            continue
        pfile = next((d / fn for d in search_dirs if (d / fn).exists()), None)
        if pfile is None:
            missing += 1
            raise RuntimeError(
                f"Missing required prior patch file '{fn}' (patch_id={pid}) during replay_pending_patches; "
                "refusing to continue with out-of-order patch state."
            )
        try:
            with gzip.open(pfile, "rb") as f:
                doc = json.loads(f.read().decode("utf-8"))
        except Exception as e:
            raise RuntimeError(f"Failed to read/parse prior patch {pfile.name}: {e}") from e
        tables = doc.get("tables") or {}
        ordered_tbls = sorted(tables.keys(), key=lambda t: (0 if t == "rikishi" else 1, t))
        with conn:
            for tbl in ordered_tbls:
                if tbl not in _ALLOWED_REPLAY_TABLES:
                    continue
                rows = tables.get(tbl) or []
                if not rows:
                    continue
                valid_cols = [str(r[1]) for r in conn.execute(f"PRAGMA table_info({tbl})").fetchall()]
                valid_set = set(valid_cols)
                if not valid_set:
                    continue
                if tbl == "rikishi":
                    # Reconcile any non-PK UNIQUE collisions (nsk_id / sumo_api_id / sumodb_id) on different IDs
                    # before ON CONFLICT(id) upsert so merged/remapped patches never raise IntegrityError.
                    for r in rows:
                        pid_val = r.get("id")
                        if pid_val is None:
                            continue
                        pid_int = int(pid_val)
                        replayed_fts_rids.add(pid_int)
                        for ucol in ("nsk_id", "sumo_api_id", "sumodb_id"):
                            uval = r.get(ucol)
                            if uval is not None:
                                conn.execute(
                                    f"UPDATE rikishi SET {ucol} = NULL WHERE {ucol} = ? AND id != ?",
                                    (uval, pid_int),
                                )
                elif tbl == "heya" and len(rows) >= 35:
                    # Full authoritative stable list: prune closed stables so heya stays consistent with heya_staff
                    patch_heya_ids = sorted({int(r["heya_id"]) for r in rows if r.get("heya_id") is not None})
                    if len(patch_heya_ids) >= 35:
                        h_ph = ",".join("?" for _ in patch_heya_ids)
                        conn.execute(f"DELETE FROM heya WHERE heya_id NOT IN ({h_ph})", tuple(patch_heya_ids))
                elif tbl == "torikumi":
                    slices = {
                        (str(r.get("basho_id") or ""), int(r.get("day") or 0), int(r.get("is_playoff") or 0), int(r.get("division_code") or 0))
                        for r in rows if r.get("basho_id")
                    }
                    for bid, day_v, po_v, div_v in slices:
                        if div_v > 0:
                            conn.execute(
                                "DELETE FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = ? AND division_code = ?",
                                (bid, day_v, po_v, div_v),
                            )
                        else:
                            conn.execute(
                                "DELETE FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = ?",
                                (bid, day_v, po_v),
                            )
                elif tbl in _BASHO_SCOPED_PATCH_TABLES:
                    bid_counts: Dict[str, int] = {}
                    for r in rows:
                        bid = str(r.get("basho_id") or "")
                        if bid:
                            bid_counts[bid] = bid_counts.get(bid, 0) + 1
                    for bid, pcnt in bid_counts.items():
                        if tbl == "banzuke":
                            ex_cnt = int(conn.execute("SELECT COUNT(*) FROM banzuke WHERE basho_id = ?", (bid,)).fetchone()[0] or 0)
                            # Only wipe a basho's banzuke when the patch carries a full roster; partial repair patches upsert in place
                            if pcnt >= 400 or ex_cnt == 0 or pcnt >= int(ex_cnt * 0.8):
                                conn.execute("DELETE FROM banzuke WHERE basho_id = ?", (bid,))
                        else:
                            conn.execute(f"DELETE FROM {tbl} WHERE basho_id = ?", (bid,))
                elif tbl in ("heya_rikishi_roster", "heya_staff") and len(rows) > 0:
                    known_hids = {int(r[0]) for r in conn.execute("SELECT heya_id FROM heya").fetchall()}
                    if "heya" in tables and tables["heya"]:
                        known_hids = {int(r["heya_id"]) for r in tables["heya"] if r.get("heya_id") is not None}
                    patch_hids = {int(r["heya_id"]) for r in rows if r.get("heya_id") is not None}
                    complete_cover = len(rows) >= 100 and bool(known_hids) and known_hids.issubset(patch_hids)
                    if tbl == "heya_staff":
                        shisho_hids = {int(r["heya_id"]) for r in rows if r.get("role") == "shisho" and r.get("heya_id") is not None}
                        complete_cover = complete_cover and known_hids.issubset(shisho_hids)
                    if complete_cover:
                        conn.execute(f"DELETE FROM {tbl}")
                    else:
                        # Incomplete or single-stable repair patch: replace ONLY the stables present in this patch
                        for hid_v in patch_hids:
                            conn.execute(f"DELETE FROM {tbl} WHERE heya_id = ?", (hid_v,))
                elif tbl == "rikishi_questionnaire":
                    nsks = {int(r["nsk_id"]) for r in rows if r.get("nsk_id")}
                    for nid in nsks:
                        conn.execute("DELETE FROM rikishi_questionnaire WHERE nsk_id = ?", (nid,))
                elif tbl == "rikishi_related":
                    nsks = {int(r["source_nsk_id"]) for r in rows if r.get("source_nsk_id")}
                    for nid in nsks:
                        conn.execute("DELETE FROM rikishi_related WHERE source_nsk_id = ?", (nid,))

                # Group rows by exact valid column signature so heterogeneous-key partial patches
                # never drop keys or overwrite absent fields with NULL.
                grouped_rows: Dict[Tuple[str, ...], List[Dict[str, Any]]] = {}
                for r in rows:
                    r_cols = tuple(c for c in r.keys() if c in valid_set and not (tbl == "torikumi" and c == "id"))
                    if r_cols:
                        grouped_rows.setdefault(r_cols, []).append(r)

                _img_keep_cols = {"photo_local_path", "thumb_local_path", "sumodb_photo_local_path", "tegata_local_path"}
                for ins_cols, batch_rows in grouped_rows.items():
                    col_sql = ", ".join(ins_cols)
                    ph_sql = ", ".join("?" for _ in ins_cols)
                    if tbl == "rikishi" and "id" in ins_cols:
                        upd_parts = []
                        for _c in ins_cols:
                            if _c == "id":
                                continue
                            if _c in _img_keep_cols:
                                upd_parts.append(f"{_c} = COALESCE(NULLIF(TRIM(excluded.{_c}), ''), rikishi.{_c})")
                            else:
                                upd_parts.append(f"{_c} = excluded.{_c}")
                        if upd_parts:
                            conn.executemany(
                                f"INSERT INTO rikishi ({col_sql}) VALUES ({ph_sql}) ON CONFLICT(id) DO UPDATE SET {', '.join(upd_parts)}",
                                [tuple(r.get(c) for c in ins_cols) for r in batch_rows],
                            )
                        else:
                            conn.executemany(
                                f"INSERT OR IGNORE INTO rikishi ({col_sql}) VALUES ({ph_sql})",
                                [tuple(r.get(c) for c in ins_cols) for r in batch_rows],
                            )
                    else:
                        verb = "INSERT INTO" if tbl == "torikumi" else "INSERT OR REPLACE INTO"
                        conn.executemany(
                            f"{verb} {tbl} ({col_sql}) VALUES ({ph_sql})",
                            [tuple(r.get(c) for c in ins_cols) for r in batch_rows],
                        )
            for rid_v in (doc.get("fts_rebuild_rikishi_ids") or []):
                if rid_v is not None:
                    replayed_fts_rids.add(int(rid_v))
            conn.execute(
                "INSERT INTO scrape_meta(key, value, updated_at) VALUES (?, ?, ?) "
                "ON CONFLICT(key) DO UPDATE SET value=excluded.value, updated_at=excluded.updated_at",
                (f"patch_applied:{pid}", str(doc.get("basho_id") or pe.get("basho_id") or ""), now_iso()),
            )
        applied.add(pid)
        replayed += 1
    if replayed_fts_rids:
        _sorted_rids = sorted(replayed_fts_rids)
        with conn:
            # Keep win-rate & consecutive-bout metrics fresh after replaying older 82-col or partial patches
            _rcols = {str(r[1]) for r in conn.execute("PRAGMA table_info(rikishi)").fetchall()}
            if {"career_win_rate", "makuuchi_win_rate", "max_consecutive_bouts", "max_makuuchi_consecutive_bouts"}.issubset(_rcols):
                _held_rows = conn.execute(
                    "SELECT basho_id FROM banzuke GROUP BY basho_id HAVING SUM(COALESCE(wins, 0)) > 0 ORDER BY basho_id"
                ).fetchall()
                _held_idx = {str(r[0]): i for i, r in enumerate(_held_rows)}
                _latest_held = str(_held_rows[-1][0]) if _held_rows else None
                _latest_in_prog = bool(_latest_held) and (
                    conn.execute(
                        "SELECT COUNT(*) FROM banzuke WHERE basho_id = ? AND division_code = 1 AND (COALESCE(wins, 0) + COALESCE(losses, 0) + COALESCE(absences, 0)) >= 15",
                        (_latest_held,),
                    ).fetchone()[0]
                    == 0
                )
                _covid_exempt = {
                    (6, "202207"), (1782, "202207"), (2256, "202207"), (2497, "202207"),
                    (2098, "202101"), (381, "202009"), (381, "202207"), (405, "202103"),
                    (405, "202205"), (575, "202107"), (1335, "202103"), (1365, "202103"),
                    (1665, "202103"), (1665, "202105"),
                }
                _fought_chars = set("○●□★☆△◇")
                for _st in range(0, len(_sorted_rids), 400):
                    _sub = _sorted_rids[_st:_st + 400]
                    _ph = ",".join("?" for _ in _sub)
                    conn.execute(
                        f"""
                        UPDATE rikishi
                        SET career_win_rate = CASE
                                WHEN COALESCE(career_wins, 0) + COALESCE(career_losses, 0) > 0
                                THEN ROUND(100.0 * COALESCE(career_wins, 0) / (COALESCE(career_wins, 0) + COALESCE(career_losses, 0)), 2)
                                ELSE NULL
                            END,
                            makuuchi_win_rate = CASE
                                WHEN COALESCE(makuuchi_wins, 0) + COALESCE(makuuchi_losses, 0) > 0
                                THEN ROUND(100.0 * COALESCE(makuuchi_wins, 0) / (COALESCE(makuuchi_wins, 0) + COALESCE(makuuchi_losses, 0)), 2)
                                ELSE NULL
                            END
                        WHERE id IN ({_ph})
                        """,
                        _sub,
                    )
                    _brows = conn.execute(
                        f"""
                        SELECT rikishi_id, basho_id, division_code,
                               COALESCE(wins, 0), COALESCE(losses, 0), COALESCE(absences, 0), hoshi_str
                        FROM banzuke
                        WHERE rikishi_id IN ({_ph}) AND division_code IN (1, 2, 3, 4, 5, 6, 8)
                        ORDER BY rikishi_id, basho_id
                        """,
                        _sub,
                    ).fetchall()
                    _cur_rid = None
                    _cur_all = _best_all = _cur_maku = _best_maku = 0
                    _prev_hidx = -1
                    _upd_s = []
                    for _rid, _bid, _div, _w, _l, _ab, _hoshi in _brows:
                        if _rid != _cur_rid:
                            if _cur_rid is not None:
                                _upd_s.append((_best_all or None, _best_maku or None, _cur_rid))
                            _cur_rid = _rid
                            _cur_all = _best_all = _cur_maku = _best_maku = 0
                            _prev_hidx = -1
                        _hidx = _held_idx.get(str(_bid))
                        if _hidx is None:
                            continue
                        if _prev_hidx >= 0 and (_hidx - _prev_hidx) > 1:
                            _cur_all = _cur_maku = 0
                        _prev_hidx = _hidx
                        if _div == 8:
                            _cur_all = _cur_maku = 0
                            continue
                        _is_cov = (_rid, _bid) in _covid_exempt
                        if _w == 0 and _l == 0 and _ab == 0:
                            _ongoing_unstarted = _latest_in_prog and str(_bid) == _latest_held and (not _hoshi or ("休" not in _hoshi and "■" not in _hoshi))
                            if not _is_cov and not _ongoing_unstarted:
                                _cur_all = _cur_maku = 0
                            continue
                        _fp = _hoshi.count("■") if _hoshi else 0
                        _fought = max(0, _w + _l - _fp)
                        _dec_lim = _w + _l + _ab
                        if _is_cov or (_ab == 0 and _fp == 0):
                            _cur_all += _fought
                            if _cur_all > _best_all:
                                _best_all = _cur_all
                        elif _hoshi:
                            if _div <= 2:
                                _dpos = 0
                                for _ch in _hoshi:
                                    if _ch in _fought_chars:
                                        _dpos += 1
                                        _cur_all += 1
                                        if _cur_all > _best_all:
                                            _best_all = _cur_all
                                    elif _ch in ("■", "休"):
                                        _dpos += 1
                                        _cur_all = 0
                                    elif _ch == "-":
                                        if _ab > 0 and _dpos < _dec_lim:
                                            _cur_all = 0
                                        _dpos += 1
                            elif _fp > 0:
                                for _ch in _hoshi.split("■", 1)[0]:
                                    if _ch in _fought_chars:
                                        _cur_all += 1
                                        if _cur_all > _best_all:
                                            _best_all = _cur_all
                                _cur_all = 0
                            else:
                                _cur_all = 0
                        else:
                            _cur_all = 0
                        if _div == 1:
                            if _is_cov or (_ab == 0 and _fp == 0):
                                _cur_maku += _fought
                                if _cur_maku > _best_maku:
                                    _best_maku = _cur_maku
                            elif _hoshi:
                                _dpos = 0
                                for _ch in _hoshi:
                                    if _ch in _fought_chars:
                                        _dpos += 1
                                        _cur_maku += 1
                                        if _cur_maku > _best_maku:
                                            _best_maku = _cur_maku
                                    elif _ch in ("■", "休"):
                                        _dpos += 1
                                        _cur_maku = 0
                                    elif _ch == "-":
                                        if _ab > 0 and _dpos < _dec_lim:
                                            _cur_maku = 0
                                        _dpos += 1
                            else:
                                _cur_maku = 0
                        else:
                            _cur_maku = 0
                    if _cur_rid is not None:
                        _upd_s.append((_best_all or None, _best_maku or None, _cur_rid))
                    if _upd_s:
                        conn.executemany(
                            "UPDATE rikishi SET max_consecutive_bouts = ?, max_makuuchi_consecutive_bouts = ? WHERE id = ?",
                            _upd_s,
                        )
            _rebuild_fts_for_rids(conn, _sorted_rids)
    if replayed or missing:
        print(f"[CloudUpdate] Prior patch replay: replayed={replayed}, missing_files={missing}, fts_rebuilt={len(replayed_fts_rids)}", flush=True)
    return replayed


def export_patch_from_release_db(
    release_db: Path,
    release_dir: Path,
    basho_ids: List[str],
    touched_rids: Set[int],
    include_heya: bool = False,
    force: bool = False,
    extra_intai_bashos: Optional[Set[str]] = None,
    qa_changed_nsks: Optional[Set[int]] = None,
    rel_changed_nsks: Optional[Set[int]] = None,
    extra_measurement_keys: Optional[Set[Tuple[int, str]]] = None,
    forced_images: Optional[List[Dict[str, Any]]] = None,
    image_etags: Optional[Dict[str, str]] = None,
) -> Optional[Path]:
    conn = sqlite3.connect(str(release_db))
    conn.row_factory = sqlite3.Row
    ph = ",".join("?" for _ in basho_ids)
    b_tup = tuple(basho_ids)
    primary_basho = max(basho_ids)

    basho_id_set = set(basho_ids)
    intai_bids = sorted(basho_id_set | (extra_intai_bashos or set()))
    intai_ph = ",".join("?" for _ in intai_bids)

    tables_payload: Dict[str, List[Dict[str, Any]]] = {
        "basho": _rows_to_dicts(conn, f"SELECT * FROM basho WHERE basho_id IN ({ph}) ORDER BY basho_id", b_tup),
        "basho_awards": _rows_to_dicts(conn, f"SELECT * FROM basho_awards WHERE basho_id IN ({ph}) ORDER BY basho_id, id", b_tup),
        "basho_kaimei": _rows_to_dicts(conn, f"SELECT * FROM basho_kaimei WHERE basho_id IN ({ph}) ORDER BY basho_id, sort_order", b_tup),
        "basho_shindeshi": _rows_to_dicts(conn, f"SELECT * FROM basho_shindeshi WHERE basho_id IN ({ph}) ORDER BY basho_id, sort_order", b_tup),
        "basho_intai": _rows_to_dicts(conn, f"SELECT * FROM basho_intai WHERE basho_id IN ({intai_ph}) ORDER BY basho_id, sort_order", tuple(intai_bids)),
        "all_time_yusho": _rows_to_dicts(conn, f"SELECT * FROM all_time_yusho WHERE basho_id IN ({ph}) ORDER BY basho_id, division_code, sort_order", b_tup),
        "all_time_sansho": _rows_to_dicts(conn, f"SELECT * FROM all_time_sansho WHERE basho_id IN ({ph}) ORDER BY basho_id, award_name, sort_order", b_tup),
        "banzuke": _rows_to_dicts(conn, f"SELECT * FROM banzuke WHERE basho_id IN ({ph}) ORDER BY basho_id, division_code, rank_order, rikishi_id", b_tup),
        "torikumi": _rows_to_dicts(conn, f"SELECT * FROM torikumi WHERE basho_id IN ({ph}) ORDER BY basho_id, division_code, day, is_playoff, bout_order", b_tup),
        "rikishi_measurements": _rows_to_dicts(conn, f"SELECT * FROM rikishi_measurements WHERE basho_id IN ({ph}) ORDER BY rikishi_id, basho_id", b_tup),
        "rikishi_shikona_history": _rows_to_dicts(conn, f"SELECT * FROM rikishi_shikona_history WHERE basho_id IN ({ph}) ORDER BY rikishi_id, basho_id", b_tup),
    }

    extra_meas_added = False
    if extra_measurement_keys:
        seen_mk = {(int(r["rikishi_id"]), str(r["basho_id"])) for r in tables_payload["rikishi_measurements"]}
        for m_rid, m_bid in sorted(extra_measurement_keys):
            if (m_rid, m_bid) in seen_mk:
                continue
            extra_rows = _rows_to_dicts(
                conn,
                "SELECT * FROM rikishi_measurements WHERE rikishi_id = ? AND basho_id = ?",
                (m_rid, m_bid),
            )
            if extra_rows:
                tables_payload["rikishi_measurements"].extend(extra_rows)
                seen_mk.add((m_rid, m_bid))
                if m_bid not in basho_id_set:
                    extra_meas_added = True

    if qa_changed_nsks:
        q_list = sorted(qa_changed_nsks)
        q_ph = ",".join("?" for _ in q_list)
        tables_payload["rikishi_questionnaire"] = _rows_to_dicts(
            conn,
            f"SELECT * FROM rikishi_questionnaire WHERE nsk_id IN ({q_ph}) ORDER BY nsk_id, sort_order",
            tuple(q_list),
        )
    if rel_changed_nsks:
        rl_list = sorted(rel_changed_nsks)
        rl_ph = ",".join("?" for _ in rl_list)
        tables_payload["rikishi_related"] = _rows_to_dicts(
            conn,
            f"SELECT * FROM rikishi_related WHERE source_nsk_id IN ({rl_ph}) ORDER BY source_nsk_id, relation_type, sort_order, target_nsk_id",
            tuple(rl_list),
        )

    # Canonical active + target-basho participant IDs (deterministic baseline for rikishi table hash)
    canonical_rids: Set[int] = set()
    for r in tables_payload["banzuke"]:
        if r.get("rikishi_id") is not None:
            canonical_rids.add(int(r["rikishi_id"]))
    for r in tables_payload["torikumi"]:
        if r.get("east_rikishi_id") is not None:
            canonical_rids.add(int(r["east_rikishi_id"]))
        if r.get("west_rikishi_id") is not None:
            canonical_rids.add(int(r["west_rikishi_id"]))
    for ev_tbl in ("basho_kaimei", "basho_shindeshi", "basho_intai"):
        for r in tables_payload.get(ev_tbl, []):
            if r.get("rikishi_id") is not None and str(r.get("basho_id") or "") in basho_id_set:
                canonical_rids.add(int(r["rikishi_id"]))
    for r in conn.execute(
        "SELECT id FROM rikishi WHERE is_retired = 0 AND ((current_rank IS NOT NULL AND current_rank != '') OR nsk_id IS NOT NULL)"
    ).fetchall():
        canonical_rids.add(int(r[0]))

    off_scope_rids = set(touched_rids) - canonical_rids
    sorted_rids = sorted(canonical_rids | touched_rids)
    new_images: List[Dict[str, Any]] = []
    seen_img: Set[str] = set()
    # Forced/changed portraits come FIRST so SyncEngine always prioritizes them
    for fi in (forced_images or []):
        lp = str(fi.get("local_path") or "")
        u = str(fi.get("url") or "")
        if lp and u and lp not in seen_img:
            new_images.append({"local_path": lp, "url": u, "force": bool(fi.get("force", True))})
            seen_img.add(lp)

    if sorted_rids:
        r_ph = ",".join("?" for _ in sorted_rids)
        r_tup = tuple(sorted_rids)
        rik_rows = _rows_to_dicts(conn, f"SELECT * FROM rikishi WHERE id IN ({r_ph}) ORDER BY id", r_tup)
        tables_payload["rikishi"] = rik_rows
        for rr in rik_rows:
            for lp_col, url_col, base in [
                ("photo_local_path", "photo_url", JSA_BASE),
                ("thumb_local_path", "thumb_url", JSA_BASE),
                ("sumodb_photo_local_path", "sumodb_photo_url", SUMODB_BASE),
                ("tegata_local_path", "tegata_url", SUMODB_BASE),
            ]:
                lp, u = rr.get(lp_col), rr.get(url_col)
                if lp and u and lp not in seen_img:
                    full_u = u if str(u).startswith("http") else (base + (u if str(u).startswith("/") else "/" + str(u)))
                    new_images.append({"local_path": str(lp), "url": full_u})
                    seen_img.add(str(lp))

        # Refresh FTS5 in local release_db too (including rikishi_shikona_history)
        with conn:
            _rebuild_fts_for_rids(conn, sorted_rids)

    if include_heya:
        heya_export = _rows_to_dicts(conn, "SELECT * FROM heya ORDER BY heya_id")
        staff_export = _rows_to_dicts(conn, "SELECT * FROM heya_staff ORDER BY id")
        roster_export = _rows_to_dicts(conn, "SELECT * FROM heya_rikishi_roster ORDER BY heya_id, nsk_id")
        tables_payload["heya"] = heya_export
        exp_hids = {int(h["heya_id"]) for h in heya_export}
        shisho_exp_hids = {int(s["heya_id"]) for s in staff_export if s.get("role") == "shisho"}
        if len(staff_export) >= 100 and exp_hids.issubset(shisho_exp_hids):
            tables_payload["heya_staff"] = staff_export
        else:
            print(
                f"[CloudUpdate] Warning: Refusing to export incomplete heya_staff "
                f"(rows={len(staff_export)}, missing_shisho={sorted(exp_hids - shisho_exp_hids)}).",
                flush=True,
            )
        roster_exp_hids = {int(r["heya_id"]) for r in roster_export}
        if len(roster_export) >= 400 and len(roster_exp_hids) >= max(1, len(exp_hids) - 2):
            tables_payload["heya_rikishi_roster"] = roster_export
        else:
            print(
                f"[CloudUpdate] Warning: Refusing to export incomplete heya_rikishi_roster "
                f"(rows={len(roster_export)}, stables={len(roster_exp_hids)}/{len(exp_hids)}).",
                flush=True,
            )

    # Per-table content fingerprinting over canonical scope so one-shot extras (off-basho intai,
    # historical measurements, off-banzuke newly retired wrestlers, sparse QA/related diffs) trigger
    # this patch cleanly WITHOUT poisoning table_hashes and causing a duplicate patch on the next run!
    mf_path = release_dir / "manifest.json"
    mf = json.loads(mf_path.read_text(encoding="utf-8")) if mf_path.exists() else {}
    all_table_hashes: Dict[str, Dict[str, str]] = mf.get("table_hashes") or {}
    prev_tbl_hashes: Dict[str, str] = all_table_hashes.get(primary_basho) or {}

    cur_tbl_hashes: Dict[str, str] = {}
    changed_tables: List[str] = []
    for tbl, rows in tables_payload.items():
        if not rows or tbl in ("rikishi_questionnaire", "rikishi_related"):
            continue
        if tbl == "rikishi":
            hash_rows = [r for r in rows if int(r["id"]) in canonical_rids]
        elif tbl in ("basho_intai", "rikishi_measurements"):
            hash_rows = [r for r in rows if str(r.get("basho_id") or "") in basho_id_set]
        else:
            hash_rows = rows
        if not hash_rows:
            continue
        th = _hash_table_rows(tbl, hash_rows)
        cur_tbl_hashes[tbl] = th
        if prev_tbl_hashes.get(tbl) != th:
            changed_tables.append(tbl)

    has_forced_img = bool(forced_images)
    has_extra_updates = (
        bool(off_scope_rids)
        or bool((extra_intai_bashos or set()) - basho_id_set)
        or extra_meas_added
        or bool(qa_changed_nsks)
        or bool(rel_changed_nsks)
    )
    # Persist updated image_etags into manifest.json even if no SQL data changed
    if image_etags is not None and image_etags != (mf.get("image_etags") or {}):
        mf["image_etags"] = image_etags
        mf_path.write_text(json.dumps(mf, ensure_ascii=False, indent=2), encoding="utf-8")

    if not changed_tables and not has_forced_img and not has_extra_updates and not force:
        print(
            f"[CloudUpdate] No data changes for {primary_basho} across {len(cur_tbl_hashes)} tables. Skipping duplicate patch.",
            flush=True,
        )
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

    content_hash = _hash_payload_obj(cur_tbl_hashes)
    meta_key = f"cloud_patch_hash:{primary_basho}"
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

    # Update manifest.json cleanly (including per-table hashes & image_etags)
    patches_list = mf.get("patches") or []
    row_summary = {k: len(v) for k, v in tables_payload.items() if v}
    if new_images:
        row_summary["new_images"] = len(new_images)
    entry = {
        "patch_id": patch_id,
        "basho_id": primary_basho,
        "file": patch_file.name,
        "size_bytes": patch_file.stat().st_size,
        "size_kb": round(patch_file.stat().st_size / 1024.0, 1),
        "sha256": sha256_file(patch_file),
        "created_at": patch_doc["created_at"],
        "row_summary": row_summary,
    }
    patches_list = [p for p in patches_list if p.get("patch_id") != patch_id]
    patches_list.append(entry)
    # Never prune base_db_patch_id or any unbaked patch newer than base_db_patch_id
    # (prevents busy honbasho 30-min crons from evicting base_db_patch_id before --rebuild-base runs).
    base_pid_keep = str(mf.get("base_db_patch_id") or "").strip()
    if len(patches_list) > 30:
        keep_from = len(patches_list) - 30
        if base_pid_keep:
            p_ids_cur = [str(p.get("patch_id") or "").strip() for p in patches_list]
            if base_pid_keep in p_ids_cur:
                keep_from = min(keep_from, p_ids_cur.index(base_pid_keep))
        patches_list = patches_list[keep_from:]
    # Track portraits replaced in-place since images_pack.zip was created so fresh installs refresh them too
    if forced_images:
        upd_imgs_map: Dict[str, Dict[str, Any]] = {
            str(x.get("local_path") or ""): x
            for x in (mf.get("updated_images") or [])
            if isinstance(x, dict) and x.get("local_path") and x.get("url")
        }
        for fi in forced_images:
            lp_fi = str(fi.get("local_path") or "").strip()
            u_fi = str(fi.get("url") or "").strip()
            if lp_fi and u_fi:
                upd_imgs_map[lp_fi] = {
                    "local_path": lp_fi,
                    "url": u_fi,
                    "updated_at": patch_doc["created_at"],
                }
        upd_imgs_sorted = sorted(upd_imgs_map.values(), key=lambda x: str(x.get("updated_at") or ""))[-250:]
        mf["updated_images"] = upd_imgs_sorted
    merged_tbl_hashes = dict(prev_tbl_hashes)
    merged_tbl_hashes.update(cur_tbl_hashes)
    all_table_hashes[primary_basho] = merged_tbl_hashes
    # Keep only the 6 most recent bashos in manifest table_hashes
    for old_b in sorted(all_table_hashes.keys())[:-6]:
        all_table_hashes.pop(old_b, None)
    mf["table_hashes"] = all_table_hashes
    if image_etags is not None:
        mf["image_etags"] = image_etags
    mf["patches"] = patches_list
    mf["latest_patch_id"] = patch_id
    mf["latest_basho_id"] = max(str(mf.get("latest_basho_id") or ""), primary_basho)
    mf["updated_at"] = patch_doc["created_at"]
    mf_path.write_text(json.dumps(mf, ensure_ascii=False, indent=2), encoding="utf-8")

    print(
        f"[CloudUpdate] Exported {patch_file.name} ({entry['size_kb']} KB gz) | "
        f"changed={changed_tables} | forced_imgs={len(forced_images or [])} | rows={entry['row_summary']}",
        flush=True,
    )
    return patch_file


def main() -> None:
    ap = argparse.ArgumentParser(description="Direct sumo_release.db cloud incremental updater.")
    ap.add_argument("--release-dir", default="data/release")
    ap.add_argument("--prior-patches-dir", default=None, help="Directory holding already-published patch_*.json.gz files to replay onto base DB before scraping")
    ap.add_argument("--basho", default=None, help="Explicit YYYYMM basho override")
    ap.add_argument("--include-profiles", action="store_true", help="Refresh active JSA profiles (height/weight/tokuiwaza/QA/related/photos), JSA intai/shindeshi, Sumo-API active master & SumoDB missing profiles")
    ap.add_argument("--include-heya", action="store_true", help="Re-scrape official JSA heya/staff/roster and export in patch")
    ap.add_argument("--check-all-etags", action="store_true", help="HEAD-check portrait ETags for all ~600 active wrestlers (default checks Sekitori + URL changes)")
    ap.add_argument("--rebuild-base", action="store_true", help="Re-compress updated sumo_release.db -> sumo_release.db.gz")
    ap.add_argument("--force", action="store_true", help="Force patch export even if content hash matches")
    args = ap.parse_args()

    release_dir = Path(args.release_dir)
    release_db = release_dir / "sumo_release.db"
    if not release_db.exists():
        raise FileNotFoundError(f"Release DB not found: {release_db}")

    mf_path = release_dir / "manifest.json"
    mf_init = json.loads(mf_path.read_text(encoding="utf-8")) if mf_path.exists() else {}
    image_etags: Dict[str, str] = dict(mf_init.get("image_etags") or {})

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
        f"=== CloudUpdate target={target_basho} ({latest_label}) jsa={jsa_basho} "
        f"latest_day={latest_day} po={has_po} profiles={args.include_profiles} heya={args.include_heya} ===",
        flush=True,
    )

    conn = sqlite3.connect(str(release_db))
    conn.row_factory = sqlite3.Row
    prior_dir = Path(args.prior_patches_dir) if args.prior_patches_dir else (release_dir / "_prior_patches")
    replay_pending_patches(conn, mf_init, release_dir, prior_patches_dir=prior_dir)
    sdb_to_rid = {
        int(r[0]): int(r[1])
        for r in conn.execute("SELECT sumodb_id, id FROM rikishi WHERE sumodb_id IS NOT NULL").fetchall()
    }
    heya_to_id: Dict[str, int] = {}
    for r in conn.execute("SELECT heya_id, short_name, name FROM heya").fetchall():
        heya_to_id[clean_text(r["short_name"])] = int(r["heya_id"])
        heya_to_id[clean_text(r["name"])] = int(r["heya_id"])

    touched: Set[int] = set()
    extra_intai_bashos: Set[str] = set()
    qa_changed_nsks: Set[int] = set()
    rel_changed_nsks: Set[int] = set()
    extra_meas_keys: Set[Tuple[int, str]] = set()
    forced_images: List[Dict[str, Any]] = []
    heya_refreshed = False

    with conn:
        jsa_ok = False
        existing_bz_count = conn.execute("SELECT COUNT(*) FROM banzuke WHERE basho_id = ?", (target_basho,)).fetchone()[0]
        # 1. Source 1 (JSA): Banzuke + Kaimei (always run on new basho or comprehensive sync)
        if jsa_basho == target_basho and (existing_bz_count < 400 or args.include_profiles or args.include_heya or args.force):
            try:
                jsa_touched = update_banzuke_from_jsa(conn, target_basho, jsa_name_jp, heya_to_id)
                touched.update(jsa_touched)
                jsa_ok = bool(jsa_touched)
            except Exception as e:
                print(f"[CloudUpdate] Warning: JSA official banzuke sync failed ({e}); continuing with SumoDB.", flush=True)

        # 2. Source 2 (SumoDB): Rich 8-div Banzuke + Kaimei/Shindeshi/Intai
        try:
            touched.update(update_banzuke_and_events(conn, target_basho, latest_label, sdb_to_rid, heya_to_id))
        except Exception as e:
            if not jsa_ok and existing_bz_count == 0:
                raise
            print(f"[CloudUpdate] Warning: SumoDB banzuke sync skipped ({e}); preserving JSA official data.", flush=True)

        # 3. Source 3 (Sumo-API): Basho ISO dates + venue_en
        enrich_basho_from_sumo_api(conn, target_basho)

        # 4. Source 2 + 1: Live Torikumi & Champions/Sansho
        if latest_day > 0:
            _, t_rids = update_torikumi_days(conn, target_basho, latest_day, has_po, prefetched_res, sdb_to_rid, heya_to_id)
            touched.update(t_rids)
            day15_decided = conn.execute(
                "SELECT COUNT(*) FROM torikumi WHERE basho_id = ? AND division_code = 1 AND day = 15 AND is_playoff = 0 AND winner_side IN ('east', 'west')",
                (target_basho,),
            ).fetchone()[0]
            if latest_day >= 15 and day15_decided >= 10:
                update_yusho_and_sansho_for_basho(conn, {target_basho}, sdb_to_rid)

        # 5. Comprehensive 3-source profile/heya/intai sync (daily evening, banzuke window, weekly, or manual)
        if args.include_heya:
            heya_refreshed, heya_imgs = update_heya_and_staff_from_jsa(
                conn, image_etags, check_all_etags=args.check_all_etags or args.rebuild_base
            )
            forced_images.extend(heya_imgs)
            # Refresh heya_to_id after scraping latest official stables
            heya_to_id.clear()
            for r in conn.execute("SELECT heya_id, short_name, name FROM heya").fetchall():
                heya_to_id[clean_text(r["short_name"])] = int(r["heya_id"])
                heya_to_id[clean_text(r["name"])] = int(r["heya_id"])

        if args.include_profiles:
            # 5a. JSA Intai + Shindeshi
            it_rids, it_bids = update_intai_and_shindeshi_from_jsa(conn, target_basho)
            touched.update(it_rids)
            extra_intai_bashos.update(it_bids)
            # 5b. Sumo-API active master (cross-links IDs & backfills English + historical measurements)
            api_rids, api_meas = enrich_active_rikishi_from_sumo_api(conn, target_basho)
            touched.update(api_rids)
            extra_meas_keys.update(api_meas)
            # 5c. JSA Official Active Profiles (authoritative height/weight, tokuiwaza, full shikona, promos, QA, related, portrait ETags)
            prof_rids, qa_nsks, rel_nsks, prof_imgs = update_active_profiles_from_jsa(
                conn, target_basho, image_etags, check_all_etags=args.check_all_etags or args.rebuild_base
            )
            touched.update(prof_rids)
            qa_changed_nsks.update(qa_nsks)
            rel_changed_nsks.update(rel_nsks)
            forced_images.extend(prof_imgs)
            # 5d. SumoDB Rikishi.aspx deep enrichment for active wrestlers missing SumoDB history/breakdowns
            sdb_p_rids, sdb_meas = enrich_active_sumodb_profiles(conn, target_basho, limit=30)
            touched.update(sdb_p_rids)
            extra_meas_keys.update(sdb_meas)

        touched.update(_recompute_banzuke_and_rikishi_aggregates(conn, target_basho))
        touched.update(_reconcile_basho_derived_fields(conn, target_basho, skip_roster=heya_refreshed))
    conn.close()

    patch_path = export_patch_from_release_db(
        release_db=release_db,
        release_dir=release_dir,
        basho_ids=[target_basho],
        touched_rids=touched,
        include_heya=args.include_heya or heya_refreshed,
        force=args.force,
        extra_intai_bashos=extra_intai_bashos,
        qa_changed_nsks=qa_changed_nsks,
        rel_changed_nsks=rel_changed_nsks,
        extra_measurement_keys=extra_meas_keys,
        forced_images=forced_images,
        image_etags=image_etags,
    )

    if args.rebuild_base:
        mf = json.loads(mf_path.read_text(encoding="utf-8")) if mf_path.exists() else {}
        new_patch_id = patch_path.name.removeprefix("patch_").removesuffix(".json.gz") if patch_path else None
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
            if new_patch_id:
                # Stamp the newly exported patch (already generated from this exact DB)
                conn_stamp.execute(
                    "INSERT INTO scrape_meta(key, value, updated_at) VALUES (?, ?, ?) "
                    "ON CONFLICT(key) DO UPDATE SET value=excluded.value, updated_at=excluded.updated_at",
                    (f"patch_applied:{new_patch_id}", target_basho, now_iso()),
                )
            applied_in_db = {
                str(r[0]).removeprefix("patch_applied:")
                for r in conn_stamp.execute("SELECT key FROM scrape_meta WHERE key LIKE 'patch_applied:%'").fetchall()
            }
        conn_stamp.close()

        # Only advance base_db_patch_id to the highest contiguous manifest patch actually baked into release_db
        ps_list = mf.get("patches") or []
        ps_ids = [pe.get("patch_id") for pe in ps_list]
        old_base = mf.get("base_db_patch_id")
        start_idx = (ps_ids.index(old_base) + 1) if (old_base and old_base in ps_ids) else 0
        baked_patch_id = old_base
        for pe in ps_list[start_idx:]:
            pid = pe.get("patch_id")
            if not pid:
                continue
            if pid in applied_in_db:
                baked_patch_id = pid
            else:
                # Stop at the first un-replayed gap so fresh installs still download it
                break

        gz_out = release_dir / "sumo_release.db.gz"
        compress_db_gz(release_db, gz_out)
        if mf_path.exists():
            arts = mf.setdefault("artifacts", {})
            arts["sumo_release.db"] = {
                "file": "sumo_release.db",
                "size_bytes": release_db.stat().st_size,
                "size_mb": round(release_db.stat().st_size / (1024 * 1024), 2),
                "sha256": sha256_file(release_db),
            }
            arts["sumo_release.db.gz"] = {
                "file": "sumo_release.db.gz",
                "size_bytes": gz_out.stat().st_size,
                "size_mb": round(gz_out.stat().st_size / (1024 * 1024), 2),
                "sha256": sha256_file(gz_out),
            }
            if baked_patch_id:
                mf["base_db_patch_id"] = baked_patch_id
            now_rebuilt = now_iso()
            mf["base_db_rebuilt_at"] = now_rebuilt
            mf["updated_at"] = now_rebuilt
            mf_path.write_text(json.dumps(mf, ensure_ascii=False, indent=2), encoding="utf-8")

    print(f"=== CloudUpdate complete in {time.time() - t0:.2f}s (patch={patch_path.name if patch_path else 'none'}) ===", flush=True)


if __name__ == "__main__":
    main()
