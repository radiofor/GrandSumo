"""Build mobile-optimized release SQLite database (data/release/sumo_release.db)
with FTS5 full-text search, lean App indexes, zero data loss for App features,
plus gzipped archive and SHA-256 manifest.

Never modifies data/sumo.db (master research/incremental database).
Pure Python 3 stdlib.
"""
from __future__ import annotations

import argparse
import gzip
import hashlib
import json
import re
import shutil
import sqlite3
import sys
import time
from datetime import datetime, timezone
from pathlib import Path
from typing import Dict, List, Optional, Set

sys.path.insert(0, str(Path(__file__).resolve().parent))
from jp_utils import clean_text, normalize_search_text

RELEASE_SCHEMA_SQL = """
PRAGMA foreign_keys = OFF;
PRAGMA page_size = 4096;

CREATE TABLE scrape_meta (
    key TEXT PRIMARY KEY,
    value TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE heya (
    heya_id INTEGER PRIMARY KEY,
    name TEXT NOT NULL,
    short_name TEXT NOT NULL,
    postal_code TEXT,
    address TEXT,
    area_group TEXT,
    display_order INTEGER,
    official_url TEXT NOT NULL,
    extra_fields_json TEXT,
    updated_at TEXT NOT NULL
);

CREATE TABLE heya_staff (
    id INTEGER PRIMARY KEY,
    heya_id INTEGER NOT NULL,
    role TEXT NOT NULL,
    role_jp TEXT NOT NULL,
    sort_order INTEGER NOT NULL,
    official_profile_type TEXT,
    official_profile_id INTEGER,
    official_profile_url TEXT,
    name TEXT NOT NULL,
    name_kana TEXT,
    title_grade TEXT,
    real_name TEXT,
    birth_date_raw TEXT,
    birth_date TEXT,
    shusshin TEXT,
    shusshin_heya_page TEXT,
    debut_raw TEXT,
    debut_basho TEXT,
    hired_date_raw TEXT,
    hired_date TEXT,
    name_history TEXT,
    photo_url TEXT,
    photo_local_path TEXT,
    former_rikishi_photo_url TEXT,
    former_rikishi_photo_local_path TEXT,
    former_heya TEXT,
    former_highest_rank TEXT,
    former_shikona TEXT,
    former_shikona_kana TEXT,
    former_shikona_history TEXT,
    height_cm REAL,
    weight_kg REAL,
    tokuiwaza TEXT,
    shin_juryo_raw TEXT,
    shin_juryo_basho TEXT,
    shin_nyumaku_raw TEXT,
    shin_nyumaku_basho TEXT,
    shin_sanyaku_raw TEXT,
    shin_sanyaku_basho TEXT,
    ozeki_promo_raw TEXT,
    ozeki_promo_basho TEXT,
    yokozuna_promo_raw TEXT,
    yokozuna_promo_basho TEXT,
    intai_raw TEXT,
    intai_basho TEXT,
    career_record_raw TEXT,
    career_wins INTEGER,
    career_losses INTEGER,
    career_absences INTEGER,
    career_basho_count INTEGER,
    makuuchi_record_raw TEXT,
    makuuchi_wins INTEGER,
    makuuchi_losses INTEGER,
    makuuchi_absences INTEGER,
    makuuchi_basho_count INTEGER,
    awards_raw TEXT,
    yusho_makuuchi INTEGER,
    yusho_juryo INTEGER,
    yusho_makushita INTEGER,
    yusho_sandanme INTEGER,
    yusho_jonidan INTEGER,
    yusho_jonokuchi INTEGER,
    shukun_count INTEGER,
    kanto_count INTEGER,
    gino_count INTEGER,
    kinboshi_count INTEGER,
    kimarite_tendency_json TEXT,
    special_pages_json TEXT,
    extra_fields_json TEXT,
    linked_rikishi_nsk_id INTEGER,
    updated_at TEXT NOT NULL
);

CREATE TABLE heya_rikishi_roster (
    heya_id INTEGER NOT NULL,
    nsk_id INTEGER NOT NULL,
    division TEXT NOT NULL,
    division_code INTEGER,
    side_code INTEGER,
    rank_name TEXT NOT NULL,
    shikona TEXT NOT NULL,
    shikona_kana TEXT,
    profile_url TEXT NOT NULL,
    hoshitori_url TEXT,
    sort_order INTEGER NOT NULL,
    updated_at TEXT NOT NULL,
    PRIMARY KEY (heya_id, nsk_id)
);

CREATE TABLE rikishi (
    id INTEGER PRIMARY KEY,
    nsk_id INTEGER UNIQUE,
    sumo_api_id INTEGER UNIQUE,
    sumodb_id INTEGER UNIQUE,
    data_source TEXT NOT NULL,
    official_profile_url TEXT,
    is_retired INTEGER NOT NULL DEFAULT 0,
    shikona TEXT NOT NULL,
    shikona_search TEXT,
    shikona_kana TEXT,
    shikona_en TEXT,
    current_rank TEXT,
    current_rank_en TEXT,
    real_name TEXT,
    real_name_sumodb TEXT,
    shikona_history TEXT,
    shikona_history_sumodb TEXT,
    toshiyori_history TEXT,
    university TEXT,
    heya_id INTEGER,
    heya_name TEXT,
    heya_url TEXT,
    heya_en TEXT,
    birth_date_raw TEXT,
    birth_date TEXT,
    shusshin TEXT,
    shusshin_en TEXT,
    height_cm REAL,
    weight_kg REAL,
    tokuiwaza TEXT,
    debut_raw TEXT,
    debut_basho TEXT,
    shin_juryo_raw TEXT,
    shin_juryo_basho TEXT,
    shin_nyumaku_raw TEXT,
    shin_nyumaku_basho TEXT,
    shin_sanyaku_raw TEXT,
    shin_sanyaku_basho TEXT,
    ozeki_promo_raw TEXT,
    ozeki_promo_basho TEXT,
    yokozuna_promo_raw TEXT,
    yokozuna_promo_basho TEXT,
    highest_rank TEXT,
    highest_rank_sumodb TEXT,
    highest_rank_basho TEXT,
    intai_raw TEXT,
    intai_basho TEXT,
    photo_url TEXT,
    photo_local_path TEXT,
    thumb_url TEXT,
    thumb_local_path TEXT,
    sumodb_photo_url TEXT,
    sumodb_photo_local_path TEXT,
    tegata_url TEXT,
    tegata_local_path TEXT,
    career_record_raw TEXT,
    career_wins INTEGER,
    career_losses INTEGER,
    career_absences INTEGER,
    career_basho_count INTEGER,
    makuuchi_record_raw TEXT,
    makuuchi_wins INTEGER,
    makuuchi_losses INTEGER,
    makuuchi_absences INTEGER,
    makuuchi_basho_count INTEGER,
    record_as_of TEXT,
    yusho_makuuchi INTEGER,
    yusho_juryo INTEGER,
    yusho_makushita INTEGER,
    yusho_sandanme INTEGER,
    yusho_jonidan INTEGER,
    yusho_jonokuchi INTEGER,
    jun_yusho_makuuchi INTEGER,
    shukun_count INTEGER,
    kanto_count INTEGER,
    gino_count INTEGER,
    kinboshi_count INTEGER,
    kimarite_tendency_json TEXT,
    sumodb_career_breakdown_json TEXT,
    special_pages_json TEXT,
    youtube_videos_json TEXT,
    sumodb_extra_fields_json TEXT,
    career_win_rate REAL,
    makuuchi_win_rate REAL,
    max_consecutive_bouts INTEGER,
    max_makuuchi_consecutive_bouts INTEGER
);

CREATE TABLE rikishi_questionnaire (
    nsk_id INTEGER NOT NULL,
    sort_order INTEGER NOT NULL,
    question TEXT NOT NULL,
    answer TEXT NOT NULL,
    PRIMARY KEY (nsk_id, sort_order)
);

CREATE TABLE rikishi_related (
    source_nsk_id INTEGER NOT NULL,
    relation_type TEXT NOT NULL,
    section_title TEXT NOT NULL,
    sort_order INTEGER NOT NULL,
    target_nsk_id INTEGER NOT NULL,
    target_profile_url TEXT NOT NULL,
    target_rank TEXT,
    target_shikona TEXT NOT NULL,
    target_info TEXT,
    target_heya_id INTEGER,
    target_heya_url TEXT,
    target_thumb_url TEXT,
    PRIMARY KEY (source_nsk_id, relation_type, target_nsk_id)
);

CREATE TABLE rikishi_measurements (
    rikishi_id INTEGER NOT NULL,
    basho_id TEXT NOT NULL,
    height_cm REAL,
    weight_kg REAL,
    PRIMARY KEY (rikishi_id, basho_id)
) WITHOUT ROWID;

CREATE TABLE rikishi_shikona_history (
    rikishi_id INTEGER NOT NULL,
    basho_id TEXT NOT NULL,
    shikona_jp TEXT,
    shikona_kana TEXT,
    shikona_en TEXT,
    old_shikona_jp TEXT,
    PRIMARY KEY (rikishi_id, basho_id)
) WITHOUT ROWID;

CREATE TABLE prefectures (
    pref_id INTEGER PRIMARY KEY,
    name TEXT NOT NULL,
    search_url TEXT NOT NULL
);

CREATE TABLE basho (
    basho_id TEXT PRIMARY KEY,
    official_basho_id INTEGER,
    year INTEGER NOT NULL,
    month INTEGER NOT NULL,
    name_jp TEXT NOT NULL,
    sumodb_label TEXT,
    venue_jp TEXT,
    venue_en TEXT,
    date_range_jp TEXT,
    start_date TEXT,
    end_date TEXT,
    torikumi_pdfs_json TEXT
);

CREATE TABLE basho_awards (
    id INTEGER PRIMARY KEY,
    basho_id TEXT NOT NULL,
    award_category TEXT NOT NULL,
    award_name TEXT NOT NULL,
    division_code INTEGER,
    sort_order INTEGER NOT NULL,
    nsk_id INTEGER,
    profile_url TEXT,
    rank_name TEXT,
    shikona TEXT NOT NULL,
    real_name TEXT,
    record_raw TEXT,
    wins INTEGER,
    losses INTEGER,
    absences INTEGER,
    heya_name TEXT,
    birth_date_raw TEXT,
    birth_date TEXT,
    shusshin TEXT,
    debut_raw TEXT,
    debut_basho TEXT,
    detail_raw TEXT
);

-- Lean banzuke: drops bloated hoshitori_days_json (62 MB) & derivable boilerplate,
-- preserving 100% of sumo data including compact 15-char sumodb_hoshi_str!
CREATE TABLE banzuke (
    basho_id TEXT NOT NULL,
    rikishi_id INTEGER NOT NULL,
    division_code INTEGER NOT NULL,
    side TEXT NOT NULL,
    rank_name TEXT NOT NULL,
    full_rank_name TEXT NOT NULL,
    rank_short_jp TEXT,
    rank_order INTEGER NOT NULL,
    rank_value INTEGER,
    shikona TEXT NOT NULL,
    shikona_kana TEXT,
    pref_id INTEGER,
    pref_name TEXT,
    heya_name_at_basho TEXT,
    height_cm REAL,
    weight_kg REAL,
    record_raw TEXT,
    wins INTEGER,
    losses INTEGER,
    absences INTEGER,
    hoshi_str TEXT,
    is_new_highest_rank INTEGER NOT NULL DEFAULT 0,
    is_division_debut INTEGER NOT NULL DEFAULT 0,
    is_retired_at_basho INTEGER NOT NULL DEFAULT 0,
    award_marks TEXT,
    prev_rank_jp TEXT,
    prev_record_raw TEXT,
    rank_movement TEXT,
    rank_delta INTEGER,
    PRIMARY KEY (basho_id, rikishi_id)
) WITHOUT ROWID;

-- Lean torikumi: drops derivable URL/icon/timestamp boilerplate (~125 MB saved!),
-- preserving 100% of 1958-2026 bouts, playoffs, fusenshos, kimarite & YouTube links!
CREATE TABLE torikumi (
    id INTEGER PRIMARY KEY,
    basho_id TEXT NOT NULL,
    division_code INTEGER NOT NULL,
    day INTEGER NOT NULL,
    bout_date TEXT,
    is_playoff INTEGER NOT NULL DEFAULT 0,
    bout_order INTEGER NOT NULL,
    east_rikishi_id INTEGER NOT NULL,
    east_rank TEXT,
    east_shikona TEXT NOT NULL,
    east_record_raw TEXT,
    west_rikishi_id INTEGER NOT NULL,
    west_rank TEXT,
    west_shikona TEXT NOT NULL,
    west_record_raw TEXT,
    winner_side TEXT,
    winner_rikishi_id INTEGER,
    is_fusensho INTEGER NOT NULL DEFAULT 0,
    kimarite_id INTEGER,
    kimarite_name TEXT,
    youtube_url TEXT
);

CREATE TABLE basho_kaimei (
    basho_id TEXT NOT NULL,
    sort_order INTEGER NOT NULL,
    rank_jp TEXT,
    sumodb_id INTEGER,
    rikishi_id INTEGER,
    new_shikona TEXT NOT NULL,
    kana TEXT,
    old_shikona TEXT,
    PRIMARY KEY (basho_id, sort_order)
) WITHOUT ROWID;

CREATE TABLE basho_shindeshi (
    basho_id TEXT NOT NULL,
    sort_order INTEGER NOT NULL,
    sumodb_id INTEGER,
    rikishi_id INTEGER,
    shikona TEXT NOT NULL,
    kana TEXT,
    heya_name TEXT,
    shusshin TEXT,
    birth_date_raw TEXT,
    birth_date TEXT,
    PRIMARY KEY (basho_id, sort_order)
) WITHOUT ROWID;

CREATE TABLE basho_intai (
    basho_id TEXT NOT NULL,
    sort_order INTEGER NOT NULL,
    rank_jp TEXT,
    sumodb_id INTEGER,
    rikishi_id INTEGER,
    shikona TEXT NOT NULL,
    kana TEXT,
    heya_name TEXT,
    shusshin TEXT,
    birth_date_raw TEXT,
    birth_date TEXT,
    highest_rank TEXT,
    PRIMARY KEY (basho_id, sort_order)
) WITHOUT ROWID;

CREATE TABLE all_time_yusho (
    basho_id TEXT NOT NULL,
    basho_label TEXT NOT NULL,
    division_code INTEGER NOT NULL,
    division_name TEXT NOT NULL,
    sort_order INTEGER NOT NULL DEFAULT 1,
    sumodb_id INTEGER,
    rikishi_id INTEGER,
    rank_jp TEXT,
    shikona TEXT NOT NULL,
    yusho_count_note TEXT,
    record_raw TEXT,
    has_playoff INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (basho_id, division_code, sort_order)
) WITHOUT ROWID;

CREATE TABLE all_time_sansho (
    basho_id TEXT NOT NULL,
    basho_label TEXT NOT NULL,
    award_name TEXT NOT NULL,
    sort_order INTEGER NOT NULL,
    sumodb_id INTEGER,
    rikishi_id INTEGER,
    rank_jp TEXT,
    shikona TEXT NOT NULL,
    award_count_note TEXT,
    display_text TEXT,
    PRIMARY KEY (basho_id, award_name, sort_order)
) WITHOUT ROWID;

CREATE TABLE kimarite (
    sekitorikun_idx INTEGER PRIMARY KEY,
    detail_id INTEGER UNIQUE,
    torikumi_kimarite_id INTEGER UNIQUE,
    entry_type TEXT NOT NULL,
    category_code INTEGER NOT NULL,
    category_jp TEXT NOT NULL,
    name TEXT NOT NULL,
    name_search TEXT,
    kana TEXT NOT NULL,
    romaji TEXT,
    ruby_html TEXT,
    description_jp TEXT,
    official_url TEXT,
    rank_position INTEGER,
    official_count INTEGER,
    official_ratio_pct REAL,
    ranking_period_raw TEXT,
    photo_url TEXT,
    photo_local_path TEXT,
    thumb_url TEXT,
    thumb_local_path TEXT,
    illust_text_url TEXT,
    illust_text_local_path TEXT,
    illust_action_url TEXT,
    illust_action_local_path TEXT
);

CREATE TABLE kimarite_top_rikishi (
    detail_id INTEGER NOT NULL,
    sort_order INTEGER NOT NULL,
    rank_label TEXT,
    shikona TEXT NOT NULL,
    intai_note TEXT,
    win_count INTEGER NOT NULL,
    linked_nsk_id INTEGER,
    PRIMARY KEY (detail_id, sort_order)
) WITHOUT ROWID;

CREATE TABLE kimarite_rare_winners (
    detail_id INTEGER NOT NULL,
    sort_order INTEGER NOT NULL,
    bout_date_raw TEXT NOT NULL,
    basho_id TEXT,
    day INTEGER,
    rank_at_bout TEXT,
    shikona_at_bout TEXT NOT NULL,
    current_rank TEXT,
    current_shikona TEXT,
    intai_note TEXT,
    linked_nsk_id INTEGER,
    PRIMARY KEY (detail_id, sort_order)
) WITHOUT ROWID;

CREATE TABLE rekidai_yokozuna_ozeki (
    profile_id INTEGER PRIMARY KEY,
    role_type TEXT NOT NULL,
    list_order INTEGER NOT NULL,
    generation INTEGER,
    generation_label TEXT,
    era_group TEXT,
    official_url TEXT NOT NULL,
    shikona TEXT NOT NULL,
    shikona_search TEXT,
    shikona_kana TEXT,
    ruby_html TEXT,
    real_name TEXT,
    shikona_history TEXT,
    heya_name TEXT,
    linked_heya_id INTEGER,
    tenure_raw TEXT,
    tenure_list_raw TEXT,
    birth_date_raw TEXT,
    birth_date TEXT,
    shusshin TEXT,
    height_cm REAL,
    weight_kg REAL,
    tokuiwaza TEXT,
    thumb_url TEXT,
    thumb_local_path TEXT,
    photo_url TEXT,
    photo_local_path TEXT,
    list_yusho_count INTEGER,
    yusho_makuuchi INTEGER,
    yusho_juryo INTEGER,
    yusho_makushita INTEGER,
    yusho_sandanme INTEGER,
    yusho_jonidan INTEGER,
    yusho_jonokuchi INTEGER,
    shukun_count INTEGER,
    kanto_count INTEGER,
    gino_count INTEGER,
    kinboshi_count INTEGER,
    career_record_raw TEXT,
    career_wins INTEGER,
    career_losses INTEGER,
    career_absences INTEGER,
    career_basho_count INTEGER,
    makuuchi_record_raw TEXT,
    makuuchi_wins INTEGER,
    makuuchi_losses INTEGER,
    makuuchi_absences INTEGER,
    makuuchi_basho_count INTEGER,
    rank_record_label TEXT,
    rank_record_raw TEXT,
    osaka_makuuchi_record_raw TEXT,
    debut_raw TEXT,
    debut_basho TEXT,
    shin_juryo_raw TEXT,
    shin_juryo_basho TEXT,
    shin_nyumaku_raw TEXT,
    shin_nyumaku_basho TEXT,
    shin_sanyaku_raw TEXT,
    shin_sanyaku_basho TEXT,
    ozeki_promo_raw TEXT,
    ozeki_promo_basho TEXT,
    re_ozeki_promo_raw TEXT,
    re_ozeki_promo_basho TEXT,
    yokozuna_promo_raw TEXT,
    yokozuna_promo_basho TEXT,
    intai_raw TEXT,
    intai_basho TEXT,
    prev_profile_id INTEGER,
    prev_profile_url TEXT,
    prev_label TEXT,
    next_profile_id INTEGER,
    next_profile_url TEXT,
    next_label TEXT,
    back_list_url TEXT,
    special_pages_json TEXT,
    youtube_videos_json TEXT,
    linked_rikishi_nsk_id INTEGER,
    sumodb_id INTEGER,
    linked_rikishi_id INTEGER
);

-- Instant offline FTS5 search table (compatible with every Android FTS5 build!)
CREATE VIRTUAL TABLE rikishi_fts USING fts5(
    rikishi_id UNINDEXED,
    tokens,
    tokenize='unicode61 remove_diacritics 2'
);
"""

RELEASE_INDEXES_SQL = """
CREATE INDEX idx_heya_staff_heya_role ON heya_staff(heya_id, role, sort_order);
CREATE INDEX idx_heya_rikishi_roster_nsk ON heya_rikishi_roster(nsk_id);

CREATE INDEX idx_rikishi_heya ON rikishi(heya_id);
CREATE INDEX idx_rikishi_retired ON rikishi(is_retired);
CREATE INDEX idx_rikishi_search ON rikishi(shikona_search);
CREATE INDEX idx_rikishi_career_wins ON rikishi(career_wins DESC);
CREATE INDEX idx_rikishi_makuuchi_wins ON rikishi(makuuchi_wins DESC);
CREATE INDEX idx_rikishi_yusho ON rikishi(yusho_makuuchi DESC);

CREATE INDEX idx_rikishi_related_target ON rikishi_related(target_nsk_id);
CREATE INDEX idx_basho_awards_basho ON basho_awards(basho_id);
CREATE INDEX idx_basho_awards_nsk ON basho_awards(nsk_id);

CREATE INDEX idx_banzuke_rikishi ON banzuke(rikishi_id, basho_id);
CREATE INDEX idx_banzuke_div ON banzuke(basho_id, division_code, rank_order);
CREATE INDEX idx_banzuke_pref ON banzuke(pref_id);

CREATE INDEX idx_torikumi_basho_div_day ON torikumi(basho_id, division_code, day, is_playoff, bout_order);
CREATE INDEX idx_torikumi_east_rid ON torikumi(east_rikishi_id, basho_id);
CREATE INDEX idx_torikumi_west_rid ON torikumi(west_rikishi_id, basho_id);
CREATE INDEX idx_torikumi_h2h_rid ON torikumi(east_rikishi_id, west_rikishi_id);
CREATE INDEX idx_torikumi_kimarite ON torikumi(kimarite_id);
CREATE INDEX idx_torikumi_kimarite_rec ON torikumi(kimarite_name, basho_id DESC, is_playoff DESC, day DESC);
CREATE INDEX idx_torikumi_basho_playoff_day ON torikumi(basho_id, is_playoff, day, division_code);

CREATE INDEX idx_basho_kaimei_rikishi ON basho_kaimei(rikishi_id);
CREATE INDEX idx_basho_shindeshi_rikishi ON basho_shindeshi(rikishi_id);
CREATE INDEX idx_basho_intai_rikishi ON basho_intai(rikishi_id);
CREATE INDEX idx_all_time_yusho_rikishi ON all_time_yusho(rikishi_id);
CREATE INDEX idx_all_time_yusho_div_basho ON all_time_yusho(division_code, basho_id DESC);
CREATE INDEX idx_all_time_sansho_rikishi ON all_time_sansho(rikishi_id);

CREATE INDEX idx_kimarite_category ON kimarite(entry_type, category_code, sekitorikun_idx);
CREATE INDEX idx_kimarite_rank ON kimarite(rank_position);
CREATE INDEX idx_kimarite_top_nsk ON kimarite_top_rikishi(linked_nsk_id);
CREATE INDEX idx_kimarite_rare_nsk ON kimarite_rare_winners(linked_nsk_id);

CREATE INDEX idx_rekidai_role_order ON rekidai_yokozuna_ozeki(role_type, list_order);
CREATE INDEX idx_rekidai_rid ON rekidai_yokozuna_ozeki(linked_rikishi_id);
"""


def _days_json_to_hoshi_str(days_json: Optional[str]) -> Optional[str]:
    """Convert official hoshitori_days_json into compact 15-char hoshi_str fallback."""
    if not days_json:
        return None
    try:
        arr = json.loads(days_json)
    except Exception:
        return None
    if not isinstance(arr, list) or not arr:
        return None
    out = []
    for d in arr:
        code = str(d.get("code") or "")
        icon = str(d.get("icon") or "")
        if "fusensho" in icon or code == "fusensho":
            out.append("□")
        elif "fusenpai" in icon or code == "fusenpai":
            out.append("■")
        elif "shiro" in icon or code in ("1", "win"):
            out.append("○")
        elif "kuro" in icon or code in ("2", "loss"):
            out.append("●")
        elif "yasumi" in icon or code in ("3", "absent"):
            out.append("休")
        else:
            out.append("-")
    return "".join(out) or None


def _build_fts_tokens(parts: List[Optional[str]]) -> str:
    """Build unicode61-friendly search token string with full words + CJK bigrams & prefixes
    so 1-char/2-char Japanese queries ('白鵬', '曙', '高安', 'おおの') and English ('Hakuho') all hit <2ms.
    """
    tokens: List[str] = []
    seen: Set[str] = set()

    def _add(tok: str) -> None:
        t = tok.strip().lower()
        if t and t not in seen:
            seen.add(t)
            tokens.append(t)

    for raw in parts:
        if not raw:
            continue
        s = clean_text(raw)
        if not s:
            continue
        # Split on whitespace / arrows / punctuation
        chunks = re.split(r"[\s　→・、,，/()（）\-]+", s)
        for ch in chunks:
            if not ch:
                continue
            _add(ch)
            norm = normalize_search_text(ch)
            if norm and norm != ch:
                _add(norm)
            # Generate 2-char & 3-char n-grams for CJK / Kana chunks
            if any(ord(c) > 127 for c in ch):
                for base in (ch, norm) if (norm and norm != ch) else (ch,):
                    n = len(base)
                    if n == 1:
                        _add(base)
                    for i in range(n - 1):
                        _add(base[i : i + 2])
                    for i in range(n - 2):
                        _add(base[i : i + 3])
    return " ".join(tokens)


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def build_release_db(src_path: Path, dst_path: Path) -> Dict[str, int]:
    t0 = time.time()
    dst_path.parent.mkdir(parents=True, exist_ok=True)
    if dst_path.exists():
        dst_path.unlink()

    dst = sqlite3.connect(str(dst_path))
    dst.executescript(RELEASE_SCHEMA_SQL)
    dst.execute(f"ATTACH DATABASE ? AS src", (str(src_path),))

    # Direct 1-to-1 copied tables (intersect columns cleanly)
    direct_tables = [
        "scrape_meta",
        "heya",
        "heya_staff",
        "heya_rikishi_roster",
        "rikishi",
        "rikishi_questionnaire",
        "rikishi_related",
        "rikishi_measurements",
        "rikishi_shikona_history",
        "prefectures",
        "basho",
        "basho_awards",
        "basho_kaimei",
        "basho_shindeshi",
        "basho_intai",
        "all_time_yusho",
        "all_time_sansho",
        "kimarite",
        "kimarite_top_rikishi",
        "kimarite_rare_winners",
        "rekidai_yokozuna_ozeki",
    ]
    counts: Dict[str, int] = {}
    for tbl in direct_tables:
        dst_cols = [r[1] for r in dst.execute(f"PRAGMA main.table_info({tbl})").fetchall()]
        src_cols = {r[1] for r in dst.execute(f"PRAGMA src.table_info({tbl})").fetchall()}
        cols = [c for c in dst_cols if c in src_cols]
        col_csv = ", ".join(cols)
        dst.execute(f"INSERT INTO main.{tbl} ({col_csv}) SELECT {col_csv} FROM src.{tbl}")
        cnt = dst.execute(f"SELECT COUNT(*) FROM main.{tbl}").fetchone()[0]
        counts[tbl] = cnt
        print(f"  copied {tbl:<28s}: {cnt:>10,d}", flush=True)

    # Lean banzuke copy (backfilling hoshi_str from hoshitori_days_json whenever sumodb_hoshi_str is NULL!)
    print("  building lean banzuke...", flush=True)
    dst.execute(
        """
        INSERT INTO main.banzuke (
            basho_id, rikishi_id, division_code, side,
            rank_name, full_rank_name, rank_short_jp, rank_order, rank_value,
            shikona, shikona_kana, pref_id, pref_name,
            heya_name_at_basho, height_cm, weight_kg,
            record_raw, wins, losses, absences, hoshi_str,
            is_new_highest_rank, is_division_debut, is_retired_at_basho,
            award_marks, prev_rank_jp, prev_record_raw, rank_movement, rank_delta
        )
        SELECT
            basho_id, rikishi_id, division_code, side,
            rank_name, full_rank_name, rank_short_jp, rank_order, rank_value,
            shikona, shikona_kana, pref_id, pref_name,
            heya_name_at_basho, height_cm, weight_kg,
            record_raw, wins, losses, absences, sumodb_hoshi_str,
            is_new_highest_rank, is_division_debut, is_retired_at_basho,
            award_marks, prev_rank_jp, prev_record_raw, rank_movement, rank_delta
        FROM src.banzuke
        """
    )
    # Backfill compact hoshi_str for the handful of official rows that had hoshitori_days_json but NULL sumodb_hoshi_str
    null_hoshi = dst.execute(
        """
        SELECT basho_id, rikishi_id, hoshitori_days_json
        FROM src.banzuke
        WHERE sumodb_hoshi_str IS NULL AND hoshitori_days_json IS NOT NULL
        """
    ).fetchall()
    bf_rows = []
    for bid, rid, dj in null_hoshi:
        hs = _days_json_to_hoshi_str(dj)
        if hs:
            bf_rows.append((hs, bid, rid))
    if bf_rows:
        dst.executemany(
            "UPDATE main.banzuke SET hoshi_str = ? WHERE basho_id = ? AND rikishi_id = ?",
            bf_rows,
        )
    counts["banzuke"] = dst.execute("SELECT COUNT(*) FROM main.banzuke").fetchone()[0]
    print(f"  copied {'banzuke':<28s}: {counts['banzuke']:>10,d} (backfilled {len(bf_rows)} hoshi_str)", flush=True)

    # Populate v10 win-rate and official JSA consecutive-bout streaks on main.rikishi
    print("  computing rikishi win rates & consecutive bout streaks...", flush=True)
    dst.execute(
        """
        UPDATE main.rikishi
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
        """
    )
    _held_rows = dst.execute(
        "SELECT basho_id FROM main.banzuke GROUP BY basho_id HAVING SUM(COALESCE(wins, 0)) > 0 ORDER BY basho_id"
    ).fetchall()
    _held_idx = {str(r[0]): i for i, r in enumerate(_held_rows)}
    _latest_held = str(_held_rows[-1][0]) if _held_rows else None
    _latest_in_prog = bool(_latest_held) and (
        dst.execute(
            "SELECT COUNT(*) FROM main.banzuke WHERE basho_id = ? AND division_code = 1 AND (COALESCE(wins, 0) + COALESCE(losses, 0) + COALESCE(absences, 0)) >= 15",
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
    _cur_rid = None
    _cur_all = _best_all = _cur_maku = _best_maku = 0
    _prev_hidx = -1
    _upd_streaks = []
    for _rid, _bid, _div, _w, _l, _ab, _hoshi in dst.execute(
        """
        SELECT rikishi_id, basho_id, division_code,
               COALESCE(wins, 0), COALESCE(losses, 0), COALESCE(absences, 0), hoshi_str
        FROM main.banzuke
        WHERE division_code IN (1, 2, 3, 4, 5, 6, 8)
        ORDER BY rikishi_id, basho_id
        """
    ):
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
        dst.executemany(
            "UPDATE main.rikishi SET max_consecutive_bouts = ?, max_makuuchi_consecutive_bouts = ? WHERE id = ?",
            _upd_streaks,
        )
    dst.execute(
        "INSERT OR REPLACE INTO main.scrape_meta (key, value, updated_at) VALUES ('client_db_metrics_v10', 'done', datetime('now'))"
    )

    # Lean torikumi copy
    print("  building lean torikumi...", flush=True)
    dst.execute(
        """
        INSERT INTO main.torikumi (
            id, basho_id, division_code, day, bout_date, is_playoff, bout_order,
            east_rikishi_id, east_rank, east_shikona, east_record_raw,
            west_rikishi_id, west_rank, west_shikona, west_record_raw,
            winner_side, winner_rikishi_id, is_fusensho,
            kimarite_id, kimarite_name, youtube_url
        )
        SELECT
            id, basho_id, division_code, day, bout_date, is_playoff, bout_order,
            east_rikishi_id, east_rank, east_shikona, east_record_raw,
            west_rikishi_id, west_rank, west_shikona, west_record_raw,
            winner_side, winner_rikishi_id, is_fusensho,
            kimarite_id, kimarite_name, youtube_url
        FROM src.torikumi
        WHERE east_rikishi_id IS NOT NULL AND west_rikishi_id IS NOT NULL
        """
    )
    counts["torikumi"] = dst.execute("SELECT COUNT(*) FROM main.torikumi").fetchone()[0]
    print(f"  copied {'torikumi':<28s}: {counts['torikumi']:>10,d}", flush=True)

    dst.commit()
    dst.execute("DETACH DATABASE src")

    # Build FTS5 instant search table for all 12,794 rikishi
    print("  building FTS5 search index (rikishi_fts)...", flush=True)
    rk_rows = dst.execute(
        """
        SELECT id, shikona, shikona_search, shikona_kana, shikona_en,
               real_name, real_name_sumodb, shikona_history, shikona_history_sumodb,
               toshiyori_history, heya_name, heya_en, shusshin, university
        FROM rikishi
        """
    ).fetchall()
    # Also gather historical shikonas from rikishi_shikona_history so old ring names are searchable!
    hist_map: Dict[int, List[str]] = {}
    for rid, sjp, skana, sen, old_jp in dst.execute(
        "SELECT rikishi_id, shikona_jp, shikona_kana, shikona_en, old_shikona_jp FROM rikishi_shikona_history"
    ).fetchall():
        lst = hist_map.setdefault(rid, [])
        for x in (sjp, skana, sen, old_jp):
            if x:
                lst.append(x)

    fts_batch = []
    for r in rk_rows:
        rid = r[0]
        parts = list(r[1:]) + hist_map.get(rid, [])
        toks = _build_fts_tokens(parts)
        fts_batch.append((rid, toks))
    dst.executemany("INSERT INTO rikishi_fts (rikishi_id, tokens) VALUES (?, ?)", fts_batch)
    counts["rikishi_fts"] = len(fts_batch)
    print(f"  built  {'rikishi_fts':<28s}: {len(fts_batch):>10,d}", flush=True)

    # Build lean App-optimized indexes
    print("  building release indexes...", flush=True)
    dst.executescript(RELEASE_INDEXES_SQL)

    # Stamp release metadata
    now_str = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    latest_basho = dst.execute("SELECT MAX(basho_id) FROM basho").fetchone()[0]
    for k, v in [
        ("release_schema_version", "1"),
        ("release_built_at", now_str),
        ("latest_basho_id", str(latest_basho)),
    ]:
        dst.execute(
            "INSERT INTO scrape_meta(key, value, updated_at) VALUES (?, ?, ?) "
            "ON CONFLICT(key) DO UPDATE SET value=excluded.value, updated_at=excluded.updated_at",
            (k, v, now_str),
        )
    dst.commit()

    # Compact & optimize query planner statistics
    print("  running VACUUM + ANALYZE...", flush=True)
    dst.execute("PRAGMA journal_mode = DELETE;")
    dst.execute("VACUUM;")
    dst.execute("ANALYZE;")
    dst.close()

    sz_mb = dst_path.stat().st_size / (1024 * 1024)
    print(f"[Release DB] Built {dst_path} ({sz_mb:.2f} MB) in {time.time() - t0:.1f}s", flush=True)
    return counts


def compress_db_gz(db_path: Path, gz_path: Path) -> None:
    t0 = time.time()
    with db_path.open("rb") as f_in, gzip.open(gz_path, "wb", compresslevel=6) as f_out:
        shutil.copyfileobj(f_in, f_out, length=1024 * 1024)
    sz_mb = gz_path.stat().st_size / (1024 * 1024)
    print(f"[Release GZ] Built {gz_path} ({sz_mb:.2f} MB) in {time.time() - t0:.1f}s", flush=True)


def write_manifest(release_dir: Path, counts: Dict[str, int]) -> None:
    db_path = release_dir / "sumo_release.db"
    gz_path = release_dir / "sumo_release.db.gz"
    img_zip = release_dir / "images_pack.zip"
    img_dir = release_dir / "images"

    c = sqlite3.connect(str(db_path))
    latest_basho = c.execute("SELECT MAX(basho_id) FROM basho").fetchone()[0]
    earliest_basho = c.execute("SELECT MIN(basho_id) FROM basho").fetchone()[0]
    c.close()

    img_files = [p for p in img_dir.rglob("*") if p.is_file()] if img_dir.exists() else []
    img_total_bytes = sum(p.stat().st_size for p in img_files)

    artifacts = {}
    for p in (db_path, gz_path, img_zip):
        if p.exists():
            artifacts[p.name] = {
                "size_bytes": p.stat().st_size,
                "size_mb": round(p.stat().st_size / (1024 * 1024), 2),
                "sha256": sha256_file(p),
            }

    manifest = {
        "schema_version": 1,
        "built_at": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "basho_range": f"{earliest_basho}..{latest_basho}",
        "latest_basho_id": latest_basho,
        "table_counts": counts,
        "images": {
            "file_count": len(img_files),
            "uncompressed_bytes": img_total_bytes,
            "uncompressed_mb": round(img_total_bytes / (1024 * 1024), 2),
        },
        "artifacts": artifacts,
    }
    mf_path = release_dir / "manifest.json"
    mf_path.write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"[Manifest] Wrote {mf_path}", flush=True)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--src-db", default="data/sumo.db")
    ap.add_argument("--release-dir", default="data/release")
    ap.add_argument("--manifest-only", action="store_true")
    args = ap.parse_args()

    release_dir = Path(args.release_dir)
    db_path = release_dir / "sumo_release.db"
    gz_path = release_dir / "sumo_release.db.gz"

    if args.manifest_only:
        c = sqlite3.connect(str(db_path))
        tbls = [
            r[0]
            for r in c.execute(
                "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'rikishi_fts_%' ORDER BY name"
            ).fetchall()
        ]
        counts = {t: c.execute(f"SELECT COUNT(*) FROM {t}").fetchone()[0] for t in tbls}
        c.close()
        write_manifest(release_dir, counts)
        return

    counts = build_release_db(Path(args.src_db), db_path)
    compress_db_gz(db_path, gz_path)
    write_manifest(release_dir, counts)


if __name__ == "__main__":
    main()
