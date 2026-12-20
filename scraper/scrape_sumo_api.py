"""Phase 5A: Scrape sumo-api.com full rikishi master (9,136+ wrestlers, measurements,
shikona history, English names) and 1958..2026 basho metadata (venue_en, ISO dates).

Pure Python 3 stdlib. Resumable via disk .json.gz cache and phase5_scan_state.
"""
from __future__ import annotations

import argparse
import concurrent.futures
import json
import sqlite3
import sys
import time
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

sys.path.insert(0, str(Path(__file__).resolve().parent))
from db import get_connection, now_iso, set_meta
from http_client import PoliteClient
from jp_utils import clean_text, normalize_search_text

API_BASE = "https://sumo-api.com/api"


def kana_to_romaji(kana: str) -> str:
    """Convert hiragana kimarite reading to standard sumo romaji (lowercase, no spaces)."""
    digraphs = {
        "きゃ": "kya", "きゅ": "kyu", "きょ": "kyo",
        "しゃ": "sha", "しゅ": "shu", "しょ": "sho",
        "ちゃ": "cha", "ちゅ": "chu", "ちょ": "cho",
        "にゃ": "nya", "にゅ": "nyu", "にょ": "nyo",
        "ひゃ": "hya", "ひゅ": "hyu", "ひょ": "hyo",
        "みゃ": "mya", "みゅ": "myu", "みょ": "myo",
        "りゃ": "rya", "りゅ": "ryu", "りょ": "ryo",
        "ぎゃ": "gya", "ぎゅ": "gyu", "ぎょ": "gyo",
        "じゃ": "ja",  "じゅ": "ju",  "じょ": "jo",
        "びゃ": "bya", "びゅ": "byu", "びょ": "byo",
        "ぴゃ": "pya", "ぴゅ": "pyu", "ぴょ": "pyo",
    }
    singles = {
        "あ": "a", "い": "i", "う": "u", "え": "e", "お": "o",
        "か": "ka", "き": "ki", "く": "ku", "け": "ke", "こ": "ko",
        "さ": "sa", "し": "shi", "す": "su", "せ": "se", "そ": "so",
        "た": "ta", "ち": "chi", "つ": "tsu", "て": "te", "と": "to",
        "な": "na", "に": "ni", "ぬ": "nu", "ね": "ne", "の": "no",
        "は": "ha", "ひ": "hi", "ふ": "fu", "へ": "he", "ほ": "ho",
        "ま": "ma", "み": "mi", "む": "mu", "め": "me", "も": "mo",
        "や": "ya", "ゆ": "yu", "よ": "yo",
        "ら": "ra", "り": "ri", "る": "ru", "れ": "re", "ろ": "ro",
        "わ": "wa", "を": "wo", "ん": "n",
        "が": "ga", "ぎ": "gi", "ぐ": "gu", "げ": "ge", "ご": "go",
        "ざ": "za", "じ": "ji", "ず": "zu", "ぜ": "ze", "ぞ": "zo",
        "だ": "da", "ぢ": "ji", "づ": "zu", "で": "de", "ど": "do",
        "ば": "ba", "び": "bi", "ぶ": "bu", "べ": "be", "ぼ": "bo",
        "ぱ": "pa", "ぴ": "pi", "ぷ": "pu", "ぺ": "pe", "ぽ": "po",
    }
    s = clean_text(kana).replace(" ", "")
    out: List[str] = []
    i = 0
    while i < len(s):
        if s[i] == "っ" and i + 1 < len(s):
            nxt = digraphs.get(s[i + 1 : i + 3]) or singles.get(s[i + 1], "")
            if nxt:
                out.append("t" if nxt.startswith("ch") else nxt[0])
            i += 1
            continue
        if i + 1 < len(s) and s[i : i + 2] in digraphs:
            out.append(digraphs[s[i : i + 2]])
            i += 2
            continue
        if s[i] in singles:
            out.append(singles[s[i]])
        i += 1
    return "".join(out)


def populate_kimarite_romaji(conn: sqlite3.Connection) -> None:
    rows = conn.execute("SELECT sekitorikun_idx, name, kana FROM kimarite").fetchall()
    # Special sumo-api overrides where romaji omits long vowels or differs slightly
    overrides = {
        "不戦勝": "fusen",
        "踏み出し": "fumidashi",
        "つきひざ": "tsukihiza",
        "つき手": "tsukite",
        "腰砕け": "koshikudake",
        "勇み足": "isamiashi",
        "反則": "hansoku",
    }
    for r in rows:
        rom = overrides.get(r["name"], kana_to_romaji(r["kana"]))
        conn.execute(
            "UPDATE kimarite SET romaji = ? WHERE sekitorikun_idx = ?",
            (rom, r["sekitorikun_idx"]),
        )
    conn.commit()


def fetch_all_rikishis(client: PoliteClient) -> List[Dict[str, Any]]:
    all_records: List[Dict[str, Any]] = []
    skip = 0
    limit = 1000
    total = None
    page = 0
    while True:
        url = (
            f"{API_BASE}/rikishis?intai=true&measurements=true"
            f"&ranks=true&shikonas=true&limit={limit}&skip={skip}"
        )
        cache_rel = f"sumo_api/rikishis_skip_{skip}.json.gz"
        status, body = client.fetch_html(url, cache_rel_path=cache_rel, global_pacing=True)
        if status != 200 or not body:
            raise RuntimeError(f"Failed to fetch rikishis page skip={skip}: HTTP {status}")
        data = json.loads(body)
        if total is None:
            total = int(data.get("total", 0))
            print(f"[sumo-api] Total rikishi reported: {total}", flush=True)
        recs = data.get("records") or []
        if not recs:
            break
        all_records.extend(recs)
        page += 1
        print(f"  page {page}: skip={skip}, got={len(recs)}, cumulative={len(all_records)}/{total}", flush=True)
        skip += len(recs)
        if total and skip >= total:
            break
    return all_records


def _iso_date_only(val: Optional[str]) -> Optional[str]:
    if not val:
        return None
    s = str(val).strip()
    if len(s) >= 10 and s[4] == "-" and s[7] == "-":
        if s.startswith("0001-01-01"):
            return None
        return s[:10]
    return None


def _clean_basho_id(val: Optional[str]) -> Optional[str]:
    if not val:
        return None
    s = str(val).strip()
    if len(s) == 6 and s.isdigit() and s != "000000":
        return s
    return None


def _first_token_norm(shikona: Optional[str]) -> str:
    if not shikona:
        return ""
    s = clean_text(shikona)
    tok = s.split(" ")[0] if s else ""
    return normalize_search_text(tok)


def merge_rikishis(conn: sqlite3.Connection, records: List[Dict[str, Any]]) -> Dict[str, int]:
    ts = now_iso()
    # Preload lookup indexes for existing official rikishi
    existing_rows = conn.execute(
        """
        SELECT id, nsk_id, sumo_api_id, sumodb_id, data_source, shikona, shikona_search,
               birth_date, debut_basho, intai_basho, is_retired
        FROM rikishi
        """
    ).fetchall()

    by_nsk: Dict[int, int] = {}
    by_api: Dict[int, int] = {}
    by_sumodb: Dict[int, int] = {}
    by_bd_debut: Dict[Tuple[str, str], List[sqlite3.Row]] = {}

    for r in existing_rows:
        if r["nsk_id"] is not None:
            by_nsk[int(r["nsk_id"])] = int(r["id"])
        if r["sumo_api_id"] is not None:
            by_api[int(r["sumo_api_id"])] = int(r["id"])
        if r["sumodb_id"] is not None:
            by_sumodb[int(r["sumodb_id"])] = int(r["id"])
        if r["birth_date"] and r["debut_basho"]:
            by_bd_debut.setdefault((r["birth_date"], r["debut_basho"]), []).append(r)

    stats = {
        "matched_nsk": 0,
        "matched_sumodb": 0,
        "matched_api": 0,
        "matched_bd_debut": 0,
        "inserted_new": 0,
        "measurements_upserted": 0,
        "shikona_hist_upserted": 0,
    }

    for rec in records:
        api_id = int(rec["id"])
        sumodb_id_raw = rec.get("sumodbId")
        sumodb_id = int(sumodb_id_raw) if (sumodb_id_raw and int(sumodb_id_raw) > 0) else None
        nsk_id_raw = rec.get("nskId")
        nsk_id = int(nsk_id_raw) if (nsk_id_raw and int(nsk_id_raw) > 0) else None

        shikona_en = clean_text(rec.get("shikonaEn") or "") or None
        shikona_jp = clean_text(rec.get("shikonaJp") or "") or None
        heya_en = clean_text(rec.get("heya") or "") or None
        shusshin_en = clean_text(rec.get("shusshin") or "") or None
        current_rank_en = clean_text(rec.get("currentRank") or "") or None
        birth_date = _iso_date_only(rec.get("birthDate"))
        debut_basho = _clean_basho_id(rec.get("debut"))
        intai_basho = _clean_basho_id(rec.get("intai"))
        height = rec.get("height")
        height_cm = float(height) if (height and float(height) > 0) else None
        weight = rec.get("weight")
        weight_kg = float(weight) if (weight and float(weight) > 0) else None

        # Match existing rikishi row
        rikishi_id: Optional[int] = None
        if nsk_id is not None and nsk_id in by_nsk:
            rikishi_id = by_nsk[nsk_id]
            stats["matched_nsk"] += 1
        elif sumodb_id is not None and sumodb_id in by_sumodb:
            rikishi_id = by_sumodb[sumodb_id]
            stats["matched_sumodb"] += 1
        elif api_id in by_api:
            rikishi_id = by_api[api_id]
            stats["matched_api"] += 1
        elif birth_date and debut_basho and (birth_date, debut_basho) in by_bd_debut:
            cands = by_bd_debut[(birth_date, debut_basho)]
            chosen = None
            if len(cands) == 1:
                # Only match if candidate doesn't already have a conflicting sumo_api_id or sumodb_id
                c0 = cands[0]
                if c0["sumo_api_id"] is None and (c0["sumodb_id"] is None or c0["sumodb_id"] == sumodb_id):
                    # Verify shikonaJp if both present
                    if shikona_jp:
                        if _first_token_norm(shikona_jp) == _first_token_norm(c0["shikona"]) or (
                            intai_basho and c0["intai_basho"] == intai_basho
                        ):
                            chosen = c0
                    else:
                        # If intai matches or both lack conflict, accept unique (birth_date, debut_basho)
                        if not intai_basho or not c0["intai_basho"] or c0["intai_basho"] == intai_basho:
                            chosen = c0
            else:
                for c0 in cands:
                    if c0["sumo_api_id"] is not None:
                        continue
                    if shikona_jp and _first_token_norm(shikona_jp) == _first_token_norm(c0["shikona"]):
                        chosen = c0
                        break
            if chosen is not None:
                rikishi_id = int(chosen["id"])
                stats["matched_bd_debut"] += 1

        if rikishi_id is not None:
            # Guard against unique constraint conflict on sumodb_id or sumo_api_id
            if sumodb_id is not None and sumodb_id in by_sumodb and by_sumodb[sumodb_id] != rikishi_id:
                sumodb_id = None
            if api_id in by_api and by_api[api_id] != rikishi_id:
                continue

            conn.execute(
                """
                UPDATE rikishi SET
                    sumo_api_id = COALESCE(sumo_api_id, ?),
                    sumodb_id = COALESCE(sumodb_id, ?),
                    shikona_en = COALESCE(?, shikona_en),
                    heya_en = COALESCE(?, heya_en),
                    shusshin_en = COALESCE(?, shusshin_en),
                    current_rank_en = COALESCE(?, current_rank_en),
                    birth_date = COALESCE(birth_date, ?),
                    debut_basho = COALESCE(debut_basho, ?),
                    intai_basho = COALESCE(intai_basho, ?),
                    height_cm = COALESCE(height_cm, ?),
                    weight_kg = COALESCE(weight_kg, ?),
                    data_source = CASE
                        WHEN data_source = 'official' THEN 'merged_official_api'
                        WHEN data_source = 'banzuke_stub' THEN 'merged_stub_api'
                        ELSE data_source
                    END,
                    updated_at = ?
                WHERE id = ?
                """,
                (
                    api_id, sumodb_id, shikona_en, heya_en, shusshin_en, current_rank_en,
                    birth_date, debut_basho, intai_basho, height_cm, weight_kg,
                    ts, rikishi_id,
                ),
            )
            by_api[api_id] = rikishi_id
            if sumodb_id is not None:
                by_sumodb[sumodb_id] = rikishi_id
        else:
            # Insert new historical/non-official rikishi
            display_shikona = shikona_jp or shikona_en or f"sumo_api_{api_id}"
            search_key = normalize_search_text(shikona_jp) if shikona_jp else None
            is_retired = 1 if (intai_basho or not current_rank_en) else 0
            # Guard unique nsk_id/sumodb_id
            ins_nsk = nsk_id if (nsk_id is not None and nsk_id not in by_nsk) else None
            ins_sdb = sumodb_id if (sumodb_id is not None and sumodb_id not in by_sumodb) else None
            cur = conn.execute(
                """
                INSERT INTO rikishi (
                    nsk_id, sumo_api_id, sumodb_id, data_source, is_retired,
                    shikona, shikona_search, shikona_en,
                    heya_en, shusshin_en, current_rank_en,
                    birth_date, debut_basho, intai_basho,
                    height_cm, weight_kg, updated_at
                )
                VALUES (?, ?, ?, 'sumo_api', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    ins_nsk, api_id, ins_sdb, is_retired,
                    display_shikona, search_key, shikona_en,
                    heya_en, shusshin_en, current_rank_en,
                    birth_date, debut_basho, intai_basho,
                    height_cm, weight_kg, ts,
                ),
            )
            rikishi_id = int(cur.lastrowid)
            by_api[api_id] = rikishi_id
            if ins_nsk is not None:
                by_nsk[ins_nsk] = rikishi_id
            if ins_sdb is not None:
                by_sumodb[ins_sdb] = rikishi_id
            stats["inserted_new"] += 1

        # Upsert measurementHistory
        for m in rec.get("measurementHistory") or []:
            bid = _clean_basho_id(m.get("bashoId"))
            mh = m.get("height")
            mw = m.get("weight")
            h_val = float(mh) if (mh and float(mh) > 0) else None
            w_val = float(mw) if (mw and float(mw) > 0) else None
            if bid and (h_val is not None or w_val is not None):
                conn.execute(
                    """
                    INSERT INTO rikishi_measurements (rikishi_id, basho_id, height_cm, weight_kg, data_source)
                    VALUES (?, ?, ?, ?, 'sumo_api')
                    ON CONFLICT(rikishi_id, basho_id) DO UPDATE SET
                        height_cm = COALESCE(rikishi_measurements.height_cm, excluded.height_cm),
                        weight_kg = COALESCE(rikishi_measurements.weight_kg, excluded.weight_kg)
                    """,
                    (rikishi_id, bid, h_val, w_val),
                )
                stats["measurements_upserted"] += 1

        # Upsert shikonaHistory
        for sh in rec.get("shikonaHistory") or []:
            bid = _clean_basho_id(sh.get("bashoId"))
            sjp = clean_text(sh.get("shikonaJp") or "") or None
            sen = clean_text(sh.get("shikonaEn") or "") or None
            if bid and (sjp or sen):
                conn.execute(
                    """
                    INSERT INTO rikishi_shikona_history (
                        rikishi_id, basho_id, shikona_jp, shikona_en, data_source
                    )
                    VALUES (?, ?, ?, ?, 'sumo_api')
                    ON CONFLICT(rikishi_id, basho_id) DO UPDATE SET
                        shikona_jp = COALESCE(rikishi_shikona_history.shikona_jp, excluded.shikona_jp),
                        shikona_en = COALESCE(excluded.shikona_en, rikishi_shikona_history.shikona_en)
                    """,
                    (rikishi_id, bid, sjp, sen),
                )
                stats["shikona_hist_upserted"] += 1

    conn.commit()
    return stats


def fetch_basho_metadata(client: PoliteClient, conn: sqlite3.Connection, workers: int = 4) -> Dict[str, int]:
    """Fetch /api/basho/{YYYYMM} for 195801..202611 to enrich basho with venue_en and ISO dates."""
    basho_ids: List[str] = []
    for yr in range(1958, 2027):
        for mo in (1, 3, 5, 7, 9, 11):
            bid = f"{yr}{mo:02d}"
            if bid in ("201103", "202005"):
                continue
            basho_ids.append(bid)

    done = {
        r[0]
        for r in conn.execute(
            "SELECT task_key FROM phase5_scan_state WHERE task_key LIKE 'api_basho:%' AND status='done'"
        ).fetchall()
    }
    todo = [b for b in basho_ids if f"api_basho:{b}" not in done]
    print(f"[sumo-api] Basho metadata: total={len(basho_ids)}, already_done={len(done)}, todo={len(todo)}", flush=True)

    def _fetch_one(bid: str) -> Tuple[str, Optional[Dict[str, Any]], Optional[str]]:
        try:
            url = f"{API_BASE}/basho/{bid}"
            status, body = client.fetch_html(url, cache_rel_path=f"sumo_api/basho/{bid}.json.gz")
            if status != 200 or not body:
                return bid, None, f"http_{status}"
            data = json.loads(body)
            return bid, data, None
        except Exception as e:
            return bid, None, str(e)

    ts = now_iso()
    updated = 0
    inserted = 0
    empty = 0
    errors = 0

    with concurrent.futures.ThreadPoolExecutor(max_workers=workers) as ex:
        futs = [ex.submit(_fetch_one, bid) for bid in todo]
        for idx, fut in enumerate(concurrent.futures.as_completed(futs), 1):
            bid, data, err = fut.result()
            if err:
                errors += 1
                conn.execute(
                    """
                    INSERT INTO phase5_scan_state(task_key, status, item_count, note, updated_at)
                    VALUES (?, 'error', 0, ?, ?)
                    ON CONFLICT(task_key) DO UPDATE SET status='error', note=excluded.note, updated_at=excluded.updated_at
                    """,
                    (f"api_basho:{bid}", err[:200], ts),
                )
                continue
            loc = clean_text((data or {}).get("location") or "") or None
            sd = _iso_date_only((data or {}).get("startDate"))
            ed = _iso_date_only((data or {}).get("endDate"))
            if not loc and not sd and not ed:
                empty += 1
            else:
                exists = conn.execute("SELECT 1 FROM basho WHERE basho_id = ?", (bid,)).fetchone()
                if exists:
                    conn.execute(
                        """
                        UPDATE basho SET
                            venue_en = COALESCE(?, venue_en),
                            start_date = COALESCE(start_date, ?),
                            end_date = COALESCE(end_date, ?),
                            updated_at = ?
                        WHERE basho_id = ?
                        """,
                        (loc, sd, ed, ts, bid),
                    )
                    updated += 1
                else:
                    yr, mo = int(bid[:4]), int(bid[4:])
                    conn.execute(
                        """
                        INSERT INTO basho (
                            basho_id, year, month, name_jp, data_source,
                            venue_en, start_date, end_date, updated_at
                        )
                        VALUES (?, ?, ?, ?, 'sumo_api', ?, ?, ?, ?)
                        """,
                        (bid, yr, mo, f"{yr}年{mo}月場所", loc, sd, ed, ts),
                    )
                    inserted += 1
            conn.execute(
                """
                INSERT INTO phase5_scan_state(task_key, status, item_count, note, updated_at)
                VALUES (?, 'done', 1, ?, ?)
                ON CONFLICT(task_key) DO UPDATE SET status='done', note=excluded.note, updated_at=excluded.updated_at
                """,
                (f"api_basho:{bid}", loc or "empty", ts),
            )
            if idx % 50 == 0:
                conn.commit()
                print(f"  basho progress: {idx}/{len(todo)} (updated={updated}, inserted={inserted}, empty={empty}, err={errors})", flush=True)

    conn.commit()
    return {"updated": updated, "inserted": inserted, "empty": empty, "errors": errors}


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--db", default="data/sumo.db")
    ap.add_argument("--raw-dir", default="data/raw_html")
    ap.add_argument("--images-dir", default="data/images")
    ap.add_argument("--delay", type=float, default=0.15)
    ap.add_argument("--workers", type=int, default=4)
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

    print("=== Step 5A.1: Populating kimarite.romaji ===", flush=True)
    populate_kimarite_romaji(conn)

    print("=== Step 5A.2: Fetching all sumo-api.com rikishi ===", flush=True)
    records = fetch_all_rikishis(client)
    r_stats = merge_rikishis(conn, records)
    print(f"[sumo-api] Rikishi merge complete: {r_stats}", flush=True)

    print("=== Step 5A.3: Fetching 1958..2026 basho metadata ===", flush=True)
    b_stats = fetch_basho_metadata(client, conn, workers=args.workers)
    print(f"[sumo-api] Basho metadata complete: {b_stats}", flush=True)

    set_meta(conn, "phase5a_sumo_api_completed_at", now_iso())
    conn.commit()
    print(f"[sumo-api] ALL DONE in {time.time() - t0:.1f}s | HTTP stats: {client.stats}", flush=True)


if __name__ == "__main__":
    main()
