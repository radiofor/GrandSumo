"""Verify data/release/sumo_release.db, FTS5 search, App query latency, images & manifest."""
from __future__ import annotations

import hashlib
import json
import sqlite3
import time
from pathlib import Path


def sha256_file(p: Path) -> str:
    h = hashlib.sha256()
    with p.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def main() -> None:
    rel_dir = Path("data/release")
    db_path = rel_dir / "sumo_release.db"
    mf_path = rel_dir / "manifest.json"

    print("=" * 72)
    print("RELEASE PACKAGE INTEGRITY & PERFORMANCE VERIFICATION")
    print("=" * 72)

    # 1. Integrity check & table counts
    c = sqlite3.connect(str(db_path))
    c.row_factory = sqlite3.Row
    iq = c.execute("PRAGMA quick_check").fetchone()[0]
    jm = c.execute("PRAGMA journal_mode").fetchone()[0]
    print(f"[1] SQLite quick_check={iq}, journal_mode={jm}, size={db_path.stat().st_size/1048576:.2f} MB")

    # Confirm no crawler tables leaked
    tbls = [r[0] for r in c.execute("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name").fetchall()]
    leaked = [t for t in tbls if "scan_state" in t]
    print(f"    Tables ({len(tbls)}), leaked scan_state tables: {leaked}")

    # 2. FTS5 search benchmarks (Kanji, Variant Kanji, Kana, Romaji, University, Toshiyori)
    print("\n[2] FTS5 Instant Search Benchmarks:")
    queries = [
        ("大の里", "Exact Kanji"),
        ("白鵬", "2-char Kanji"),
        ("高安", "Variant Kanji (髙安->高安)"),
        ("おおのさと", "Hiragana Kana"),
        ("hakuho", "English Romaji"),
        ("日本体育大学", "University"),
        ("宮城野", "Toshiyori/Heya"),
        ("貴花田", "Old Shikona History"),
    ]
    for q, label in queries:
        t0 = time.perf_counter()
        rows = c.execute(
            """
            SELECT r.id, r.shikona, r.shikona_en, r.highest_rank
            FROM rikishi_fts f
            JOIN rikishi r ON r.id = f.rikishi_id
            WHERE f.tokens MATCH ?
            ORDER BY r.makuuchi_wins DESC NULLS LAST, r.career_wins DESC NULLS LAST
            LIMIT 5
            """,
            (f'"{q}"',),
        ).fetchall()
        ms = (time.perf_counter() - t0) * 1000
        hits = [(r["shikona"], r["highest_rank"]) for r in rows[:3]]
        print(f"    {label:<26s} '{q}' -> {len(rows)} hits in {ms:5.2f}ms | top3={hits}")

    # 3. Core Android App Query Benchmarks
    print("\n[3] Core Android App Query Benchmarks:")
    # 3a. Banzuke page (202611 Makuuchi + Juryo)
    t0 = time.perf_counter()
    bz = c.execute(
        "SELECT * FROM banzuke WHERE basho_id='202611' AND division_code IN (1,2) ORDER BY division_code, rank_order, side"
    ).fetchall()
    print(f"    Banzuke 202611 Sekitori ({len(bz)} rows)            : {(time.perf_counter()-t0)*1000:5.2f}ms")

    # 3b. Daily Torikumi page (202611 Day 15 all 6 divisions)
    t0 = time.perf_counter()
    tk = c.execute(
        "SELECT * FROM torikumi WHERE basho_id='202611' AND day=15 ORDER BY division_code, is_playoff, bout_order"
    ).fetchall()
    print(f"    Torikumi 202611 Day 15 ({len(tk)} bouts)            : {(time.perf_counter()-t0)*1000:5.2f}ms")

    # 3c. Offline Yusho Race (202611 Day 15 Makuuchi)
    t0 = time.perf_counter()
    race = c.execute(
        """
        SELECT b.rikishi_id, b.rank_short_jp, b.shikona,
               SUM(CASE WHEN t.winner_rikishi_id = b.rikishi_id THEN 1 ELSE 0 END) AS w,
               SUM(CASE WHEN t.winner_rikishi_id IS NOT NULL AND t.winner_rikishi_id != b.rikishi_id THEN 1 ELSE 0 END) AS l
        FROM banzuke b
        JOIN torikumi t ON t.basho_id = b.basho_id AND t.is_playoff = 0 AND t.day <= 15
            AND (t.east_rikishi_id = b.rikishi_id OR t.west_rikishi_id = b.rikishi_id)
        WHERE b.basho_id = '202611' AND b.division_code = 1
        GROUP BY b.rikishi_id
        ORDER BY w DESC, l ASC, b.rank_value ASC
        LIMIT 5
        """
    ).fetchall()
    print(f"    Yusho Race 202611 Day 15 ({len(race)} leaders)        : {(time.perf_counter()-t0)*1000:5.2f}ms")

    # 3d. H2H career matchups (Hakuho id=3 vs Asashoryu)
    asa_id = c.execute("SELECT id FROM rikishi WHERE shikona LIKE '朝青龍%' ORDER BY makuuchi_wins DESC LIMIT 1").fetchone()[0]
    t0 = time.perf_counter()
    h2h = c.execute(
        """
        SELECT basho_id, day, is_playoff, winner_rikishi_id, kimarite_name
        FROM torikumi
        WHERE (east_rikishi_id = 3 AND west_rikishi_id = ?) OR (east_rikishi_id = ? AND west_rikishi_id = 3)
        ORDER BY basho_id, day, is_playoff
        """,
        (asa_id, asa_id),
    ).fetchall()
    h_w = sum(1 for r in h2h if r["winner_rikishi_id"] == 3)
    a_w = sum(1 for r in h2h if r["winner_rikishi_id"] == asa_id)
    print(f"    H2H 白鵬 vs 朝青龍 ({h_w}-{a_w}, {len(h2h)} bouts)         : {(time.perf_counter()-t0)*1000:5.2f}ms")

    # 3e. Career Kimarite breakdown for Hakuho (id=3)
    t0 = time.perf_counter()
    kims = c.execute(
        """
        SELECT kimarite_name, COUNT(*) AS cnt
        FROM torikumi
        WHERE winner_rikishi_id = 3 AND kimarite_name IS NOT NULL
        GROUP BY kimarite_name
        ORDER BY cnt DESC
        LIMIT 5
        """
    ).fetchall()
    print(f"    白鵬 Top 5 Kimarite ({[(r[0], r[1]) for r in kims[:3]]}) : {(time.perf_counter()-t0)*1000:5.2f}ms")

    # 3f. All-Time Makuuchi Wins Leaderboard
    t0 = time.perf_counter()
    top5 = c.execute(
        "SELECT shikona, makuuchi_wins, yusho_makuuchi FROM rikishi ORDER BY makuuchi_wins DESC LIMIT 5"
    ).fetchall()
    print(f"    All-Time Makuuchi Wins Top 5                       : {(time.perf_counter()-t0)*1000:5.2f}ms | {[(r[0], r[1]) for r in top5]}")

    # 4. Verify all DB image paths exist in data/release/images/
    print("\n[4] Release Images Path Parity Check:")
    img_cols = [
        ("rikishi", "photo_local_path"),
        ("rikishi", "thumb_local_path"),
        ("rikishi", "sumodb_photo_local_path"),
        ("rikishi", "tegata_local_path"),
        ("heya_staff", "photo_local_path"),
        ("heya_staff", "former_rikishi_photo_local_path"),
        ("kimarite", "photo_local_path"),
        ("kimarite", "thumb_local_path"),
        ("kimarite", "illust_text_local_path"),
        ("kimarite", "illust_action_local_path"),
        ("rekidai_yokozuna_ozeki", "thumb_local_path"),
        ("rekidai_yokozuna_ozeki", "photo_local_path"),
    ]
    missing_imgs = 0
    checked_imgs = 0
    for tbl, col in img_cols:
        for (p_str,) in c.execute(f"SELECT {col} FROM {tbl} WHERE {col} IS NOT NULL").fetchall():
            checked_imgs += 1
            f = rel_dir / p_str
            if not f.exists() or f.stat().st_size == 0:
                missing_imgs += 1
    print(f"    DB image references checked={checked_imgs:,d}, missing={missing_imgs}")

    # 5. Verify manifest.json SHA-256 checksums
    print("\n[5] Manifest & SHA-256 Verification:")
    mf = json.loads(mf_path.read_text(encoding="utf-8"))
    for name, info in mf.get("artifacts", {}).items():
        p = rel_dir / name
        actual = sha256_file(p)
        ok = actual == info["sha256"]
        print(f"    {name:<24s}: {info['size_mb']:7.2f} MB | sha256_ok={ok} ({actual[:12]}...)")
    print(f"    Images folder: {mf['images']['file_count']:,d} files, {mf['images']['uncompressed_mb']:.2f} MB")
    print("=" * 72)


if __name__ == "__main__":
    main()
