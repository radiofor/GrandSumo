"""Verification & completeness audit for Phase 2 (Rikishi + Links + Portraits + Staff Auto-Link)."""
from __future__ import annotations

import json
import sqlite3
from pathlib import Path

PROJECT_ROOT = Path(__file__).resolve().parent.parent
DATA_DIR = PROJECT_ROOT / "data"
DB_PATH = DATA_DIR / "sumo.db"


def main() -> None:
    conn = sqlite3.connect(str(DB_PATH))
    conn.row_factory = sqlite3.Row

    print("=== 1. TABLE COUNTS ===")
    for tbl in [
        "rikishi",
        "rikishi_questionnaire",
        "rikishi_hoshitori",
        "rikishi_related",
        "rikishi_scan_state",
    ]:
        cnt = conn.execute(f"SELECT COUNT(*) FROM {tbl}").fetchone()[0]
        print(f"  {tbl:24s}: {cnt}")

    print("\n=== 2. SCAN STATE BREAKDOWN ===")
    for r in conn.execute("SELECT status, COUNT(*) AS cnt FROM rikishi_scan_state GROUP BY status"):
        print(" ", dict(r))

    print("\n=== 3. RIKISHI ACTIVE vs RETIRED & FIELD COMPLETENESS ===")
    for r in conn.execute(
        """
        SELECT is_retired,
               COUNT(*) AS total,
               SUM(CASE WHEN heya_id IS NOT NULL THEN 1 ELSE 0 END) AS has_heya_fk,
               SUM(CASE WHEN heya_url IS NOT NULL THEN 1 ELSE 0 END) AS has_heya_url,
               SUM(CASE WHEN real_name IS NOT NULL THEN 1 ELSE 0 END) AS has_real_name,
               SUM(CASE WHEN birth_date IS NOT NULL THEN 1 ELSE 0 END) AS has_iso_birth,
               SUM(CASE WHEN debut_basho IS NOT NULL THEN 1 ELSE 0 END) AS has_debut,
               SUM(CASE WHEN photo_url IS NOT NULL THEN 1 ELSE 0 END) AS has_photo_url,
               SUM(CASE WHEN photo_local_path IS NOT NULL THEN 1 ELSE 0 END) AS has_photo_file,
               SUM(CASE WHEN career_wins IS NOT NULL THEN 1 ELSE 0 END) AS has_career_stats,
               SUM(CASE WHEN kimarite_tendency_json IS NOT NULL THEN 1 ELSE 0 END) AS has_kimarite,
               SUM(CASE WHEN special_pages_json IS NOT NULL THEN 1 ELSE 0 END) AS has_special_pages,
               SUM(CASE WHEN youtube_videos_json IS NOT NULL THEN 1 ELSE 0 END) AS has_youtube,
               SUM(CASE WHEN extra_links_json IS NOT NULL THEN 1 ELSE 0 END) AS has_extra_links,
               SUM(CASE WHEN extra_fields_json IS NOT NULL THEN 1 ELSE 0 END) AS has_extra_fields
        FROM rikishi
        GROUP BY is_retired
        """
    ):
        print(" ", dict(r))

    print("\n=== 4. CHECK ROSTER COVERAGE (Every heya_rikishi_roster nsk_id exists in rikishi?) ===")
    missing_roster = conn.execute(
        """
        SELECT h.heya_id, h.nsk_id, h.shikona, h.division
        FROM heya_rikishi_roster h
        LEFT JOIN rikishi r ON r.nsk_id = h.nsk_id
        WHERE r.nsk_id IS NULL
        """
    ).fetchall()
    print(f"  Missing active roster rikishi: {len(missing_roster)}")
    for r in missing_roster[:10]:
        print("   ", dict(r))

    print("\n=== 5. CHECK UNEXPECTED extra_links_json / extra_fields_json ===")
    ex_links = conn.execute("SELECT nsk_id, shikona, extra_links_json FROM rikishi WHERE extra_links_json IS NOT NULL").fetchall()
    ex_fields = conn.execute("SELECT nsk_id, shikona, extra_fields_json FROM rikishi WHERE extra_fields_json IS NOT NULL").fetchall()
    print(f"  Rows with extra_links_json : {len(ex_links)}")
    for r in ex_links[:10]:
        print(f"    [{r['nsk_id']}] {r['shikona']}: {r['extra_links_json']}")
    print(f"  Rows with extra_fields_json: {len(ex_fields)}")
    for r in ex_fields[:10]:
        print(f"    [{r['nsk_id']}] {r['shikona']}: {r['extra_fields_json']}")

    print("\n=== 6. RELATED LINKS & QUESTIONNAIRE & HOSHITORI SUMMARY ===")
    for r in conn.execute("SELECT relation_type, COUNT(*) AS cnt FROM rikishi_related GROUP BY relation_type"):
        print("  related:", dict(r))
    qa_rikishi = conn.execute("SELECT COUNT(DISTINCT nsk_id) FROM rikishi_questionnaire").fetchone()[0]
    hoshi_rikishi = conn.execute("SELECT COUNT(DISTINCT nsk_id) FROM rikishi_hoshitori").fetchone()[0]
    print(f"  Rikishi with questionnaire: {qa_rikishi}")
    print(f"  Rikishi with hoshitori    : {hoshi_rikishi}")

    print("\n=== 7. HEYA_STAFF <-> RIKISHI AUTO-LINK AUDIT ===")
    for r in conn.execute(
        """
        SELECT role, role_jp, COUNT(*) AS total,
               SUM(CASE WHEN linked_rikishi_nsk_id IS NOT NULL THEN 1 ELSE 0 END) AS linked
        FROM heya_staff
        WHERE role IN ('shisho', 'toshiyori', 'wakamonogashira', 'sewanin')
        GROUP BY role, role_jp
        """
    ):
        print(" ", dict(r))
    unlinked = conn.execute(
        """
        SELECT role_jp, name, former_shikona, real_name, birth_date, debut_basho
        FROM heya_staff
        WHERE role IN ('shisho', 'toshiyori', 'wakamonogashira', 'sewanin')
          AND linked_rikishi_nsk_id IS NULL
        """
    ).fetchall()
    if unlinked:
        print(f"  Unlinked staff ({len(unlinked)}, sample up to 10):")
        for u in unlinked[:10]:
            print("   ", dict(u))

    print("\n=== 8. VERIFY LOCAL RIKISHI PORTRAITS ===")
    paths = [r[0] for r in conn.execute("SELECT DISTINCT photo_local_path FROM rikishi WHERE photo_local_path IS NOT NULL")]
    missing = [p for p in paths if not (DATA_DIR / p).exists() or (DATA_DIR / p).stat().st_size == 0]
    total_mb = sum((DATA_DIR / p).stat().st_size for p in paths if (DATA_DIR / p).exists()) / 1024 / 1024
    print(f"  Unique rikishi 270x474 portraits: {len(paths)}, missing/empty: {len(missing)}, total size: {total_mb:.2f} MB")

    conn.close()


if __name__ == "__main__":
    main()
