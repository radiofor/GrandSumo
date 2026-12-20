"""Layer A Automated Incremental Updater & Patch Exporter (grandsumo_patch_v1).

Designed for GitHub Actions (or local 1-command run) during active bashos & banzuke releases:
  1. Optionally refreshes the latest basho across sumo.or.jp + SumoDB + sumo-api.com into data/sumo.db.
  2. Exports a compact gzipped JSON patch (data/release/patches/patch_{basho_id}_{stamp}.json.gz)
     containing ONLY rows touched for the target basho(s) (typically 50-350 KB!).
  3. Updates data/release/manifest.json with the new patch entry + SHA-256 (keeping full base
     release artifacts intact, or optionally rebuilding sumo_release.db.gz with --rebuild-base).

Pure Python 3 stdlib.
"""
from __future__ import annotations

import argparse
import gzip
import hashlib
import json
import sqlite3
import subprocess
import sys
import time
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Dict, List, Optional, Set

sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_release import _build_fts_tokens, _days_json_to_hoshi_str, build_release_db, compress_db_gz, sha256_file, write_manifest
from db import get_connection, now_iso


def _rows_to_dicts(conn: sqlite3.Connection, sql: str, params: tuple = ()) -> List[Dict[str, Any]]:
    cur = conn.execute(sql, params)
    cols = [d[0] for d in cur.description]
    return [dict(zip(cols, row)) for row in cur.fetchall()]


def _release_columns(release_db_path: Path, table: str) -> List[str]:
    c = sqlite3.connect(str(release_db_path))
    cols = [r[1] for r in c.execute(f"PRAGMA table_info({table})").fetchall()]
    c.close()
    return cols


def export_basho_patch(
    src_db_path: Path,
    release_dir: Path,
    basho_ids: List[str],
    include_heya: bool = False,
) -> Path:
    """Export a self-contained grandsumo_patch_v1 .json.gz covering the given basho_id(s)."""
    t0 = time.time()
    src = sqlite3.connect(str(src_db_path))
    src.row_factory = sqlite3.Row

    release_db = release_dir / "sumo_release.db"
    if not release_db.exists():
        raise FileNotFoundError(f"Base release DB not found: {release_db}. Run build_release.py first.")

    placeholders = ",".join("?" for _ in basho_ids)
    b_tuple = tuple(basho_ids)
    primary_basho = max(basho_ids)
    stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    patch_id = f"{primary_basho}_{stamp}"

    tables_payload: Dict[str, List[Dict[str, Any]]] = {}

    def _select_matching_release_cols(table: str, where_sql: str, params: tuple) -> List[Dict[str, Any]]:
        rel_cols = _release_columns(release_db, table)
        src_cols = {r[1] for r in src.execute(f"PRAGMA table_info({table})").fetchall()}
        cols = [c for c in rel_cols if c in src_cols]
        col_csv = ", ".join(cols)
        return _rows_to_dicts(src, f"SELECT {col_csv} FROM {table} WHERE {where_sql}", params)

    # 1. Basho metadata & awards & daily events
    tables_payload["basho"] = _select_matching_release_cols("basho", f"basho_id IN ({placeholders})", b_tuple)
    tables_payload["basho_awards"] = _select_matching_release_cols("basho_awards", f"basho_id IN ({placeholders})", b_tuple)
    tables_payload["basho_kaimei"] = _select_matching_release_cols("basho_kaimei", f"basho_id IN ({placeholders})", b_tuple)
    tables_payload["basho_shindeshi"] = _select_matching_release_cols("basho_shindeshi", f"basho_id IN ({placeholders})", b_tuple)
    tables_payload["basho_intai"] = _select_matching_release_cols("basho_intai", f"basho_id IN ({placeholders})", b_tuple)
    tables_payload["all_time_yusho"] = _select_matching_release_cols("all_time_yusho", f"basho_id IN ({placeholders})", b_tuple)
    tables_payload["all_time_sansho"] = _select_matching_release_cols("all_time_sansho", f"basho_id IN ({placeholders})", b_tuple)

    # 2. Banzuke (mapping sumodb_hoshi_str -> hoshi_str cleanly)
    bz_rows = _rows_to_dicts(
        src,
        f"""
        SELECT basho_id, rikishi_id, division_code, side,
               rank_name, full_rank_name, rank_short_jp, rank_order, rank_value,
               shikona, shikona_kana, pref_id, pref_name,
               heya_name_at_basho, height_cm, weight_kg,
               record_raw, wins, losses, absences,
               sumodb_hoshi_str AS hoshi_str, hoshitori_days_json,
               is_new_highest_rank, is_division_debut, is_retired_at_basho,
               award_marks, prev_rank_jp, prev_record_raw, rank_movement, rank_delta
        FROM banzuke
        WHERE basho_id IN ({placeholders})
        """,
        b_tuple,
    )
    for r in bz_rows:
        dj = r.pop("hoshitori_days_json", None)
        if not r.get("hoshi_str") and dj:
            r["hoshi_str"] = _days_json_to_hoshi_str(dj)
    tables_payload["banzuke"] = bz_rows

    # 3. Torikumi
    tables_payload["torikumi"] = _select_matching_release_cols(
        "torikumi",
        f"basho_id IN ({placeholders}) AND east_rikishi_id IS NOT NULL AND west_rikishi_id IS NOT NULL",
        b_tuple,
    )

    # 4. Collect all touched rikishi_ids in target basho(s)
    touched_rids: Set[int] = set()
    for r in bz_rows:
        if r.get("rikishi_id") is not None:
            touched_rids.add(int(r["rikishi_id"]))
    for r in tables_payload["torikumi"]:
        if r.get("east_rikishi_id") is not None:
            touched_rids.add(int(r["east_rikishi_id"]))
        if r.get("west_rikishi_id") is not None:
            touched_rids.add(int(r["west_rikishi_id"]))
    for tbl_k in ("basho_kaimei", "basho_shindeshi", "basho_intai"):
        for r in tables_payload[tbl_k]:
            if r.get("rikishi_id") is not None:
                touched_rids.add(int(r["rikishi_id"]))

    sorted_rids = sorted(touched_rids)
    new_images: List[Dict[str, str]] = []
    if sorted_rids:
        r_ph = ",".join("?" for _ in sorted_rids)
        r_tup = tuple(sorted_rids)
        rik_rows = _select_matching_release_cols("rikishi", f"id IN ({r_ph})", r_tup)
        tables_payload["rikishi"] = rik_rows
        tables_payload["rikishi_measurements"] = _select_matching_release_cols(
            "rikishi_measurements", f"basho_id IN ({placeholders})", b_tuple
        )
        tables_payload["rikishi_shikona_history"] = _select_matching_release_cols(
            "rikishi_shikona_history", f"basho_id IN ({placeholders})", b_tuple
        )
        # Collect downloadable image URLs for touched rikishi so Android can fetch any missing portraits
        seen_img = set()
        for rr in rik_rows:
            for lp_col, url_col, base in [
                ("photo_local_path", "photo_url", "https://www.sumo.or.jp"),
                ("thumb_local_path", "thumb_url", "https://www.sumo.or.jp"),
                ("sumodb_photo_local_path", "sumodb_photo_url", ""),
                ("tegata_local_path", "tegata_url", ""),
            ]:
                lp = rr.get(lp_col)
                u = rr.get(url_col)
                if lp and u and lp not in seen_img:
                    full_u = u if u.startswith("http") else (base + (u if u.startswith("/") else "/" + u))
                    new_images.append({"local_path": lp, "url": full_u})
                    seen_img.add(lp)

    if include_heya:
        tables_payload["heya"] = _select_matching_release_cols("heya", "1=1", ())
        tables_payload["heya_staff"] = _select_matching_release_cols("heya_staff", "1=1", ())
        tables_payload["heya_rikishi_roster"] = _select_matching_release_cols("heya_rikishi_roster", "1=1", ())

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

    # Update manifest.json with this patch entry (deduplicating by patch_id)
    mf_path = release_dir / "manifest.json"
    mf = json.loads(mf_path.read_text(encoding="utf-8")) if mf_path.exists() else {}
    patches_list = mf.get("patches") or []
    entry = {
        "patch_id": patch_id,
        "basho_id": primary_basho,
        "file": f"patches/{patch_file.name}",
        "size_bytes": patch_file.stat().st_size,
        "size_kb": round(patch_file.stat().st_size / 1024.0, 1),
        "sha256": sha256_file(patch_file),
        "created_at": patch_doc["created_at"],
        "row_summary": {k: len(v) for k, v in tables_payload.items() if v},
    }
    patches_list = [p for p in patches_list if p.get("patch_id") != patch_id]
    patches_list.append(entry)
    mf["patches"] = patches_list
    mf["latest_patch_id"] = patch_id
    mf["latest_basho_id"] = max(str(mf.get("latest_basho_id") or ""), primary_basho)
    mf["updated_at"] = patch_doc["created_at"]
    mf_path.write_text(json.dumps(mf, ensure_ascii=False, indent=2), encoding="utf-8")

    src.close()
    print(
        f"[Patch] Exported {patch_file} ({patch_file.stat().st_size/1024:.1f} KB gz, "
        f"{len(raw_bytes)/1024:.1f} KB raw) in {time.time() - t0:.2f}s | rows={entry['row_summary']}",
        flush=True,
    )
    return patch_file


def apply_patch_to_release_db(release_db_path: Path, patch_gz_path: Path) -> Dict[str, int]:
    """Reference Python patch applier (mirrors Android Kotlin PatchApplier.kt 1:1) for verification."""
    t0 = time.time()
    with gzip.open(patch_gz_path, "rb") as f:
        patch = json.loads(f.read().decode("utf-8"))
    if patch.get("format") != "grandsumo_patch_v1":
        raise ValueError(f"Unsupported patch format: {patch.get('format')}")

    conn = sqlite3.connect(str(release_db_path))
    conn.execute("PRAGMA foreign_keys = OFF;")
    applied_counts: Dict[str, int] = {}

    with conn:
        for table, rows in patch.get("tables", {}).items():
            if not rows:
                continue
            valid_cols = {r[1] for r in conn.execute(f"PRAGMA table_info({table})").fetchall()}
            cols = [c for c in rows[0].keys() if c in valid_cols]
            if not cols:
                continue
            col_csv = ", ".join(cols)
            q_csv = ", ".join("?" for _ in cols)
            sql = f"INSERT OR REPLACE INTO {table} ({col_csv}) VALUES ({q_csv})"
            vals = [tuple(row.get(c) for c in cols) for row in rows]
            conn.executemany(sql, vals)
            applied_counts[table] = len(vals)

        # Refresh FTS5 rows for touched rikishi_ids
        fts_ids = patch.get("fts_rebuild_rikishi_ids") or []
        if fts_ids:
            ph = ",".join("?" for _ in fts_ids)
            conn.execute(f"DELETE FROM rikishi_fts WHERE rikishi_id IN ({ph})", tuple(fts_ids))
            rk_rows = conn.execute(
                f"""
                SELECT id, shikona, shikona_search, shikona_kana, shikona_en,
                       real_name, real_name_sumodb, shikona_history, shikona_history_sumodb,
                       toshiyori_history, heya_name, heya_en, shusshin, university
                FROM rikishi WHERE id IN ({ph})
                """,
                tuple(fts_ids),
            ).fetchall()
            fts_batch = [(r[0], _build_fts_tokens(list(r[1:]))) for r in rk_rows]
            conn.executemany("INSERT INTO rikishi_fts (rikishi_id, tokens) VALUES (?, ?)", fts_batch)
            applied_counts["rikishi_fts_refreshed"] = len(fts_batch)

        conn.execute(
            """
            INSERT INTO scrape_meta(key, value, updated_at)
            VALUES (?, ?, ?)
            ON CONFLICT(key) DO UPDATE SET value=excluded.value, updated_at=excluded.updated_at
            """,
            (f"patch_applied:{patch['patch_id']}", patch["basho_id"], now_iso()),
        )

    conn.close()
    print(f"[PatchApply] Applied {patch['patch_id']} in {(time.time()-t0)*1000:.1f}ms -> {applied_counts}", flush=True)
    return applied_counts


def run_live_refresh(basho_id: str, db_path: Path) -> None:
    """Refresh latest basho from SumoDB + sumo-api into master data/sumo.db before exporting patch."""
    scraper_dir = Path(__file__).resolve().parent
    # Clear scan state for this single basho so SumoDB Banzuke & sumo-api basho re-fetch cleanly
    c = sqlite3.connect(str(db_path))
    c.execute("DELETE FROM phase5_scan_state WHERE task_key IN (?, ?)", (f"sumodb_bz:{basho_id}", f"api_basho:{basho_id}"))
    c.commit()
    c.close()

    subprocess.run(
        [sys.executable, str(scraper_dir / "scrape_sumodb_banzuke.py"), "--min-basho", basho_id, "--refresh", "--delay", "0.3", "--workers", "2"],
        check=True,
    )


def main() -> None:
    ap = argparse.ArgumentParser(description="Export grandsumo_patch_v1 incremental update for latest basho.")
    ap.add_argument("--src-db", default="data/sumo.db")
    ap.add_argument("--release-dir", default="data/release")
    ap.add_argument("--basho", default=None, help="Target basho_id YYYYMM (defaults to latest in data/sumo.db)")
    ap.add_argument("--fetch-live", action="store_true", help="Fetch latest basho from network before exporting patch")
    ap.add_argument("--include-heya", action="store_true", help="Include heya/staff/roster tables in patch")
    ap.add_argument("--rebuild-base", action="store_true", help="Also rebuild full sumo_release.db + .gz")
    ap.add_argument("--verify-apply", action="store_true", help="Dry-run apply patch onto a temp copy of sumo_release.db")
    args = ap.parse_args()

    src_db = Path(args.src_db)
    rel_dir = Path(args.release_dir)

    c = sqlite3.connect(str(src_db))
    target_basho = args.basho or c.execute("SELECT MAX(basho_id) FROM basho").fetchone()[0]
    c.close()

    if args.fetch_live:
        print(f"=== Fetching live updates for basho {target_basho} ===", flush=True)
        run_live_refresh(target_basho, src_db)

    if args.rebuild_base:
        db_out = rel_dir / "sumo_release.db"
        counts = build_release_db(src_db, db_out)
        compress_db_gz(db_out, rel_dir / "sumo_release.db.gz")
        write_manifest(rel_dir, counts)

    patch_path = export_basho_patch(src_db, rel_dir, [target_basho], include_heya=args.include_heya)

    if args.verify_apply:
        import shutil
        tmp_db = rel_dir / "_verify_patch_tmp.db"
        shutil.copy2(rel_dir / "sumo_release.db", tmp_db)
        try:
            apply_patch_to_release_db(tmp_db, patch_path)
            vc = sqlite3.connect(str(tmp_db))
            ok = vc.execute("PRAGMA quick_check").fetchone()[0]
            vc.close()
            print(f"[VerifyApply] temp DB quick_check={ok}", flush=True)
        finally:
            if tmp_db.exists():
                tmp_db.unlink()


if __name__ == "__main__":
    main()
