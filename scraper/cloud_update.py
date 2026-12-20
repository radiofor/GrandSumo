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
import datetime
import gzip
import hashlib
import json
import re
import sqlite3
import sys
import time
import urllib.request
from pathlib import Path
from typing import Any, Dict, List, Optional, Set, Tuple

sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_release import _build_fts_tokens, compress_db_gz, sha256_file
from jp_utils import clean_text, normalize_search_text, strip_tags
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


def _extract_selected_basho(html: str) -> Tuple[Optional[str], Optional[str]]:
    m_sel = re.search(r"<select[^>]*id=['\"]xbasho['\"][^>]*>(.*?)</select>", html, re.S | re.I)
    scope = m_sel.group(1) if m_sel else html
    m = re.search(r"<option[^>]*value=['\"]?(\d{6})['\"]?[^>]*selected[^>]*>(.*?)</option>", scope, re.S | re.I)
    if not m:
        m = re.search(r"<option[^>]*selected[^>]*value=['\"]?(\d{6})['\"]?[^>]*>(.*?)</option>", scope, re.S | re.I)
    if not m:
        return None, None
    return m.group(1), clean_text(m.group(2))


def discover_latest_state() -> Tuple[str, Optional[str], int, bool, Optional[str]]:
    """Query SumoDB Banzuke.aspx & Results.aspx to find latest basho_id and match day."""
    bz_html = http_get_text(f"{SUMODB_BASE}/Banzuke.aspx?l=j")
    bz_basho, bz_label = _extract_selected_basho(bz_html)

    time.sleep(0.4)
    res_html = http_get_text(f"{SUMODB_BASE}/Results.aspx?l=j")
    res_basho, res_label = _extract_selected_basho(res_html)

    m_rd = re.search(r"<select[^>]*id=['\"]xday['\"][^>]*>(.*?)</select>", res_html, re.S | re.I)
    res_day = 15
    has_playoff_opt = False
    if m_rd:
        day_sel = m_rd.group(1)
        has_playoff_opt = bool(re.search(r"value=['\"]?16['\"]?", day_sel))
        md = re.search(r"<option[^>]*value=['\"]?(\d+)['\"]?[^>]*selected", day_sel, re.I)
        if not md:
            md = re.search(r"<option[^>]*selected[^>]*value=['\"]?(\d+)['\"]?", day_sel, re.I)
        if md:
            res_day = int(md.group(1))

    candidates = [x for x in (bz_basho, res_basho) if x]
    if not candidates:
        raise RuntimeError("Failed to discover latest basho_id from SumoDB Banzuke.aspx / Results.aspx")
    latest_basho = max(candidates)
    latest_label = bz_label if latest_basho == bz_basho else res_label
    return latest_basho, latest_label, (res_day if res_basho == latest_basho else 0), (has_playoff_opt if res_basho == latest_basho else False), (res_html if res_basho == latest_basho else None)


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

    # Previous basho rank map for rank_movement / rank_delta calculation
    prev_row = conn.execute("SELECT MAX(basho_id) FROM banzuke WHERE basho_id < ?", (basho_id,)).fetchone()
    prev_bid = prev_row[0] if prev_row else None
    prev_rv: Dict[int, int] = {}
    if prev_bid:
        for r in conn.execute("SELECT rikishi_id, rank_value FROM banzuke WHERE basho_id = ? AND rank_value IS NOT NULL", (prev_bid,)).fetchall():
            prev_rv[int(r[0])] = int(r[1])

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
        p_rv = prev_rv.get(rid)
        if p_rv is None:
            mv, delta = "new", None
        elif rv < p_rv:
            mv, delta = "up", p_rv - rv
        elif rv > p_rv:
            mv, delta = "down", rv - p_rv
        else:
            mv, delta = "same", 0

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
                award_marks=excluded.award_marks,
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
                    current_rank = ?,
                    heya_id = COALESCE(?, heya_id),
                    heya_name = COALESCE(?, heya_name),
                    height_cm = COALESCE(?, height_cm),
                    weight_kg = COALESCE(?, weight_kg),
                    is_retired = CASE WHEN ? = 1 THEN 1 ELSE 0 END
                WHERE id = ?
                """,
                (e["full_rank_name"], new_heya_id, new_heya, e["height_cm"], e["weight_kg"], e["is_retired_at_basho"], rid),
            )
            if e["is_new_highest_rank"]:
                clean_hr = re.sub(r"^[東西張出]+", "", e.get("rank_name") or e["full_rank_name"]).strip()
                conn.execute("UPDATE rikishi SET highest_rank_sumodb = ? WHERE id = ?", (clean_hr or e["full_rank_name"], rid))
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
            conn.execute(
                """
                INSERT INTO rikishi_shikona_history (rikishi_id, basho_id, shikona_jp, shikona_kana, old_shikona_jp)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT(rikishi_id, basho_id) DO UPDATE SET
                    shikona_jp=excluded.shikona_jp, shikona_kana=COALESCE(excluded.shikona_kana, rikishi_shikona_history.shikona_kana),
                    old_shikona_jp=COALESCE(excluded.old_shikona_jp, rikishi_shikona_history.old_shikona_jp)
                """,
                (rid, basho_id, km["new_shikona"], km["kana"], km["old_shikona"]),
            )
            if is_latest_basho:
                conn.execute(
                    """
                    UPDATE rikishi SET
                        shikona = ?,
                        shikona_search = ?,
                        shikona_kana = COALESCE(?, shikona_kana)
                    WHERE id = ?
                    """,
                    (km["new_shikona"], normalize_search_text(km["new_shikona"]), km["kana"], rid),
                )
                conn.execute(
                    "UPDATE banzuke SET shikona = ? WHERE basho_id = ? AND rikishi_id = ?",
                    (km["new_shikona"], basho_id, rid),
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
            conn.execute("UPDATE rikishi SET is_retired = 1, intai_basho = COALESCE(intai_basho, ?) WHERE id = ?", (basho_id, rid))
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
                kim_txt = {"浴せ倒し": "浴びせ倒し", "たすき反り": "襷反り"}.get(kim_raw, kim_raw) if kim_raw else None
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


def update_yusho_and_sansho_for_basho(
    conn: sqlite3.Connection,
    target_basho_ids: Set[str],
    sdb_to_rid: Dict[int, int],
) -> Tuple[int, int]:
    """Fetch Yusho.aspx & Sansho.aspx and upsert rows for target basho(s)."""
    y_count = 0
    s_count = 0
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
                blabel = strip_tags(tds[0][1])
                conn.execute("DELETE FROM all_time_yusho WHERE basho_id = ?", (bid,))
                expanded: List[Tuple[str, str]] = []
                for attrs, body, cs in tds[1:]:
                    expanded.append((attrs, body))
                    for _ in range(cs - 1):
                        expanded.append(("", ""))
                for div_idx in range(6):
                    cw, cr = div_idx * 2, div_idx * 2 + 1
                    if cw >= len(expanded):
                        break
                    win_html = expanded[cw][1]
                    rec_html = expanded[cr][1] if cr < len(expanded) else ""
                    if not strip_tags(win_html):
                        continue
                    div_code = div_idx + 1
                    div_name = DIVISION_CODE_TO_NAME[div_code]
                    rec_txt = strip_tags(rec_html) or None
                    has_po = 1 if "d=16" in rec_html else 0
                    parts = re.split(r"<br\s*/?>", win_html, flags=re.I)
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
                        y_count += 1
    except Exception as e:
        print(f"[CloudUpdate] Warning: Yusho fetch skipped: {e}", flush=True)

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
                        s_count += 1
    except Exception as e:
        print(f"[CloudUpdate] Warning: Sansho fetch skipped: {e}", flush=True)

    print(f"[CloudUpdate] Yusho={y_count}, Sansho={s_count}", flush=True)
    return y_count, s_count


def enrich_basho_from_sumo_api(conn: sqlite3.Connection, basho_id: str) -> None:
    """Enrich basho ISO dates & venue_en from sumo-api.com (non-fatal)."""
    try:
        raw = http_get_text(f"{SUMO_API_BASE}/basho/{basho_id}", timeout=15, retries=2)
        obj = json.loads(raw)
        st = (obj.get("startDate") or "")[:10] or None
        en = (obj.get("endDate") or "")[:10] or None
        loc = obj.get("location") or None
        if st or en or loc:
            conn.execute(
                """
                UPDATE basho SET
                    start_date = COALESCE(start_date, ?),
                    end_date = COALESCE(end_date, ?),
                    venue_en = COALESCE(venue_en, ?)
                WHERE basho_id = ?
                """,
                (st, en, loc, basho_id),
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
    latest_basho, latest_label, latest_day, has_po, prefetched_res = discover_latest_state()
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

    print(f"=== CloudUpdate target={target_basho} ({latest_label}) latest_day={latest_day} po={has_po} ===", flush=True)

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
        touched = update_banzuke_and_events(conn, target_basho, latest_label, sdb_to_rid, heya_to_id)
        enrich_basho_from_sumo_api(conn, target_basho)
        _, t_rids = update_torikumi_days(conn, target_basho, latest_day, has_po, prefetched_res, sdb_to_rid, heya_to_id)
        touched.update(t_rids)
        update_yusho_and_sansho_for_basho(conn, {target_basho}, sdb_to_rid)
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
