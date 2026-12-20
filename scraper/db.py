"""SQLite database initialization and schema for GrandSumo."""
from __future__ import annotations

import sqlite3
from datetime import datetime, timezone
from pathlib import Path

SCHEMA_SQL = """
PRAGMA foreign_keys = ON;

-- 1. Metadata table for sync versioning & scrape audit
CREATE TABLE IF NOT EXISTS scrape_meta (
    key TEXT PRIMARY KEY,
    value TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

-- 2. Heya (Sumo Stables)
CREATE TABLE IF NOT EXISTS heya (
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

-- 3. Heya Staff (All non-rikishi members: 師匠 / 年寄 / 若者頭 / 世話人 / 行司 / 呼出 / 床山)
--    Combines complete fields from both the Heya detail page AND each member's official profile page.
CREATE TABLE IF NOT EXISTS heya_staff (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    heya_id INTEGER NOT NULL REFERENCES heya(heya_id),
    role TEXT NOT NULL,                  -- shisho, toshiyori, wakamonogashira, sewanin, gyoji, yobidashi, tokoyama
    role_jp TEXT NOT NULL,               -- 師匠, 年寄, 若者頭, 世話人, 行司, 呼出, 床山
    sort_order INTEGER NOT NULL,

    -- Official cross-page link identity
    official_profile_type TEXT,          -- oyakata, gyoji, yobidashi, tokoyama, or NULL
    official_profile_id INTEGER,         -- Official ID in /Oyakata/profile/{id}/ or /Profile/{type}/{id}/
    official_profile_url TEXT,           -- Relative URL on sumo.or.jp

    -- Core identity & profile info
    name TEXT NOT NULL,
    name_kana TEXT,
    title_grade TEXT,                    -- <年寄>/<委員>/<主任>/<参与>/<理事> or 立行司/幕下行司/幕内呼出/二等床山 etc.
    real_name TEXT,
    birth_date_raw TEXT,
    birth_date TEXT,                     -- ISO YYYY-MM-DD
    shusshin TEXT,                       -- Most detailed birthplace (city/prefecture from profile page if available)
    shusshin_heya_page TEXT,             -- Birthplace shown on heya page (for provenance)
    debut_raw TEXT,                      -- 初土俵原文
    debut_basho TEXT,                    -- Standard YYYYMM
    hired_date_raw TEXT,                 -- 採用年月原文 (gyoji/yobidashi/tokoyama profile page)
    hired_date TEXT,                     -- Standard YYYY-MM
    name_history TEXT,                   -- 年寄名履歴 / 行司名履歴 / 呼出名履歴 / 床山名履歴
    photo_url TEXT,                      -- Official portrait relative URL
    photo_local_path TEXT,               -- Local archived file under data/

    -- Former rikishi career fields (for 師匠 / 年寄 / 若者頭 / 世話人)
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

    -- Safety net: captures ANY additional unexpected <th> fields without data loss
    extra_fields_json TEXT,

    -- Future cross-link to rikishi table (populated after Phase 2 rikishi scrape)
    linked_rikishi_nsk_id INTEGER,

    updated_at TEXT NOT NULL,
    UNIQUE(heya_id, role, name)
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_heya_staff_official_profile
    ON heya_staff(official_profile_type, official_profile_id)
    WHERE official_profile_type IS NOT NULL AND official_profile_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_heya_staff_heya_role
    ON heya_staff(heya_id, role, sort_order);

-- 4. Heya Rikishi Roster (Current active roster listed on each Heya page, preserving all links)
CREATE TABLE IF NOT EXISTS heya_rikishi_roster (
    heya_id INTEGER NOT NULL REFERENCES heya(heya_id),
    nsk_id INTEGER NOT NULL,             -- Foreign key target for rikishi.nsk_id (Phase 2)
    division TEXT NOT NULL,              -- 幕内, 十両, 幕下, 三段目, 序二段, 序ノ口, 番付外, 新弟子
    division_code INTEGER,               -- 1..6 parsed from hoshitori link, NULL for 番付外/新弟子
    side_code INTEGER,                   -- 1=East, 2=West parsed from hoshitori link
    rank_name TEXT NOT NULL,             -- e.g. 西関脇, 東前頭四枚目, 番付外, 新弟子
    shikona TEXT NOT NULL,
    shikona_kana TEXT,
    profile_url TEXT NOT NULL,           -- /ResultRikishiData/profile/{nsk_id}/
    hoshitori_url TEXT,                  -- /ResultData/hoshitori/{div}/{side}/
    sort_order INTEGER NOT NULL,
    updated_at TEXT NOT NULL,
    PRIMARY KEY (heya_id, nsk_id)
);

CREATE INDEX IF NOT EXISTS idx_heya_rikishi_roster_nsk
    ON heya_rikishi_roster(nsk_id);

-- 5. Rikishi Master Table (Official-first, decoupled internal PK for seamless Phase 5 sumo-api.com merge)
CREATE TABLE IF NOT EXISTS rikishi (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    nsk_id INTEGER UNIQUE,               -- Official sumo.or.jp ID (1..~4419); NULL only for pre-NSK historical wrestlers
    sumo_api_id INTEGER UNIQUE,          -- Reserved for Phase 5 sumo-api.com merge
    sumodb_id INTEGER UNIQUE,            -- Reserved for Phase 5 SumoDB cross-reference
    data_source TEXT NOT NULL DEFAULT 'official',  -- official | sumo_api | merged
    official_profile_url TEXT,           -- /ResultRikishiData/profile/{nsk_id}/
    is_retired INTEGER NOT NULL DEFAULT 0,

    -- Names & Search
    shikona TEXT NOT NULL,               -- Full shikona (e.g. 豊昇龍 智勝)
    shikona_search TEXT,                 -- Variant-normalized & space-stripped search key
    shikona_kana TEXT,                   -- Full furigana (e.g. ほうしょうりゅう ともかつ)
    shikona_en TEXT,                     -- Reserved for Phase 5 sumo-api.com
    current_rank TEXT,                   -- Shown on active profile header (e.g. 西横綱)
    real_name TEXT,
    shikona_history TEXT,                -- e.g. 貴花田 → 貴ノ花 → 貴乃花

    -- Stable link (FK + raw URL preserved)
    heya_id INTEGER REFERENCES heya(heya_id),
    heya_name TEXT,
    heya_url TEXT,                       -- /ResultRikishiDataSumoBeya/detail/{heya_id}/

    -- Bio & Physical
    birth_date_raw TEXT,
    birth_date TEXT,                     -- ISO YYYY-MM-DD
    shusshin TEXT,
    height_cm REAL,
    weight_kg REAL,
    tokuiwaza TEXT,

    -- Milestones & Retirement
    debut_raw TEXT,
    debut_basho TEXT,                    -- Standard YYYYMM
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
    intai_raw TEXT,
    intai_basho TEXT,                    -- Standard YYYYMM

    -- Official portraits
    photo_url TEXT,                      -- /img/sumo_data/rikishi/270x474/{code}.jpg
    photo_local_path TEXT,               -- images/rikishi/270x474/{code}.jpg
    thumb_url TEXT,                      -- /img/sumo_data/rikishi/60x60/{code}.jpg
    thumb_local_path TEXT,

    -- Career stats & 10 official awards (including kinboshi)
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
    record_as_of TEXT,                   -- e.g. ※令和八年十一月場所:千秋楽時点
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

    -- Rich JSON payloads & safety-net lossless capture
    kimarite_tendency_json TEXT,         -- Past 6 basho kimarite pie data + summary
    special_pages_json TEXT,             -- [{title, url}] for /IrohaKyokaiInformation/detail?id=...
    youtube_videos_json TEXT,            -- [embed_url, ...]
    extra_links_json TEXT,               -- Safety net: any other non-anchor links in mainContent
    extra_fields_json TEXT,              -- Safety net: any unexpected <th> or <h3> sections

    updated_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_rikishi_heya ON rikishi(heya_id);
CREATE INDEX IF NOT EXISTS idx_rikishi_retired ON rikishi(is_retired);
CREATE INDEX IF NOT EXISTS idx_rikishi_search ON rikishi(shikona_search);
CREATE INDEX IF NOT EXISTS idx_rikishi_birth_debut ON rikishi(birth_date, debut_basho);

-- 6. Rikishi Official Questionnaire (力士アンケート, 9 Q&As for active sekitori)
CREATE TABLE IF NOT EXISTS rikishi_questionnaire (
    nsk_id INTEGER NOT NULL REFERENCES rikishi(nsk_id) ON DELETE CASCADE,
    sort_order INTEGER NOT NULL,
    question TEXT NOT NULL,
    answer TEXT NOT NULL,
    PRIMARY KEY (nsk_id, sort_order)
);

-- 7. Rikishi Embedded Historical Hoshitori (過去の星取表 from var dayResult JSON)
CREATE TABLE IF NOT EXISTS rikishi_hoshitori (
    nsk_id INTEGER NOT NULL REFERENCES rikishi(nsk_id) ON DELETE CASCADE,
    basho_order INTEGER NOT NULL,        -- 1 = most recent basho
    basho_name_raw TEXT NOT NULL,
    basho_id TEXT,                       -- Standard YYYYMM
    rank_name TEXT,
    shikona_at_basho TEXT,
    record_raw TEXT,
    wins INTEGER,
    losses INTEGER,
    absences INTEGER,
    prize TEXT,
    days_json TEXT NOT NULL,             -- [{day, icon, code, opponent}]
    PRIMARY KEY (nsk_id, basho_order)
);

CREATE INDEX IF NOT EXISTS idx_rikishi_hoshitori_basho ON rikishi_hoshitori(basho_id);

-- 8. Rikishi Related Links (関連力士: 同部屋主力 / 同出身地 / 同年生, preserving all cross-links)
CREATE TABLE IF NOT EXISTS rikishi_related (
    source_nsk_id INTEGER NOT NULL REFERENCES rikishi(nsk_id) ON DELETE CASCADE,
    relation_type TEXT NOT NULL,         -- same_heya | same_shusshin | same_birth_year | other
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

CREATE INDEX IF NOT EXISTS idx_rikishi_related_target ON rikishi_related(target_nsk_id);

-- 9. Scan state tracker for resumable full ID range scans (1..max_id)
CREATE TABLE IF NOT EXISTS rikishi_scan_state (
    nsk_id INTEGER PRIMARY KEY,
    status TEXT NOT NULL,                -- valid | empty | error
    http_status INTEGER,
    title TEXT,
    updated_at TEXT NOT NULL
);

-- 10. Official Prefecture / Country Dictionary (from banzuke pref_id links)
CREATE TABLE IF NOT EXISTS prefectures (
    pref_id INTEGER PRIMARY KEY,
    name TEXT NOT NULL,
    search_url TEXT NOT NULL
);

-- 11. Basho Master Table (2013/01..2026/11 official, extensible to 1958+ in Phase 5)
CREATE TABLE IF NOT EXISTS basho (
    basho_id TEXT PRIMARY KEY,           -- Standard YYYYMM (e.g. 202611)
    official_basho_id INTEGER UNIQUE,    -- Official sumo.or.jp numeric ID (556..638)
    year INTEGER NOT NULL,
    month INTEGER NOT NULL,
    name_jp TEXT NOT NULL,               -- e.g. 令和八年十一月場所
    data_source TEXT NOT NULL DEFAULT 'official',
    torikumi_pdfs_json TEXT,             -- {"1": "/pdf/...", ..., "15": "/pdf/..."}
    updated_at TEXT NOT NULL
);

-- 12. Basho Champions & Special Prizes (各段の優勝力士・三賞力士)
CREATE TABLE IF NOT EXISTS basho_awards (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    basho_id TEXT NOT NULL REFERENCES basho(basho_id) ON DELETE CASCADE,
    award_category TEXT NOT NULL,        -- yusho | sansho
    award_name TEXT NOT NULL,            -- 幕内優勝..序ノ口優勝, 殊勲賞, 敢闘賞, 技能賞
    division_code INTEGER,               -- 1..6
    sort_order INTEGER NOT NULL,
    nsk_id INTEGER,                      -- Official rikishi ID (nullable for edge cases)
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
    detail_raw TEXT,
    UNIQUE(basho_id, award_category, award_name, sort_order)
);

CREATE INDEX IF NOT EXISTS idx_basho_awards_nsk ON basho_awards(nsk_id);

-- 13. Historical Banzuke + Merged Hoshitori Final Results (All 6 divisions, 2013..2026)
CREATE TABLE IF NOT EXISTS banzuke (
    basho_id TEXT NOT NULL REFERENCES basho(basho_id) ON DELETE CASCADE,
    nsk_id INTEGER NOT NULL,             -- Official rikishi ID
    division_code INTEGER NOT NULL,      -- 1=幕内, 2=十両, 3=幕下, 4=三段目, 5=序二段, 6=序ノ口
    division_name TEXT NOT NULL,
    side TEXT NOT NULL,                  -- east | west
    rank_name TEXT NOT NULL,             -- e.g. 横綱, 前頭筆頭, 幕下二十枚目
    full_rank_name TEXT NOT NULL,        -- e.g. 東横綱, 西前頭筆頭
    rank_order INTEGER NOT NULL,         -- 1..N row order within division
    shikona TEXT NOT NULL,
    shikona_kana TEXT,                   -- Present on divisions 3..6 banzuke
    pref_id INTEGER REFERENCES prefectures(pref_id),
    pref_name TEXT,
    pref_url TEXT,                       -- /ResultRikishiData/search?pref_id={id}
    profile_url TEXT NOT NULL,           -- /ResultRikishiData/profile/{nsk_id}/
    thumb_url TEXT,                      -- 60x60 thumbnail URL (divisions 1..2)
    -- Populated from official hoshitori pages:
    record_raw TEXT,                     -- e.g. 13勝2敗, 0勝0敗7休
    wins INTEGER,
    losses INTEGER,
    absences INTEGER,
    hoshitori_days_json TEXT,            -- [{day, icon, alt, code, opponent}]
    updated_at TEXT NOT NULL,
    PRIMARY KEY (basho_id, nsk_id)
);

CREATE INDEX IF NOT EXISTS idx_banzuke_nsk ON banzuke(nsk_id, basho_id);
CREATE INDEX IF NOT EXISTS idx_banzuke_div ON banzuke(basho_id, division_code, rank_order);
CREATE INDEX IF NOT EXISTS idx_banzuke_pref ON banzuke(pref_id);

-- 14. Daily Torikumi Bouts + Playoffs (All 6 divisions, Days 1..15, 2013..2026)
CREATE TABLE IF NOT EXISTS torikumi (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    basho_id TEXT NOT NULL REFERENCES basho(basho_id) ON DELETE CASCADE,
    official_basho_id INTEGER NOT NULL,
    division_code INTEGER NOT NULL,      -- 1..6
    division_name TEXT NOT NULL,
    day INTEGER NOT NULL,                -- 1..15
    is_playoff INTEGER NOT NULL DEFAULT 0, -- 0=regular bout, 1=優勝決定戦
    bout_order INTEGER NOT NULL,         -- 1..N within (basho, division, day, is_playoff)
    east_nsk_id INTEGER,
    east_profile_url TEXT,
    east_rank TEXT,
    east_shikona TEXT NOT NULL,
    east_record_raw TEXT,
    east_result_icon TEXT,
    east_result_alt TEXT,
    west_nsk_id INTEGER,
    west_profile_url TEXT,
    west_rank TEXT,
    west_shikona TEXT NOT NULL,
    west_record_raw TEXT,
    west_result_icon TEXT,
    west_result_alt TEXT,
    winner_side TEXT,                    -- east | west | draw | none
    winner_nsk_id INTEGER,
    is_fusensho INTEGER NOT NULL DEFAULT 0,
    kimarite_id INTEGER,                 -- Official ID from getTechnic(id), links to 82-kimarite table
    kimarite_name TEXT,
    pdf_url TEXT,                        -- Official daily torikumi PDF link
    updated_at TEXT NOT NULL,
    UNIQUE(basho_id, division_code, day, is_playoff, bout_order)
);

CREATE INDEX IF NOT EXISTS idx_torikumi_basho_div_day ON torikumi(basho_id, division_code, day);
CREATE INDEX IF NOT EXISTS idx_torikumi_east ON torikumi(east_nsk_id, basho_id);
CREATE INDEX IF NOT EXISTS idx_torikumi_west ON torikumi(west_nsk_id, basho_id);
CREATE INDEX IF NOT EXISTS idx_torikumi_kimarite ON torikumi(kimarite_id);
CREATE INDEX IF NOT EXISTS idx_torikumi_h2h ON torikumi(east_nsk_id, west_nsk_id);

-- 15. Phase 3 resumable task tracker
CREATE TABLE IF NOT EXISTS daicho_scan_state (
    task_key TEXT PRIMARY KEY,
    status TEXT NOT NULL,                -- done | error
    item_count INTEGER NOT NULL DEFAULT 0,
    note TEXT,
    updated_at TEXT NOT NULL
);

-- 16. Official Kimarite Encyclopedia (82 Kimarite + 5 Higi + 8 Kinjite + 5 Basic Sumo Terms = 100 entries)
--     Unifies /Kimarite/show/, /Kimarite/detail/{1..87}/, /IrohaKnowledge/sekitorikun82/,
--     /js/sekitorikun/CommonKimariteNew.js, and /js/kimarite.js (links directly to torikumi.kimarite_id).
CREATE TABLE IF NOT EXISTS kimarite (
    sekitorikun_idx INTEGER PRIMARY KEY, -- 0..99 index in official CommonKimariteNew.js KimariteTBL
    detail_id INTEGER UNIQUE,            -- 1..87 in /Kimarite/detail/{id}/ (NULL for kinjite/terms 87..99)
    torikumi_kimarite_id INTEGER UNIQUE, -- Official ID from getTechnic(id) matching torikumi.kimarite_id
    entry_type TEXT NOT NULL,            -- kimarite | higi | kinjite | term
    category_code INTEGER NOT NULL,      -- 0=基本技, 1=投げ手, 2=掛け手, 3=反り手, 4=捻り手, 5=特殊技, 6=勝負結果(非技), 7=禁じ手(反則), 8=用語解説
    category_jp TEXT NOT NULL,           -- 基本技, 投げ手, 掛け手, 反り手, 捻り手, 特殊技, 勝負結果, 禁じ手（反則）, 用語解説
    name TEXT NOT NULL,                  -- Canonical NFC Japanese name (e.g. 寄り切り)
    name_search TEXT,                    -- Normalized search key
    kana TEXT NOT NULL,                  -- Full hiragana reading (e.g. よりきり)
    ruby_html TEXT,                      -- Official <ruby> markup from CommonKimariteNew.js
    description_jp TEXT,                 -- Official detailed Japanese explanation from /Kimarite/detail/{id}/
    official_url TEXT,                   -- /Kimarite/detail/{id}/ or /IrohaKnowledge/sekitorikun82/

    -- Official 2013..2026 ranking stats from /Kimarite/show/#rank & detail page
    rank_position INTEGER,               -- 1..87
    official_count INTEGER,              -- Official occurrence count in ranking period
    official_ratio_pct REAL,             -- Official percentage (e.g. 24.9)
    ranking_period_raw TEXT,             -- e.g. 期間：平成二十五年一月場所～令和八年十一月場所千秋楽

    -- Official real photo + thumbnail (/img/kimarite/) & Sekitorikun 2-step cartoon GIFs
    photo_url TEXT,
    photo_local_path TEXT,
    thumb_url TEXT,
    thumb_local_path TEXT,
    illust_text_url TEXT,                -- /img/sekitorikun/kimarite/new/{IMG1}
    illust_text_local_path TEXT,
    illust_action_url TEXT,              -- /img/sekitorikun/kimarite/new/{IMG2}
    illust_action_local_path TEXT,

    -- Safety-net lossless capture
    extra_fields_json TEXT,
    extra_links_json TEXT,
    updated_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_kimarite_category ON kimarite(entry_type, category_code, sekitorikun_idx);
CREATE INDEX IF NOT EXISTS idx_kimarite_rank ON kimarite(rank_position);

-- 17. Top Rikishi per Kimarite (「○○の多い力士」 from /Kimarite/detail/{id}/)
CREATE TABLE IF NOT EXISTS kimarite_top_rikishi (
    detail_id INTEGER NOT NULL REFERENCES kimarite(detail_id) ON DELETE CASCADE,
    sort_order INTEGER NOT NULL,
    rank_label TEXT,                     -- e.g. 西前頭四枚目, 元関脇
    shikona TEXT NOT NULL,
    intai_note TEXT,                     -- e.g. 令和三年五月場所引退
    win_count INTEGER NOT NULL,
    linked_nsk_id INTEGER,               -- Auto-matched to rikishi.nsk_id for offline navigation
    PRIMARY KEY (detail_id, sort_order)
);

CREATE INDEX IF NOT EXISTS idx_kimarite_top_nsk ON kimarite_top_rikishi(linked_nsk_id);

-- 17b. Rare Kimarite Winning Bouts (「○○で勝った力士」 shown for rare kimarite on /Kimarite/detail/{id}/)
CREATE TABLE IF NOT EXISTS kimarite_rare_winners (
    detail_id INTEGER NOT NULL REFERENCES kimarite(detail_id) ON DELETE CASCADE,
    sort_order INTEGER NOT NULL,
    bout_date_raw TEXT NOT NULL,         -- e.g. 令和四年九月場所 十一日目
    basho_id TEXT,                       -- Standard YYYYMM
    day INTEGER,                         -- 1..15 (初日=1, 中日=8, 千秋楽=15)
    rank_at_bout TEXT,
    shikona_at_bout TEXT NOT NULL,
    current_rank TEXT,
    current_shikona TEXT,
    intai_note TEXT,
    linked_nsk_id INTEGER,
    PRIMARY KEY (detail_id, sort_order)
);

CREATE INDEX IF NOT EXISTS idx_kimarite_rare_nsk ON kimarite_rare_winners(linked_nsk_id);
CREATE INDEX IF NOT EXISTS idx_kimarite_rare_basho ON kimarite_rare_winners(basho_id, day);

-- 18. Historical Yokozuna & Ozeki (歴代横綱 75名 + 歴代大関昭和以降 53名 = 128名)
--     Combines /Yokozuna/yokozuna/, /Yokozuna/ozeki/, and all /Yokozuna/profile/{profile_id}/ pages.
CREATE TABLE IF NOT EXISTS rekidai_yokozuna_ozeki (
    profile_id INTEGER PRIMARY KEY,      -- Official ID in /Yokozuna/profile/{profile_id}/
    role_type TEXT NOT NULL,             -- yokozuna | ozeki
    list_order INTEGER NOT NULL,         -- Order shown on official list page (1..75 for yokozuna, 1..53 for ozeki)
    generation INTEGER,                  -- 1..75 for yokozuna, NULL for ozeki
    generation_label TEXT,               -- 初代, 第2代..第75代, or 大関
    era_group TEXT,                      -- edo | meiji | taisho | showa | heisei | reiwa
    official_url TEXT NOT NULL,          -- /Yokozuna/profile/{profile_id}/

    -- Identity & Names
    shikona TEXT NOT NULL,
    shikona_search TEXT,
    shikona_kana TEXT,
    ruby_html TEXT,
    real_name TEXT,
    shikona_history TEXT,

    -- Stable & Bio
    heya_name TEXT,
    linked_heya_id INTEGER REFERENCES heya(heya_id),
    tenure_raw TEXT,                     -- 横綱在位 / 大関在位 (detail page)
    tenure_list_raw TEXT,                -- 在位 text on list page (may hold multi-stint ozeki ranges)
    birth_date_raw TEXT,
    birth_date TEXT,                     -- ISO YYYY-MM-DD (supports Edo & modern eras)
    shusshin TEXT,
    height_cm REAL,
    weight_kg REAL,
    tokuiwaza TEXT,

    -- Portraits (reuses rikishi images where official URL overlaps, archives historical /images/yokozuna/*)
    thumb_url TEXT,
    thumb_local_path TEXT,
    photo_url TEXT,
    photo_local_path TEXT,

    -- Records & 10 Official Awards
    list_yusho_count INTEGER,            -- 優勝 count shown on list page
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
    rank_record_label TEXT,              -- e.g. 大関戦歴 or 横綱戦歴 if present
    rank_record_raw TEXT,                -- e.g. 82勝43敗18休（13場所）
    osaka_makuuchi_record_raw TEXT,      -- 幕内戦歴（大阪） for 4 historic Osaka-sumo Yokozuna

    -- Banzuke Progression Milestones (番付推移)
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
    re_ozeki_promo_raw TEXT,             -- 再大関 milestone for returning Ozeki
    re_ozeki_promo_basho TEXT,
    yokozuna_promo_raw TEXT,
    yokozuna_promo_basho TEXT,
    intai_raw TEXT,
    intai_basho TEXT,

    -- Cross-page navigation links & media
    prev_profile_id INTEGER,
    prev_profile_url TEXT,
    prev_label TEXT,
    next_profile_id INTEGER,
    next_profile_url TEXT,
    next_label TEXT,
    back_list_url TEXT,
    special_pages_json TEXT,             -- [{title, url}] for 横綱/大関 誕生時の特別ページ
    youtube_videos_json TEXT,
    linked_rikishi_nsk_id INTEGER,       -- Auto-matched to rikishi.nsk_id for offline App jump

    -- Safety-net lossless capture
    extra_fields_json TEXT,
    extra_links_json TEXT,
    updated_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_rekidai_role_order ON rekidai_yokozuna_ozeki(role_type, list_order);
CREATE INDEX IF NOT EXISTS idx_rekidai_nsk ON rekidai_yokozuna_ozeki(linked_rikishi_nsk_id);
CREATE INDEX IF NOT EXISTS idx_rekidai_heya ON rekidai_yokozuna_ozeki(linked_heya_id);

-- =============================================================================
-- PHASE 5 TABLES: 3-Source Unified History (sumo.or.jp + SumoDB + sumo-api.com)
-- =============================================================================

-- 19. Rikishi Historical Measurements (height/weight timeline from sumo-api + SumoDB)
CREATE TABLE IF NOT EXISTS rikishi_measurements (
    rikishi_id INTEGER NOT NULL REFERENCES rikishi(id) ON DELETE CASCADE,
    basho_id TEXT NOT NULL,
    height_cm REAL,
    weight_kg REAL,
    data_source TEXT NOT NULL,           -- sumo_api | sumodb | merged
    PRIMARY KEY (rikishi_id, basho_id)
);

CREATE INDEX IF NOT EXISTS idx_rikishi_meas_basho ON rikishi_measurements(basho_id);

-- 20. Rikishi Shikona Change History (merged from sumo-api + SumoDB kaimei/profile)
CREATE TABLE IF NOT EXISTS rikishi_shikona_history (
    rikishi_id INTEGER NOT NULL REFERENCES rikishi(id) ON DELETE CASCADE,
    basho_id TEXT NOT NULL,
    shikona_jp TEXT,
    shikona_kana TEXT,
    shikona_en TEXT,
    old_shikona_jp TEXT,
    data_source TEXT NOT NULL,           -- sumo_api | sumodb | merged
    PRIMARY KEY (rikishi_id, basho_id)
);

CREATE INDEX IF NOT EXISTS idx_rikishi_shikona_hist_basho ON rikishi_shikona_history(basho_id);

-- 21. Per-Basho Kaimei (改名力士一覧 from SumoDB Banzuke.aspx)
CREATE TABLE IF NOT EXISTS basho_kaimei (
    basho_id TEXT NOT NULL REFERENCES basho(basho_id) ON DELETE CASCADE,
    sort_order INTEGER NOT NULL,
    rank_jp TEXT,
    sumodb_id INTEGER,
    rikishi_id INTEGER REFERENCES rikishi(id),
    new_shikona TEXT NOT NULL,
    kana TEXT,
    old_shikona TEXT,
    PRIMARY KEY (basho_id, sort_order)
);

CREATE INDEX IF NOT EXISTS idx_basho_kaimei_rikishi ON basho_kaimei(rikishi_id);

-- 22. Per-Basho Shindeshi (新弟子一覧 from SumoDB Banzuke.aspx)
CREATE TABLE IF NOT EXISTS basho_shindeshi (
    basho_id TEXT NOT NULL REFERENCES basho(basho_id) ON DELETE CASCADE,
    sort_order INTEGER NOT NULL,
    sumodb_id INTEGER,
    rikishi_id INTEGER REFERENCES rikishi(id),
    shikona TEXT NOT NULL,
    kana TEXT,
    heya_name TEXT,
    shusshin TEXT,
    birth_date_raw TEXT,
    birth_date TEXT,
    PRIMARY KEY (basho_id, sort_order)
);

CREATE INDEX IF NOT EXISTS idx_basho_shindeshi_rikishi ON basho_shindeshi(rikishi_id);

-- 23. Per-Basho Intai (引退力士一覧 from SumoDB Banzuke.aspx)
CREATE TABLE IF NOT EXISTS basho_intai (
    basho_id TEXT NOT NULL REFERENCES basho(basho_id) ON DELETE CASCADE,
    sort_order INTEGER NOT NULL,
    rank_jp TEXT,
    sumodb_id INTEGER,
    rikishi_id INTEGER REFERENCES rikishi(id),
    shikona TEXT NOT NULL,
    kana TEXT,
    heya_name TEXT,
    shusshin TEXT,
    birth_date_raw TEXT,
    birth_date TEXT,
    highest_rank TEXT,
    PRIMARY KEY (basho_id, sort_order)
);

CREATE INDEX IF NOT EXISTS idx_basho_intai_rikishi ON basho_intai(rikishi_id);

-- 24. All-Time Division Yusho (1757..2026 from SumoDB Yusho.aspx)
CREATE TABLE IF NOT EXISTS all_time_yusho (
    basho_id TEXT NOT NULL,
    basho_label TEXT NOT NULL,
    division_code INTEGER NOT NULL,      -- 1..6
    division_name TEXT NOT NULL,
    sort_order INTEGER NOT NULL DEFAULT 1,
    sumodb_id INTEGER,
    rikishi_id INTEGER REFERENCES rikishi(id),
    rank_jp TEXT,
    shikona TEXT NOT NULL,
    yusho_count_note TEXT,               -- e.g. 7回目
    record_raw TEXT,
    has_playoff INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (basho_id, division_code, sort_order)
);

CREATE INDEX IF NOT EXISTS idx_all_time_yusho_rikishi ON all_time_yusho(rikishi_id);
CREATE INDEX IF NOT EXISTS idx_all_time_yusho_sumodb ON all_time_yusho(sumodb_id);

-- 25. All-Time Sansho Special Prizes (1947..2026 from SumoDB Sansho.aspx)
CREATE TABLE IF NOT EXISTS all_time_sansho (
    basho_id TEXT NOT NULL,
    basho_label TEXT NOT NULL,
    award_name TEXT NOT NULL,            -- 技能賞 | 殊勲賞 | 敢闘賞
    sort_order INTEGER NOT NULL,
    sumodb_id INTEGER,
    rikishi_id INTEGER REFERENCES rikishi(id),
    rank_jp TEXT,
    shikona TEXT NOT NULL,
    award_count_note TEXT,               -- e.g. 2回目
    display_text TEXT,
    PRIMARY KEY (basho_id, award_name, sort_order)
);

CREATE INDEX IF NOT EXISTS idx_all_time_sansho_rikishi ON all_time_sansho(rikishi_id);
CREATE INDEX IF NOT EXISTS idx_all_time_sansho_sumodb ON all_time_sansho(sumodb_id);

-- 26. Phase 5 resumable task tracker
CREATE TABLE IF NOT EXISTS phase5_scan_state (
    task_key TEXT PRIMARY KEY,
    status TEXT NOT NULL,                -- done | error | skipped
    item_count INTEGER NOT NULL DEFAULT 0,
    note TEXT,
    updated_at TEXT NOT NULL
);
"""


def now_iso() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def get_connection(db_path: Path) -> sqlite3.Connection:
    db_path.parent.mkdir(parents=True, exist_ok=True)
    conn = sqlite3.connect(str(db_path))
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA journal_mode = WAL;")
    conn.execute("PRAGMA synchronous = NORMAL;")
    conn.executescript(SCHEMA_SQL)
    _ensure_migrations(conn)
    return conn


def _ensure_migrations(conn: sqlite3.Connection) -> None:
    """Idempotently add newly promoted columns and upgrade banzuke/torikumi for 3-source history."""
    migrations = {
        "rikishi": [
            ("university", "TEXT"),
            ("real_name_sumodb", "TEXT"),
            ("shikona_history_sumodb", "TEXT"),
            ("toshiyori_history", "TEXT"),
            ("heya_en", "TEXT"),
            ("shusshin_en", "TEXT"),
            ("current_rank_en", "TEXT"),
            ("highest_rank_sumodb", "TEXT"),
            ("highest_rank_basho", "TEXT"),
            ("sumodb_career_breakdown_json", "TEXT"),
            ("jun_yusho_makuuchi", "INTEGER"),
            ("sumodb_photo_url", "TEXT"),
            ("sumodb_photo_local_path", "TEXT"),
            ("tegata_url", "TEXT"),
            ("tegata_local_path", "TEXT"),
            ("sumodb_extra_fields_json", "TEXT"),
            ("sumodb_scraped_at", "TEXT"),
        ],
        "basho": [
            ("sumodb_label", "TEXT"),
            ("venue_jp", "TEXT"),
            ("venue_en", "TEXT"),
            ("start_date", "TEXT"),
            ("end_date", "TEXT"),
            ("date_range_jp", "TEXT"),
        ],
        "rekidai_yokozuna_ozeki": [
            ("osaka_makuuchi_record_raw", "TEXT"),
            ("re_ozeki_promo_raw", "TEXT"),
            ("re_ozeki_promo_basho", "TEXT"),
            ("special_pages_json", "TEXT"),
            ("sumodb_id", "INTEGER"),
            ("linked_rikishi_id", "INTEGER"),
        ],
        "kimarite": [
            ("romaji", "TEXT"),
        ],
    }
    for table, cols in migrations.items():
        existing = {r[1] for r in conn.execute(f"PRAGMA table_info({table})").fetchall()}
        for col, col_type in cols:
            if col not in existing:
                conn.execute(f"ALTER TABLE {table} ADD COLUMN {col} {col_type}")

    _migrate_banzuke_if_needed(conn)
    _migrate_torikumi_if_needed(conn)
    conn.commit()


def _migrate_banzuke_if_needed(conn: sqlite3.Connection) -> None:
    """Upgrade banzuke PK from (basho_id, nsk_id) to (basho_id, rikishi_id) while preserving 100% of rows."""
    cols = {r[1] for r in conn.execute("PRAGMA table_info(banzuke)").fetchall()}
    if "rikishi_id" in cols:
        return

    # 1. Ensure every nsk_id present in banzuke exists in rikishi (e.g. 3 deleted-profile wrestlers)
    missing = conn.execute(
        """
        SELECT b.nsk_id, MAX(b.shikona) AS shikona, MAX(b.shikona_kana) AS shikona_kana,
               MAX(b.pref_name) AS pref_name, MAX(b.profile_url) AS profile_url
        FROM banzuke b
        LEFT JOIN rikishi r ON r.nsk_id = b.nsk_id
        WHERE r.id IS NULL
        GROUP BY b.nsk_id
        """
    ).fetchall()
    ts = now_iso()
    for m in missing:
        conn.execute(
            """
            INSERT INTO rikishi (nsk_id, data_source, official_profile_url, is_retired,
                                 shikona, shikona_kana, shusshin, updated_at)
            VALUES (?, 'banzuke_stub', ?, 1, ?, ?, ?, ?)
            """,
            (m["nsk_id"], m["profile_url"], m["shikona"], m["shikona_kana"], m["pref_name"], ts),
        )

    old_count = conn.execute("SELECT COUNT(*) FROM banzuke").fetchone()[0]

    conn.execute("PRAGMA foreign_keys = OFF;")
    conn.executescript(
        """
        CREATE TABLE banzuke_new (
            basho_id TEXT NOT NULL REFERENCES basho(basho_id) ON DELETE CASCADE,
            rikishi_id INTEGER NOT NULL REFERENCES rikishi(id) ON DELETE CASCADE,
            nsk_id INTEGER,
            sumodb_id INTEGER,
            division_code INTEGER NOT NULL,      -- 1..6 + 7=前相撲, 8=番付外
            division_name TEXT NOT NULL,
            side TEXT NOT NULL,                  -- east | west | none
            rank_name TEXT NOT NULL,
            full_rank_name TEXT NOT NULL,
            rank_short_jp TEXT,
            rank_order INTEGER NOT NULL,
            rank_value INTEGER,
            shikona TEXT NOT NULL,
            shikona_kana TEXT,
            pref_id INTEGER REFERENCES prefectures(pref_id),
            pref_name TEXT,
            pref_url TEXT,
            profile_url TEXT,
            thumb_url TEXT,
            heya_name_at_basho TEXT,
            height_cm REAL,
            weight_kg REAL,
            record_raw TEXT,
            wins INTEGER,
            losses INTEGER,
            absences INTEGER,
            hoshitori_days_json TEXT,
            sumodb_hoshi_str TEXT,
            is_new_highest_rank INTEGER NOT NULL DEFAULT 0,
            is_division_debut INTEGER NOT NULL DEFAULT 0,
            is_retired_at_basho INTEGER NOT NULL DEFAULT 0,
            award_marks TEXT,
            prev_rank_jp TEXT,
            prev_record_raw TEXT,
            rank_movement TEXT,
            rank_delta INTEGER,
            data_source TEXT NOT NULL DEFAULT 'official',
            updated_at TEXT NOT NULL,
            PRIMARY KEY (basho_id, rikishi_id)
        );

        INSERT INTO banzuke_new (
            basho_id, rikishi_id, nsk_id, division_code, division_name, side,
            rank_name, full_rank_name, rank_order, shikona, shikona_kana,
            pref_id, pref_name, pref_url, profile_url, thumb_url,
            record_raw, wins, losses, absences, hoshitori_days_json,
            data_source, updated_at
        )
        SELECT
            b.basho_id, r.id, b.nsk_id, b.division_code, b.division_name, b.side,
            b.rank_name, b.full_rank_name, b.rank_order, b.shikona, b.shikona_kana,
            b.pref_id, b.pref_name, b.pref_url, b.profile_url, b.thumb_url,
            b.record_raw, b.wins, b.losses, b.absences, b.hoshitori_days_json,
            'official', b.updated_at
        FROM banzuke b
        JOIN rikishi r ON r.nsk_id = b.nsk_id;
        """
    )
    new_count = conn.execute("SELECT COUNT(*) FROM banzuke_new").fetchone()[0]
    if new_count != old_count:
        raise RuntimeError(f"banzuke migration row mismatch: {old_count} -> {new_count}")

    conn.executescript(
        """
        DROP TABLE banzuke;
        ALTER TABLE banzuke_new RENAME TO banzuke;
        CREATE INDEX IF NOT EXISTS idx_banzuke_rikishi ON banzuke(rikishi_id, basho_id);
        CREATE INDEX IF NOT EXISTS idx_banzuke_nsk ON banzuke(nsk_id, basho_id);
        CREATE INDEX IF NOT EXISTS idx_banzuke_sumodb ON banzuke(sumodb_id, basho_id);
        CREATE INDEX IF NOT EXISTS idx_banzuke_div ON banzuke(basho_id, division_code, rank_order);
        CREATE INDEX IF NOT EXISTS idx_banzuke_pref ON banzuke(pref_id);
        """
    )
    conn.execute("PRAGMA foreign_keys = ON;")


def _migrate_torikumi_if_needed(conn: sqlite3.Connection) -> None:
    """Upgrade torikumi to support pre-2013 bouts (nullable official_basho_id + unified rikishi_id/sumodb_id)."""
    cols = {r[1] for r in conn.execute("PRAGMA table_info(torikumi)").fetchall()}
    if "east_rikishi_id" in cols:
        return

    old_count = conn.execute("SELECT COUNT(*) FROM torikumi").fetchone()[0]
    conn.execute("PRAGMA foreign_keys = OFF;")
    conn.executescript(
        """
        CREATE TABLE torikumi_new (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            basho_id TEXT NOT NULL REFERENCES basho(basho_id) ON DELETE CASCADE,
            official_basho_id INTEGER,
            division_code INTEGER NOT NULL,
            division_name TEXT NOT NULL,
            day INTEGER NOT NULL,
            bout_date TEXT,
            is_playoff INTEGER NOT NULL DEFAULT 0,
            bout_order INTEGER NOT NULL,
            east_rikishi_id INTEGER REFERENCES rikishi(id),
            east_nsk_id INTEGER,
            east_sumodb_id INTEGER,
            east_profile_url TEXT,
            east_rank TEXT,
            east_shikona TEXT NOT NULL,
            east_record_raw TEXT,
            east_result_icon TEXT,
            east_result_alt TEXT,
            west_rikishi_id INTEGER REFERENCES rikishi(id),
            west_nsk_id INTEGER,
            west_sumodb_id INTEGER,
            west_profile_url TEXT,
            west_rank TEXT,
            west_shikona TEXT NOT NULL,
            west_record_raw TEXT,
            west_result_icon TEXT,
            west_result_alt TEXT,
            winner_side TEXT,
            winner_rikishi_id INTEGER REFERENCES rikishi(id),
            winner_nsk_id INTEGER,
            winner_sumodb_id INTEGER,
            is_fusensho INTEGER NOT NULL DEFAULT 0,
            kimarite_id INTEGER,
            kimarite_name TEXT,
            kimarite_en TEXT,
            pdf_url TEXT,
            youtube_url TEXT,
            data_source TEXT NOT NULL DEFAULT 'official',
            updated_at TEXT NOT NULL,
            UNIQUE(basho_id, division_code, day, is_playoff, bout_order)
        );

        INSERT INTO torikumi_new (
            id, basho_id, official_basho_id, division_code, division_name, day,
            is_playoff, bout_order,
            east_rikishi_id, east_nsk_id, east_profile_url, east_rank, east_shikona,
            east_record_raw, east_result_icon, east_result_alt,
            west_rikishi_id, west_nsk_id, west_profile_url, west_rank, west_shikona,
            west_record_raw, west_result_icon, west_result_alt,
            winner_side, winner_rikishi_id, winner_nsk_id,
            is_fusensho, kimarite_id, kimarite_name, pdf_url,
            data_source, updated_at
        )
        SELECT
            t.id, t.basho_id, t.official_basho_id, t.division_code, t.division_name, t.day,
            t.is_playoff, t.bout_order,
            re.id, t.east_nsk_id, t.east_profile_url, t.east_rank, t.east_shikona,
            t.east_record_raw, t.east_result_icon, t.east_result_alt,
            rw.id, t.west_nsk_id, t.west_profile_url, t.west_rank, t.west_shikona,
            t.west_record_raw, t.west_result_icon, t.west_result_alt,
            t.winner_side, rwin.id, t.winner_nsk_id,
            t.is_fusensho, t.kimarite_id, t.kimarite_name, t.pdf_url,
            'official', t.updated_at
        FROM torikumi t
        LEFT JOIN rikishi re ON re.nsk_id = t.east_nsk_id
        LEFT JOIN rikishi rw ON rw.nsk_id = t.west_nsk_id
        LEFT JOIN rikishi rwin ON rwin.nsk_id = t.winner_nsk_id;
        """
    )
    new_count = conn.execute("SELECT COUNT(*) FROM torikumi_new").fetchone()[0]
    if new_count != old_count:
        raise RuntimeError(f"torikumi migration row mismatch: {old_count} -> {new_count}")

    conn.executescript(
        """
        DROP TABLE torikumi;
        ALTER TABLE torikumi_new RENAME TO torikumi;
        CREATE INDEX IF NOT EXISTS idx_torikumi_basho_div_day ON torikumi(basho_id, division_code, day);
        CREATE INDEX IF NOT EXISTS idx_torikumi_east ON torikumi(east_nsk_id, basho_id);
        CREATE INDEX IF NOT EXISTS idx_torikumi_west ON torikumi(west_nsk_id, basho_id);
        CREATE INDEX IF NOT EXISTS idx_torikumi_east_rid ON torikumi(east_rikishi_id, basho_id);
        CREATE INDEX IF NOT EXISTS idx_torikumi_west_rid ON torikumi(west_rikishi_id, basho_id);
        CREATE INDEX IF NOT EXISTS idx_torikumi_h2h_rid ON torikumi(east_rikishi_id, west_rikishi_id);
        CREATE INDEX IF NOT EXISTS idx_torikumi_kimarite ON torikumi(kimarite_id);
        CREATE INDEX IF NOT EXISTS idx_torikumi_h2h ON torikumi(east_nsk_id, west_nsk_id);
        """
    )
    conn.execute("PRAGMA foreign_keys = ON;")


def set_meta(conn: sqlite3.Connection, key: str, value: str) -> None:
    conn.execute(
        """
        INSERT INTO scrape_meta(key, value, updated_at)
        VALUES (?, ?, ?)
        ON CONFLICT(key) DO UPDATE SET value=excluded.value, updated_at=excluded.updated_at
        """,
        (key, value, now_iso()),
    )
