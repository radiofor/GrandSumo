"""Verification & completeness audit for Phase 1 (Heya + Staff + Roster)."""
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
    for tbl in ["heya", "heya_staff", "heya_rikishi_roster"]:
        cnt = conn.execute(f"SELECT COUNT(*) FROM {tbl}").fetchone()[0]
        print(f"  {tbl:22s}: {cnt}")

    print("\n=== 2. HEYA FIELD COMPLETENESS ===")
    for col in ["name", "short_name", "postal_code", "address", "area_group", "official_url"]:
        filled = conn.execute(f"SELECT COUNT(*) FROM heya WHERE {col} IS NOT NULL AND {col} != ''").fetchone()[0]
        print(f"  heya.{col:16s}: {filled}/45")
    heya_extras = conn.execute("SELECT heya_id, name, extra_fields_json FROM heya WHERE extra_fields_json IS NOT NULL").fetchall()
    print(f"  heya unexpected extra_fields rows: {len(heya_extras)}")
    for r in heya_extras[:5]:
        print("   ", dict(r))

    print("\n=== 3. HEYA_STAFF BY ROLE ===")
    rows = conn.execute(
        """
        SELECT role, role_jp,
               COUNT(*) AS total,
               SUM(CASE WHEN official_profile_url IS NOT NULL THEN 1 ELSE 0 END) AS has_profile_url,
               SUM(CASE WHEN photo_local_path IS NOT NULL THEN 1 ELSE 0 END) AS has_photo,
               SUM(CASE WHEN former_rikishi_photo_local_path IS NOT NULL THEN 1 ELSE 0 END) AS has_former_photo,
               SUM(CASE WHEN birth_date IS NOT NULL THEN 1 ELSE 0 END) AS has_iso_birth,
               SUM(CASE WHEN shusshin IS NOT NULL THEN 1 ELSE 0 END) AS has_shusshin,
               SUM(CASE WHEN name_history IS NOT NULL THEN 1 ELSE 0 END) AS has_name_hist,
               SUM(CASE WHEN extra_fields_json IS NOT NULL THEN 1 ELSE 0 END) AS has_extra
        FROM heya_staff
        GROUP BY role, role_jp
        ORDER BY total DESC
        """
    ).fetchall()
    for r in rows:
        print(" ", dict(r))

    print("\n=== 4. CHECK ANY UNEXPECTED extra_fields_json IN heya_staff ===")
    extras = conn.execute(
        "SELECT id, role_jp, name, official_profile_url, extra_fields_json FROM heya_staff WHERE extra_fields_json IS NOT NULL"
    ).fetchall()
    print(f"  Total staff rows with extra_fields_json: {len(extras)}")
    for r in extras[:15]:
        print(f"    [{r['role_jp']}] {r['name']} ({r['official_profile_url']}): {r['extra_fields_json']}")

    print("\n=== 5. HEYA_RIKISHI_ROSTER BY DIVISION ===")
    for r in conn.execute(
        """
        SELECT division, COUNT(*) AS cnt,
               SUM(CASE WHEN hoshitori_url IS NOT NULL THEN 1 ELSE 0 END) AS has_hoshi_link
        FROM heya_rikishi_roster
        GROUP BY division
        ORDER BY cnt DESC
        """
    ).fetchall():
        print(" ", dict(r))

    print("\n=== 6. VERIFY LOCAL IMAGE FILES EXIST ON DISK ===")
    img_paths = set()
    for r in conn.execute("SELECT photo_local_path, former_rikishi_photo_local_path FROM heya_staff").fetchall():
        if r["photo_local_path"]:
            img_paths.add(r["photo_local_path"])
        if r["former_rikishi_photo_local_path"]:
            img_paths.add(r["former_rikishi_photo_local_path"])
    missing = [p for p in img_paths if not (DATA_DIR / p).exists() or (DATA_DIR / p).stat().st_size == 0]
    total_bytes = sum((DATA_DIR / p).stat().st_size for p in img_paths if (DATA_DIR / p).exists())
    print(f"  Unique archived portraits: {len(img_paths)}, missing/empty: {len(missing)}, total size: {total_bytes / 1024 / 1024:.2f} MB")

    print("\n=== 7. SAMPLE FULL RECORDS ===")
    for role in ("shisho", "toshiyori", "wakamonogashira", "sewanin", "gyoji", "yobidashi", "tokoyama"):
        sample = conn.execute("SELECT * FROM heya_staff WHERE role = ? LIMIT 1", (role,)).fetchone()
        if sample:
            non_null = {k: sample[k] for k in sample.keys() if sample[k] is not None}
            print(f"\n  Sample [{role}]:")
            print("   ", json.dumps(non_null, ensure_ascii=False))

    conn.close()


if __name__ == "__main__":
    main()
