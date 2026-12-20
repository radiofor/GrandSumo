"""Phase 5 Comprehensive 3-Source Verification & Offline Query Audit."""
from __future__ import annotations

import json
import sqlite3
import sys
import time
from collections import Counter
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from db import get_connection


def main() -> None:
    db_path = Path("data/sumo.db")
    data_dir = Path("data")
    conn = get_connection(db_path)

    print("=" * 72)
    print("PHASE 5: 3-SOURCE UNIFIED DATABASE VERIFICATION AUDIT")
    print("=" * 72)

    # 1. Table row counts
    tables = [
        "heya", "heya_staff", "heya_rikishi_roster",
        "rikishi", "rikishi_questionnaire", "rikishi_hoshitori", "rikishi_related",
        "rikishi_measurements", "rikishi_shikona_history",
        "basho", "basho_awards", "prefectures",
        "banzuke", "torikumi",
        "basho_kaimei", "basho_shindeshi", "basho_intai",
        "all_time_yusho", "all_time_sansho",
        "kimarite", "kimarite_top_rikishi", "kimarite_rare_winners",
        "rekidai_yokozuna_ozeki",
    ]
    print("\n[1] Table Row Counts:")
    for t in tables:
        cnt = conn.execute(f"SELECT COUNT(*) FROM {t}").fetchone()[0]
        print(f"  {t:<28s}: {cnt:>10,d}")

    # 2. Rikishi 3-source identity & enrichment coverage
    print("\n[2] Rikishi 3-Source Identity & Enrichment:")
    r_tot = conn.execute("SELECT COUNT(*) FROM rikishi").fetchone()[0]
    r_nsk = conn.execute("SELECT COUNT(*) FROM rikishi WHERE nsk_id IS NOT NULL").fetchone()[0]
    r_sdb = conn.execute("SELECT COUNT(*) FROM rikishi WHERE sumodb_id IS NOT NULL").fetchone()[0]
    r_api = conn.execute("SELECT COUNT(*) FROM rikishi WHERE sumo_api_id IS NOT NULL").fetchone()[0]
    r_all3 = conn.execute(
        "SELECT COUNT(*) FROM rikishi WHERE nsk_id IS NOT NULL AND sumodb_id IS NOT NULL AND sumo_api_id IS NOT NULL"
    ).fetchone()[0]
    r_nsk_sdb = conn.execute(
        "SELECT COUNT(*) FROM rikishi WHERE nsk_id IS NOT NULL AND sumodb_id IS NOT NULL"
    ).fetchone()[0]
    r_2013_tot = conn.execute(
        "SELECT COUNT(DISTINCT rikishi_id) FROM banzuke WHERE basho_id >= '201301' AND division_code <= 6"
    ).fetchone()[0]
    r_2013_sdb = conn.execute(
        "SELECT COUNT(DISTINCT b.rikishi_id) FROM banzuke b JOIN rikishi r ON r.id=b.rikishi_id "
        "WHERE b.basho_id >= '201301' AND b.division_code <= 6 AND r.sumodb_id IS NOT NULL"
    ).fetchone()[0]
    print(f"  Total rikishi               : {r_tot:,d}")
    print(f"  With nsk_id (Official)      : {r_nsk:,d}")
    print(f"  With sumodb_id (SumoDB)     : {r_sdb:,d}")
    print(f"  With sumo_api_id (API)      : {r_api:,d}")
    print(f"  Official + SumoDB linked    : {r_nsk_sdb:,d} / {r_nsk:,d} ({100*r_nsk_sdb/max(1,r_nsk):.2f}%)")
    print(f"  All 3 sources linked        : {r_all3:,d}")
    print(f"  2013-2026 Banzuke -> SumoDB : {r_2013_sdb:,d} / {r_2013_tot:,d} ({100*r_2013_sdb/max(1,r_2013_tot):.2f}%)")

    for col in [
        "shikona_en", "university", "real_name_sumodb", "shikona_history_sumodb",
        "toshiyori_history", "sumodb_career_breakdown_json", "jun_yusho_makuuchi",
        "sumodb_photo_local_path", "tegata_local_path", "sumodb_scraped_at",
    ]:
        c = conn.execute(f"SELECT COUNT(*) FROM rikishi WHERE {col} IS NOT NULL").fetchone()[0]
        print(f"  rikishi.{col:<28s}: {c:>6,d}")

    # Check the 3 deleted-profile stubs
    print("\n  Deleted-profile Official stubs backfill check (3968, 4069, 4157):")
    for r in conn.execute(
        "SELECT id, nsk_id, sumodb_id, sumo_api_id, shikona, shikona_en, heya_name, birth_date, debut_basho, intai_basho, highest_rank "
        "FROM rikishi WHERE nsk_id IN (3968, 4069, 4157) ORDER BY nsk_id"
    ).fetchall():
        print("   ", dict(r))

    # Check ASCII-only shikona left in modern post-1958 banzuke
    ascii_modern = conn.execute(
        """
        SELECT COUNT(*) FROM rikishi r
        WHERE r.id IN (SELECT DISTINCT rikishi_id FROM banzuke WHERE basho_id >= '195801')
          AND r.shikona GLOB '[A-Za-z ]*'
        """
    ).fetchone()[0]
    print(f"  Post-1958 banzuke rikishi with ASCII-only shikona: {ascii_modern}")

    # Check sumodb_extra_fields_json keys
    extra_keys = Counter()
    for (ej,) in conn.execute(
        "SELECT sumodb_extra_fields_json FROM rikishi WHERE sumodb_extra_fields_json IS NOT NULL"
    ).fetchall():
        for k in json.loads(ej).keys():
            extra_keys[k] += 1
    print(f"  sumodb_extra_fields_json keys: {dict(extra_keys.most_common(15))}")

    # 3. Rekidai Yokozuna & Ozeki linkage
    rek_tot = conn.execute("SELECT COUNT(*) FROM rekidai_yokozuna_ozeki").fetchone()[0]
    rek_sdb = conn.execute("SELECT COUNT(*) FROM rekidai_yokozuna_ozeki WHERE sumodb_id IS NOT NULL").fetchone()[0]
    rek_rid = conn.execute("SELECT COUNT(*) FROM rekidai_yokozuna_ozeki WHERE linked_rikishi_id IS NOT NULL").fetchone()[0]
    print(f"\n[3] Rekidai Yokozuna/Ozeki linked: rikishi_id={rek_rid}/{rek_tot}, sumodb_id={rek_sdb}/{rek_tot}")

    # 4. Basho & Banzuke coverage
    print("\n[4] Basho & Banzuke:")
    b_min, b_max, b_cnt, b_vjp, b_ven, b_sd = conn.execute(
        "SELECT MIN(basho_id), MAX(basho_id), COUNT(*), COUNT(venue_jp), COUNT(venue_en), COUNT(start_date) FROM basho"
    ).fetchone()
    print(f"  Basho range={b_min}..{b_max}, count={b_cnt}, venue_jp={b_vjp}, venue_en={b_ven}, start_date={b_sd}")
    bz_divs = conn.execute(
        "SELECT division_code, division_name, COUNT(*) FROM banzuke GROUP BY division_code, division_name ORDER BY division_code"
    ).fetchall()
    for r in bz_divs:
        print(f"  banzuke div {r[0]} ({r[1]}): {r[2]:,d}")
    bz_src = conn.execute("SELECT data_source, COUNT(*) FROM banzuke GROUP BY data_source").fetchall()
    print(f"  banzuke by data_source: {[tuple(r) for r in bz_src]}")
    bz_flags = conn.execute(
        "SELECT SUM(is_new_highest_rank), SUM(is_division_debut), SUM(is_retired_at_basho), "
        "COUNT(award_marks), COUNT(rank_delta) FROM banzuke"
    ).fetchone()
    print(f"  banzuke flags: new_high={bz_flags[0]:,d}, debut={bz_flags[1]:,d}, retired={bz_flags[2]:,d}, awards={bz_flags[3]:,d}, rank_delta={bz_flags[4]:,d}")

    # 5. Torikumi coverage
    print("\n[5] Torikumi (1958..2026):")
    t_min, t_max, t_cnt, t_erid, t_wrid, t_kim, t_po, t_fs, t_yt, t_dt = conn.execute(
        "SELECT MIN(basho_id), MAX(basho_id), COUNT(*), COUNT(east_rikishi_id), COUNT(west_rikishi_id), "
        "COUNT(kimarite_id), SUM(is_playoff), SUM(is_fusensho), COUNT(youtube_url), COUNT(bout_date) FROM torikumi"
    ).fetchone()
    print(f"  Range={t_min}..{t_max}, total={t_cnt:,d}")
    print(f"  east_rikishi_id={t_erid:,d} ({100*t_erid/max(1,t_cnt):.2f}%), west_rikishi_id={t_wrid:,d} ({100*t_wrid/max(1,t_cnt):.2f}%)")
    print(f"  kimarite_id={t_kim:,d} ({100*t_kim/max(1,t_cnt):.2f}%), playoffs={t_po:,d}, fusensho={t_fs:,d}, youtube={t_yt:,d}, bout_date={t_dt:,d}")
    t_src = conn.execute("SELECT data_source, COUNT(*) FROM torikumi GROUP BY data_source").fetchall()
    print(f"  torikumi by data_source: {[tuple(r) for r in t_src]}")
    unmapped_k = conn.execute(
        "SELECT kimarite_name, COUNT(*) AS c FROM torikumi WHERE kimarite_id IS NULL AND kimarite_name IS NOT NULL GROUP BY kimarite_name ORDER BY c DESC LIMIT 20"
    ).fetchall()
    print(f"  Unmapped kimarite_name top 20: {[tuple(r) for r in unmapped_k]}")

    # 6. Media files verification on disk
    print("\n[6] SumoDB Local Images Verification:")
    for col in ("sumodb_photo_local_path", "tegata_local_path"):
        paths = [r[0] for r in conn.execute(f"SELECT {col} FROM rikishi WHERE {col} IS NOT NULL").fetchall()]
        ok_f = sum(1 for p in paths if (data_dir / p).exists() and (data_dir / p).stat().st_size > 0)
        print(f"  {col}: {ok_f}/{len(paths)} verified on disk")

    # 7. Phase 5 scan state error check
    errs = conn.execute(
        "SELECT status, COUNT(*) FROM phase5_scan_state GROUP BY status"
    ).fetchall()
    print(f"\n[7] phase5_scan_state summary: {[tuple(r) for r in errs]}")
    err_samples = conn.execute(
        "SELECT task_key, note FROM phase5_scan_state WHERE status='error' LIMIT 10"
    ).fetchall()
    if err_samples:
        print(f"  Error samples: {[tuple(r) for r in err_samples]}")

    # 8. Live Offline Query Verification (SumoDB app parity!)
    print("\n[8] Offline App Query Parity Tests:")
    # 8a. 3-source unified profile check: Onosato & Hakuho
    for name in ("大の里", "白鵬"):
        r = conn.execute(
            """
            SELECT id, nsk_id, sumodb_id, sumo_api_id, shikona, shikona_en, university,
                   real_name, real_name_sumodb, toshiyori_history, jun_yusho_makuuchi,
                   photo_local_path, sumodb_photo_local_path, tegata_local_path,
                   (SELECT COUNT(*) FROM banzuke WHERE rikishi_id = rikishi.id) AS bz_cnt,
                   (SELECT COUNT(*) FROM torikumi WHERE east_rikishi_id = rikishi.id OR west_rikishi_id = rikishi.id) AS tk_cnt,
                   (SELECT COUNT(*) FROM rikishi_measurements WHERE rikishi_id = rikishi.id) AS meas_cnt
            FROM rikishi WHERE shikona LIKE ? ORDER BY nsk_id DESC LIMIT 1
            """,
            (f"{name}%",),
        ).fetchone()
        print(f"  Profile [{name}]:", dict(r) if r else None)

    # 8b. Offline Daily Yusho Race (優勝争い) for 202611 Day 15 & 200001 Day 15
    for bid in ("202611", "200001"):
        t0 = time.time()
        race = conn.execute(
            """
            SELECT b.rikishi_id, b.rank_short_jp, b.side, b.shikona,
                   SUM(CASE WHEN t.winner_rikishi_id = b.rikishi_id THEN 1 ELSE 0 END) AS w,
                   SUM(CASE WHEN t.winner_rikishi_id IS NOT NULL AND t.winner_rikishi_id != b.rikishi_id THEN 1 ELSE 0 END) AS l
            FROM banzuke b
            JOIN torikumi t ON t.basho_id = b.basho_id AND t.is_playoff = 0 AND t.day <= 15
                AND (t.east_rikishi_id = b.rikishi_id OR t.west_rikishi_id = b.rikishi_id)
            WHERE b.basho_id = ? AND b.division_code = 1
            GROUP BY b.rikishi_id
            ORDER BY w DESC, l ASC, b.rank_value ASC
            LIMIT 5
            """,
            (bid,),
        ).fetchall()
        ms = (time.time() - t0) * 1000
        race_fmt = [(r["rank_short_jp"], r["shikona"], f"{r['w']}-{r['l']}") for r in race]
        print(f"  Yusho Race {bid} Makuuchi Day 15 ({ms:.1f}ms): {race_fmt}")

    # 9. Disk sizes
    db_mb = db_path.stat().st_size / (1024 * 1024)
    img_files = list((data_dir / "images").rglob("*"))
    img_cnt = sum(1 for p in img_files if p.is_file())
    img_mb = sum(p.stat().st_size for p in img_files if p.is_file()) / (1024 * 1024)
    raw_files = list((data_dir / "raw_html").rglob("*"))
    raw_cnt = sum(1 for p in raw_files if p.is_file())
    raw_mb = sum(p.stat().st_size for p in raw_files if p.is_file()) / (1024 * 1024)
    print(f"\n[9] Disk Inventory:")
    print(f"  data/sumo.db   : {db_mb:.2f} MB")
    print(f"  data/images/   : {img_cnt:,d} files, {img_mb:.2f} MB")
    print(f"  data/raw_html/ : {raw_cnt:,d} files, {raw_mb:.2f} MB")
    print("=" * 72)


if __name__ == "__main__":
    main()
