"""Audit & completeness verifier for Phase 4A (Kimarite) and Phase 4B (Yokozuna & Ozeki)."""
from __future__ import annotations

import json
import sqlite3
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DATA_DIR = ROOT / "data"
DB_PATH = DATA_DIR / "sumo.db"


def main() -> None:
    conn = sqlite3.connect(str(DB_PATH))
    conn.row_factory = sqlite3.Row

    print("=" * 80)
    print("PHASE 4A AUDIT: KIMARITE ENCYCLOPEDIA")
    print("=" * 80)
    k_rows = conn.execute("SELECT * FROM kimarite ORDER BY sekitorikun_idx").fetchall()
    print(f"Total kimarite rows: {len(k_rows)} (expected 100)")
    by_type = conn.execute(
        "SELECT entry_type, category_jp, COUNT(*) as c FROM kimarite GROUP BY entry_type, category_code ORDER BY category_code"
    ).fetchall()
    for r in by_type:
        print(f"  [{r['entry_type']:8s}] {r['category_jp']}: {r['c']}")

    # Check torikumi.kimarite_id coverage
    unmapped_torikumi = conn.execute(
        """
        SELECT t.kimarite_id, t.kimarite_name, COUNT(*) as cnt
        FROM torikumi t
        LEFT JOIN kimarite k ON k.torikumi_kimarite_id = t.kimarite_id
        WHERE t.kimarite_id IS NOT NULL AND k.sekitorikun_idx IS NULL
        GROUP BY t.kimarite_id, t.kimarite_name
        """
    ).fetchall()
    print(f"Unmapped torikumi.kimarite_id groups: {len(unmapped_torikumi)}")
    for r in unmapped_torikumi:
        print(f"  UNMAPPED: id={r['kimarite_id']} name={r['kimarite_name']} cnt={r['cnt']}")

    # Check missing torikumi_kimarite_id among 0..86
    no_tid = [r for r in k_rows if r["sekitorikun_idx"] <= 86 and r["torikumi_kimarite_id"] is None]
    print(f"Kimarite [0..86] without torikumi_kimarite_id: {len(no_tid)} -> {[(r['sekitorikun_idx'], r['name']) for r in no_tid]}")

    # Check descriptions, rankings, and images
    no_desc = [r for r in k_rows if r["detail_id"] is not None and not r["description_jp"]]
    no_rank = [r for r in k_rows if r["detail_id"] is not None and r["rank_position"] is None]
    print(f"Detail pages missing description: {len(no_desc)}, missing ranking: {len(no_rank)}")

    img_missing = []
    img_ok = 0
    for r in k_rows:
        for url_col, path_col in (
            ("photo_url", "photo_local_path"),
            ("thumb_url", "thumb_local_path"),
            ("illust_text_url", "illust_text_local_path"),
            ("illust_action_url", "illust_action_local_path"),
        ):
            if r[url_col]:
                lp = r[path_col]
                if not lp or not (DATA_DIR / lp).exists() or (DATA_DIR / lp).stat().st_size == 0:
                    img_missing.append((r["sekitorikun_idx"], r["name"], url_col, r[url_col]))
                else:
                    img_ok += 1
    print(f"Kimarite archived images verified on disk: {img_ok}, missing/empty: {len(img_missing)}")
    if img_missing:
        print(f"  Missing samples: {img_missing[:10]}")

    # Top rikishi stats
    top_total = conn.execute("SELECT COUNT(*) FROM kimarite_top_rikishi").fetchone()[0]
    top_linked = conn.execute("SELECT COUNT(*) FROM kimarite_top_rikishi WHERE linked_nsk_id IS NOT NULL").fetchone()[0]
    top_unlinked = conn.execute(
        "SELECT detail_id, rank_label, shikona, intai_note, win_count FROM kimarite_top_rikishi WHERE linked_nsk_id IS NULL"
    ).fetchall()
    print(f"kimarite_top_rikishi: {top_total} rows, linked_nsk_id={top_linked} ({100.0*top_linked/max(1,top_total):.1f}%)")
    if top_unlinked:
        print(f"  Unlinked top_rikishi ({len(top_unlinked)}): {[dict(x) for x in top_unlinked[:15]]}")

    rare_total = conn.execute("SELECT COUNT(*) FROM kimarite_rare_winners").fetchone()[0]
    rare_linked = conn.execute("SELECT COUNT(*) FROM kimarite_rare_winners WHERE linked_nsk_id IS NOT NULL").fetchone()[0]
    rare_distinct = conn.execute("SELECT COUNT(DISTINCT detail_id) FROM kimarite_rare_winners").fetchone()[0]
    print(f"kimarite_rare_winners: {rare_total} bouts across {rare_distinct} rare kimarite, linked_nsk_id={rare_linked} ({100.0*rare_linked/max(1,rare_total):.1f}%)")

    # Safety nets
    ef_k = conn.execute("SELECT sekitorikun_idx, name, extra_fields_json FROM kimarite WHERE extra_fields_json IS NOT NULL").fetchall()
    el_k = conn.execute("SELECT sekitorikun_idx, name, extra_links_json FROM kimarite WHERE extra_links_json IS NOT NULL").fetchall()
    print(f"Kimarite extra_fields_json: {len(ef_k)}, extra_links_json: {len(el_k)}")
    for r in ef_k[:10]:
        print(f"  EF [{r['sekitorikun_idx']} {r['name']}]: {r['extra_fields_json']}")
    for r in el_k[:10]:
        print(f"  EL [{r['sekitorikun_idx']} {r['name']}]: {r['extra_links_json']}")

    print("\n" + "=" * 80)
    print("PHASE 4B AUDIT: HISTORICAL YOKOZUNA & OZEKI")
    print("=" * 80)
    y_rows = conn.execute("SELECT * FROM rekidai_yokozuna_ozeki ORDER BY role_type DESC, list_order").fetchall()
    yoko = [r for r in y_rows if r["role_type"] == "yokozuna"]
    ozeki = [r for r in y_rows if r["role_type"] == "ozeki"]
    print(f"Total rows: {len(y_rows)} (Yokozuna={len(yoko)}, Ozeki={len(ozeki)})")

    gens = sorted(r["generation"] for r in yoko if r["generation"] is not None)
    expected_gens = list(range(1, len(yoko) + 1))
    print(f"Yokozuna generations 1..{len(yoko)} contiguous: {gens == expected_gens}")

    era_dist = conn.execute(
        "SELECT role_type, era_group, COUNT(*) as c FROM rekidai_yokozuna_ozeki GROUP BY role_type, era_group"
    ).fetchall()
    print("Era distribution:")
    for r in era_dist:
        print(f"  {r['role_type']:8s} | {str(r['era_group']):7s}: {r['c']}")

    # Field coverage
    for col in ("shikona_kana", "heya_name", "linked_heya_id", "real_name", "birth_date_raw", "birth_date",
                "shusshin", "height_cm", "weight_kg", "tokuiwaza", "career_record_raw", "makuuchi_record_raw",
                "rank_record_raw", "osaka_makuuchi_record_raw", "re_ozeki_promo_basho", "special_pages_json",
                "debut_basho", "intai_basho", "linked_rikishi_nsk_id", "youtube_videos_json"):
        cnt = sum(1 for r in y_rows if r[col] is not None and r[col] != "")
        print(f"  {col:24s}: {cnt:3d} / {len(y_rows)}")

    # Check birth_date_raw that failed ISO parsing
    bad_bd = [(r["profile_id"], r["shikona"], r["birth_date_raw"]) for r in y_rows if r["birth_date_raw"] and not r["birth_date"]]
    if bad_bd:
        print(f"  Unparsed birth_date_raw ({len(bad_bd)}): {bad_bd[:10]}")

    # Check images on disk
    y_img_ok = 0
    y_img_missing = []
    for r in y_rows:
        for url_col, path_col in (("thumb_url", "thumb_local_path"), ("photo_url", "photo_local_path")):
            if r[url_col]:
                lp = r[path_col]
                if not lp or not (DATA_DIR / lp).exists() or (DATA_DIR / lp).stat().st_size == 0:
                    y_img_missing.append((r["profile_id"], r["shikona"], url_col, r[url_col]))
                else:
                    y_img_ok += 1
    print(f"Yokozuna/Ozeki archived images verified on disk: {y_img_ok}, missing/empty: {len(y_img_missing)}")
    if y_img_missing:
        print(f"  Missing samples: {y_img_missing[:10]}")

    # Safety nets
    ef_y = conn.execute("SELECT profile_id, shikona, extra_fields_json FROM rekidai_yokozuna_ozeki WHERE extra_fields_json IS NOT NULL").fetchall()
    el_y = conn.execute("SELECT profile_id, shikona, extra_links_json FROM rekidai_yokozuna_ozeki WHERE extra_links_json IS NOT NULL").fetchall()
    print(f"Yokozuna/Ozeki extra_fields_json: {len(ef_y)}, extra_links_json: {len(el_y)}")
    for r in ef_y[:15]:
        print(f"  EF [{r['profile_id']} {r['shikona']}]: {r['extra_fields_json']}")
    for r in el_y[:15]:
        print(f"  EL [{r['profile_id']} {r['shikona']}]: {r['extra_links_json']}")

    # Show sample Reiwa Yokozuna/Ozeki + YouTube embeds if any
    yt_rows = [r for r in y_rows if r["youtube_videos_json"]]
    print(f"Profiles with YouTube embeds: {len(yt_rows)}")
    for r in yt_rows[:10]:
        print(f"  YT [{r['profile_id']} {r['shikona']}]: {r['youtube_videos_json']}")

    print("\nRecent Reiwa Yokozuna/Ozeki links:")
    for r in conn.execute(
        "SELECT profile_id, role_type, generation_label, shikona, heya_name, linked_heya_id, linked_rikishi_nsk_id, yusho_makuuchi FROM rekidai_yokozuna_ozeki WHERE era_group='reiwa' ORDER BY role_type DESC, list_order"
    ).fetchall():
        print(f"  pid={r['profile_id']:3d} {r['generation_label']:6s} {r['shikona']:10s} heya={r['heya_name']}({r['linked_heya_id']}) nsk_id={r['linked_rikishi_nsk_id']} yusho={r['yusho_makuuchi']}")

    conn.close()


if __name__ == "__main__":
    main()
