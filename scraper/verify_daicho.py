"""Verification & completeness audit for Phase 3 (Basho, Awards, Banzuke+Hoshitori, Torikumi)."""
from __future__ import annotations

import json
import sqlite3
from pathlib import Path

PROJECT_ROOT = Path(__file__).resolve().parent.parent
DB_PATH = PROJECT_ROOT / "data" / "sumo.db"


def main() -> None:
    conn = sqlite3.connect(str(DB_PATH))
    conn.row_factory = sqlite3.Row

    print("=== 1. PHASE 3 TABLE COUNTS ===")
    for tbl in ["basho", "basho_awards", "prefectures", "banzuke", "torikumi", "daicho_scan_state"]:
        cnt = conn.execute(f"SELECT COUNT(*) FROM {tbl}").fetchone()[0]
        print(f"  {tbl:22s}: {cnt}")

    print("\n=== 2. BASHO COVERAGE ===")
    r = conn.execute("SELECT MIN(basho_id), MAX(basho_id), MIN(official_basho_id), MAX(official_basho_id), COUNT(*) FROM basho").fetchone()
    print(f"  Range: {r[0]}..{r[1]} (official {r[2]}..{r[3]}), count={r[4]}")

    print("\n=== 3. BANZUKE & HOSHITORI COMPLETENESS BY DIVISION ===")
    for r in conn.execute(
        """
        SELECT division_code, division_name,
               COUNT(*) AS total_rows,
               COUNT(DISTINCT basho_id) AS bashos,
               SUM(CASE WHEN pref_id IS NOT NULL THEN 1 ELSE 0 END) AS has_pref,
               SUM(CASE WHEN record_raw IS NOT NULL THEN 1 ELSE 0 END) AS has_hoshi_record,
               SUM(CASE WHEN hoshitori_days_json IS NOT NULL THEN 1 ELSE 0 END) AS has_hoshi_days
        FROM banzuke
        GROUP BY division_code, division_name
        ORDER BY division_code
        """
    ):
        print(" ", dict(r))

    print("\n=== 4. TORIKUMI COMPLETENESS BY DIVISION ===")
    for r in conn.execute(
        """
        SELECT division_code, division_name,
               COUNT(*) AS bouts,
               COUNT(DISTINCT basho_id) AS bashos,
               SUM(is_playoff) AS playoffs,
               SUM(is_fusensho) AS fusenshos,
               SUM(CASE WHEN kimarite_id IS NOT NULL THEN 1 ELSE 0 END) AS has_kimarite_id,
               SUM(CASE WHEN east_nsk_id IS NOT NULL AND west_nsk_id IS NOT NULL THEN 1 ELSE 0 END) AS both_ids,
               SUM(CASE WHEN pdf_url IS NOT NULL THEN 1 ELSE 0 END) AS has_pdf
        FROM torikumi
        GROUP BY division_code, division_name
        ORDER BY division_code
        """
    ):
        print(" ", dict(r))

    print("\n=== 5. BASHO AWARDS SUMMARY ===")
    for r in conn.execute("SELECT award_category, award_name, COUNT(*) AS cnt, SUM(CASE WHEN nsk_id IS NOT NULL THEN 1 ELSE 0 END) AS has_id FROM basho_awards GROUP BY award_category, award_name ORDER BY award_category, cnt DESC"):
        print(" ", dict(r))

    print("\n=== 6. CHECK ANY nsk_id IN banzuke/torikumi MISSING FROM rikishi TABLE ===")
    miss_b = conn.execute(
        "SELECT COUNT(DISTINCT b.nsk_id) FROM banzuke b LEFT JOIN rikishi r ON r.nsk_id=b.nsk_id WHERE r.nsk_id IS NULL"
    ).fetchone()[0]
    miss_t = conn.execute(
        """
        SELECT COUNT(DISTINCT id_val) FROM (
            SELECT east_nsk_id AS id_val FROM torikumi WHERE east_nsk_id IS NOT NULL
            UNION
            SELECT west_nsk_id AS id_val FROM torikumi WHERE west_nsk_id IS NOT NULL
        ) t LEFT JOIN rikishi r ON r.nsk_id=t.id_val WHERE r.nsk_id IS NULL
        """
    ).fetchone()[0]
    print(f"  Distinct nsk_id in banzuke missing from rikishi : {miss_b}")
    print(f"  Distinct nsk_id in torikumi missing from rikishi: {miss_t}")

    print("\n=== 7. SAMPLE PLAYOFF & FUSENSHO & AWARD ===")
    for label, sql in [
        ("Playoff", "SELECT basho_id, division_name, day, east_shikona, west_shikona, winner_side, kimarite_id, kimarite_name FROM torikumi WHERE is_playoff=1 LIMIT 3"),
        ("Fusensho", "SELECT basho_id, division_name, day, east_shikona, east_result_alt, west_shikona, west_result_alt, winner_side, kimarite_name FROM torikumi WHERE is_fusensho=1 LIMIT 3"),
        ("Award", "SELECT basho_id, award_name, rank_name, shikona, nsk_id, record_raw, heya_name FROM basho_awards LIMIT 3"),
    ]:
        print(f"  [{label}]:")
        for r in conn.execute(sql):
            print("   ", dict(r))

    conn.close()


if __name__ == "__main__":
    main()
