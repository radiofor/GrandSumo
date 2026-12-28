"""Phase 2 Scraper: All Official Rikishi Profiles (1..max_id) + All Cross-Links + Portraits.

Usage:
    python scrape_rikishi.py --ids 1,100,2320,3321,3682,3737,3842,4227   # Sample test
    python scrape_rikishi.py --start 1 --end 4430 --workers 4 --delay 0.3  # Full scan
    python scrape_rikishi.py --active-only                               # Refresh only active roster
    python scrape_rikishi.py --link-staff-only                           # Only run heya_staff <-> rikishi auto-linking
"""
from __future__ import annotations

import argparse
import concurrent.futures
import json
import re
from pathlib import Path
from typing import Any, Dict, List, Optional, Set, Tuple

from db import get_connection, now_iso, set_meta
from http_client import PoliteClient
from jp_utils import (
    clean_text,
    normalize_search_text,
    parse_career_record,
    parse_float_measure,
    parse_jp_basho,
    parse_jp_date,
    split_name_and_kana,
    strip_tags,
)
from scrape_heya import (
    DATA_DIR,
    DB_PATH,
    IMAGES_DIR,
    RAW_HTML_DIR,
    extract_main_content,
    parse_kimarite_tendency,
    parse_kv_table,
)

HOSHITORI_ICON_MAP = {
    "result_ic03_new.gif": "W",   # 白丸 (胜)
    "result_ic04_new.gif": "L",   # 黒丸 (败)
    "result_ic05_new.gif": "FW",  # 不戦勝
    "result_ic06_new.gif": "FL",  # 不戦敗
    "result_ic07_new.gif": "A",   # やすみ / －
    "result_ic08_new.gif": "D",   # 引分 / 痛分
}


def extract_title(html_text: str) -> str:
    m = re.search(r"<title>(.*?)</title>", html_text, flags=re.S | re.I)
    return clean_text(m.group(1)) if m else ""


def is_valid_rikishi_profile(html_text: str) -> bool:
    title = extract_title(html_text)
    return ("力士プロフィール" in title) and ('class="mdTable2"' in html_text)


def parse_questionnaire(sec_body: str) -> List[Dict[str, Any]]:
    """Parse 力士アンケート Q&A rows."""
    qas: List[Dict[str, Any]] = []
    m_tbl = re.search(r'<table[^>]*class="mdTable2"[^>]*>(.*?)</table>', sec_body, flags=re.S)
    if not m_tbl:
        return qas
    cells = [strip_tags(m.group(1)) for m in re.finditer(r"<t[hd][^>]*>(.*?)</t[hd]>", m_tbl.group(1), flags=re.S)]
    cur_q: Optional[str] = None
    order = 0
    for c in cells:
        if c.startswith("Q.") or c.startswith("Q．"):
            cur_q = re.sub(r"^Q[\.．]\s*", "", c).strip()
        elif (c.startswith("A.") or c.startswith("A．")) and cur_q is not None:
            ans = re.sub(r"^A[\.．]\s*", "", c).strip()
            order += 1
            qas.append({"sort_order": order, "question": cur_q, "answer": ans})
            cur_q = None
    return qas


def parse_hoshitori_json(sec_body: str, full_main: str) -> List[Dict[str, Any]]:
    """Parse embedded `var dayResult = {...}` JSON from 過去の星取表."""
    m = re.search(r"var\s+dayResult\s*=\s*(\{.*?\})\s*;?\s*</script>", sec_body, flags=re.S)
    if not m:
        m = re.search(r"var\s+dayResult\s*=\s*(\{.*?\})\s*;?\s*</script>", full_main, flags=re.S)
    if not m:
        return []
    try:
        raw_obj = json.loads(m.group(1))
    except Exception:
        return []

    rows: List[Dict[str, Any]] = []
    for k in sorted(raw_obj.keys(), key=lambda x: int(x) if str(x).isdigit() else 9999):
        item = raw_obj[k]
        if not isinstance(item, dict):
            continue
        basho_name_raw = clean_text(str(item.get("basho_name") or ""))
        rank_name = clean_text(str(item.get("banzuke_name") or ""))
        shikona_at = clean_text(str(item.get("shikona") or ""))
        record_raw = clean_text(str(item.get("won_mnumber") or ""))
        prize = clean_text(str(item.get("prize") or ""))
        wins, losses, absences, _ = parse_career_record(record_raw)

        res_map = item.get("result") or {}
        opp_map = item.get("opponent_name") or {}
        days = []
        for d in range(1, 16):
            ds = str(d)
            icon = clean_text(str(res_map.get(ds) or ""))
            opp = clean_text(str(opp_map.get(ds) or ""))
            code = HOSHITORI_ICON_MAP.get(icon, icon) if icon else ""
            if icon or opp:
                days.append({"day": d, "icon": icon, "code": code, "opponent": opp})

        rows.append(
            {
                "basho_order": int(k) if str(k).isdigit() else len(rows) + 1,
                "basho_name_raw": basho_name_raw,
                "basho_id": parse_jp_basho(basho_name_raw),
                "rank_name": rank_name or None,
                "shikona_at_basho": shikona_at or None,
                "record_raw": record_raw or None,
                "wins": wins,
                "losses": losses,
                "absences": absences,
                "prize": prize or None,
                "days_json": json.dumps(days, ensure_ascii=False),
            }
        )
    return rows


def parse_related_section(sec_title: str, sec_body: str) -> List[Dict[str, Any]]:
    """Parse one 関連力士 block (同部屋 / 同出身地 / 同年生)."""
    if sec_title == "同じ部屋の主な力士":
        rel_type = "same_heya"
    elif "出身の他の力士" in sec_title:
        rel_type = "same_shusshin"
    elif "生まれの他の力士" in sec_title:
        rel_type = "same_birth_year"
    else:
        rel_type = "other"

    rows: List[Dict[str, Any]] = []
    seen_targets: Set[int] = set()
    order = 0
    for tr_m in re.finditer(r"<tr[^>]*>(.*?)</tr>", sec_body, flags=re.S):
        tds = re.findall(r"<td[^>]*>(.*?)</td>", tr_m.group(1), flags=re.S)
        if not tds:
            continue
        left_td = tds[0]
        right_td = tds[1] if len(tds) > 1 else ""

        m_prof = re.search(r'href="(/ResultRikishiData/profile/(\d+)/?)"', left_td)
        if not m_prof:
            continue
        target_url = m_prof.group(1)
        target_id = int(m_prof.group(2))
        if target_id in seen_targets:
            continue
        seen_targets.add(target_id)

        m_img = re.search(r'<img[^>]+src="([^"]+)"', left_td)
        thumb_url = m_img.group(1) if m_img else None

        # Shikona inside <a ...>...</a>
        m_a = re.search(r'<a[^>]+href="/ResultRikishiData/profile/\d+/?"[^>]*>(.*?)</a>', left_td, flags=re.S)
        target_shikona = strip_tags(m_a.group(1)) if m_a else ""

        # Rank is the text before <a href=...>
        before_a = left_td.split("<a", 1)[0]
        target_rank = strip_tags(before_a)

        target_info = strip_tags(right_td) or None
        target_heya_id = None
        target_heya_url = None
        m_heya = re.search(r'href="(/ResultRikishiDataSumoBeya/detail/(\d+)/?)"', right_td)
        if m_heya:
            target_heya_url = m_heya.group(1)
            target_heya_id = int(m_heya.group(2))

        order += 1
        rows.append(
            {
                "relation_type": rel_type,
                "section_title": sec_title,
                "sort_order": order,
                "target_nsk_id": target_id,
                "target_profile_url": target_url,
                "target_rank": target_rank or None,
                "target_shikona": target_shikona,
                "target_info": target_info,
                "target_heya_id": target_heya_id,
                "target_heya_url": target_heya_url,
                "target_thumb_url": thumb_url,
            }
        )
    return rows


def parse_rikishi_profile(
    nsk_id: int,
    html_text: str,
    valid_heya_ids: Set[int],
) -> Tuple[Dict[str, Any], List[Dict[str, Any]], List[Dict[str, Any]], List[Dict[str, Any]]]:
    """Parse an official rikishi profile page into (rikishi_row, qa_rows, hoshitori_rows, related_rows)."""
    main = extract_main_content(html_text)
    # Strip popup modal block if present so it doesn't pollute link scans
    main_clean = re.split(r'<div id="popupsm"', main)[0]

    known_urls: Set[str] = {"/ResultRikishiData/search/", "/ResultRikishiData/search"}
    extra_fields: Dict[str, Any] = {}

    row: Dict[str, Any] = {
        "nsk_id": nsk_id,
        "official_profile_url": f"/ResultRikishiData/profile/{nsk_id}/",
        "is_retired": 0,
        "shikona": "",
        "shikona_search": "",
        "shikona_kana": None,
        "current_rank": None,
        "real_name": None,
        "shikona_history": None,
        "heya_id": None,
        "heya_name": None,
        "heya_url": None,
        "birth_date_raw": None,
        "birth_date": None,
        "shusshin": None,
        "height_cm": None,
        "weight_kg": None,
        "tokuiwaza": None,
        "debut_raw": None,
        "debut_basho": None,
        "shin_juryo_raw": None,
        "shin_juryo_basho": None,
        "shin_nyumaku_raw": None,
        "shin_nyumaku_basho": None,
        "shin_sanyaku_raw": None,
        "shin_sanyaku_basho": None,
        "ozeki_promo_raw": None,
        "ozeki_promo_basho": None,
        "yokozuna_promo_raw": None,
        "yokozuna_promo_basho": None,
        "highest_rank": None,
        "intai_raw": None,
        "intai_basho": None,
        "photo_url": None,
        "photo_local_path": None,
        "thumb_url": None,
        "thumb_local_path": None,
        "career_record_raw": None,
        "career_wins": None,
        "career_losses": None,
        "career_absences": None,
        "career_basho_count": None,
        "makuuchi_record_raw": None,
        "makuuchi_wins": None,
        "makuuchi_losses": None,
        "makuuchi_absences": None,
        "makuuchi_basho_count": None,
        "record_as_of": None,
        "yusho_makuuchi": None,
        "yusho_juryo": None,
        "yusho_makushita": None,
        "yusho_sandanme": None,
        "yusho_jonidan": None,
        "yusho_jonokuchi": None,
        "shukun_count": None,
        "kanto_count": None,
        "gino_count": None,
        "kinboshi_count": None,
        "kimarite_tendency_json": None,
        "special_pages_json": None,
        "youtube_videos_json": None,
        "extra_links_json": None,
        "extra_fields_json": None,
    }

    # Special celebration pages (e.g., Yokozuna / Ozeki birth special pages)
    special_pages = []
    for m in re.finditer(r'<a[^>]+href="(/IrohaKyokaiInformation/detail\?id=\d+[^"]*)"[^>]*>(.*?)</a>', main_clean, flags=re.S):
        u = m.group(1)
        special_pages.append({"title": strip_tags(m.group(2)), "url": u})
        known_urls.add(u)
    if special_pages:
        row["special_pages_json"] = json.dumps(special_pages, ensure_ascii=False)

    # Embedded YouTube videos
    yt_urls = re.findall(r'<iframe[^>]+src="(https?://(?:www\.)?youtube\.com/embed/[^"]+)"', main_clean, flags=re.I)
    if yt_urls:
        row["youtube_videos_json"] = json.dumps(yt_urls, ensure_ascii=False)

    qa_rows: List[Dict[str, Any]] = []
    hoshitori_rows: List[Dict[str, Any]] = []
    related_rows: List[Dict[str, Any]] = []

    # Split main_clean by <h3> sections
    parts = re.split(r"(<h3[^>]*>.*?</h3>)", main_clean, flags=re.S)
    for i in range(1, len(parts), 2):
        sec_title = strip_tags(parts[i])
        sec_body = parts[i + 1] if i + 1 < len(parts) else ""

        if sec_title == "基本情報":
            if "＜引退＞" in sec_body:
                row["is_retired"] = 1

            m_img = re.search(r'<img[^>]+src="(/img/sumo_data/rikishi/270x474/[^"]+)"', sec_body)
            if m_img:
                row["photo_url"] = m_img.group(1)
                row["thumb_url"] = m_img.group(1).replace("/270x474/", "/60x60/")

            m_tbl = re.search(r'<table[^>]*class="mdTable2"[^>]*>(.*?)</table>', sec_body, flags=re.S)
            if m_tbl:
                hdr_raw, pairs = parse_kv_table(m_tbl.group(1))
                if hdr_raw:
                    hdr_lines = re.split(r"<br\s*/?>", hdr_raw, flags=re.I)
                    if hdr_lines:
                        first_line = hdr_lines[0]
                        first_parts = re.split(r"(?:&emsp;|\u2003){2,}", first_line)
                        row["shikona"] = strip_tags(first_parts[0])
                        if len(first_parts) >= 2:
                            rk = strip_tags(first_parts[-1])
                            if rk:
                                row["current_rank"] = rk
                    if len(hdr_lines) >= 2:
                        m_kn = re.search(r"[（(]([^）)]+)[）)]", strip_tags(hdr_lines[1]))
                        if m_kn:
                            row["shikona_kana"] = clean_text(m_kn.group(1)) or None

                for k, v, v_raw in pairs:
                    if k == "所属部屋":
                        row["heya_name"] = v or None
                        m_hy = re.search(r'href="(/ResultRikishiDataSumoBeya/detail/(\d+)/?)"', v_raw)
                        if m_hy:
                            row["heya_url"] = m_hy.group(1)
                            hid = int(m_hy.group(2))
                            if hid in valid_heya_ids:
                                row["heya_id"] = hid
                            known_urls.add(m_hy.group(1))
                    elif k == "本名":
                        row["real_name"] = v or None
                    elif k == "しこ名履歴":
                        row["shikona_history"] = v or None
                    elif k == "生年月日":
                        row["birth_date_raw"] = v or None
                        row["birth_date"] = parse_jp_date(v)
                    elif k == "出身地":
                        row["shusshin"] = v or None
                    elif k == "身長":
                        row["height_cm"] = parse_float_measure(v)
                    elif k == "体重":
                        row["weight_kg"] = parse_float_measure(v)
                    elif k == "得意技":
                        row["tokuiwaza"] = v or None
                    elif k == "初土俵":
                        row["debut_raw"] = v or None
                        row["debut_basho"] = parse_jp_basho(v)
                    elif k == "新十両":
                        row["shin_juryo_raw"] = v or None
                        row["shin_juryo_basho"] = parse_jp_basho(v)
                    elif k == "新入幕":
                        row["shin_nyumaku_raw"] = v or None
                        row["shin_nyumaku_basho"] = parse_jp_basho(v)
                    elif k == "新三役":
                        row["shin_sanyaku_raw"] = v or None
                        row["shin_sanyaku_basho"] = parse_jp_basho(v)
                    elif k == "大関昇進":
                        row["ozeki_promo_raw"] = v or None
                        row["ozeki_promo_basho"] = parse_jp_basho(v)
                    elif k == "横綱昇進":
                        row["yokozuna_promo_raw"] = v or None
                        row["yokozuna_promo_basho"] = parse_jp_basho(v)
                    elif k == "最高位":
                        row["highest_rank"] = v or None
                    elif k == "引退場所":
                        row["intai_raw"] = v or None
                        row["intai_basho"] = parse_jp_basho(v)
                        if v:
                            row["is_retired"] = 1
                    else:
                        extra_fields[f"基本情報:{k}"] = v

        elif sec_title == "力士アンケート":
            qa_rows = parse_questionnaire(sec_body)

        elif sec_title == "戦歴・受賞歴":
            prize_col_map = {
                "幕内優勝": "yusho_makuuchi",
                "十両優勝": "yusho_juryo",
                "幕下優勝": "yusho_makushita",
                "三段目優勝": "yusho_sandanme",
                "序二段優勝": "yusho_jonidan",
                "序ノ口優勝": "yusho_jonokuchi",
                "殊勲賞": "shukun_count",
                "敢闘賞": "kanto_count",
                "技能賞": "gino_count",
                "金星": "kinboshi_count",
            }
            for m_dl in re.finditer(r'<dt><img[^>]+alt="([^"]+)"[^>]*></dt>\s*<dd>(.*?)</dd>', sec_body, flags=re.S):
                label = clean_text(m_dl.group(1))
                val_txt = strip_tags(m_dl.group(2))
                m_n = re.search(r"(\d+)", val_txt)
                if label in prize_col_map and m_n:
                    row[prize_col_map[label]] = int(m_n.group(1))
                else:
                    extra_fields[f"受賞:{label}"] = val_txt

            m_box = re.search(r'<div class="mdBox5">(.*?)</div>', sec_body, flags=re.S)
            if m_box:
                for m_rec in re.finditer(r"<dt>(.*?)</dt>\s*<dd>(.*?)</dd>", m_box.group(1), flags=re.S):
                    rk = strip_tags(m_rec.group(1))
                    rv = strip_tags(m_rec.group(2))
                    w, l, a, b = parse_career_record(rv)
                    if rk == "生涯戦歴":
                        row["career_record_raw"] = rv
                        row["career_wins"] = w
                        row["career_losses"] = l
                        row["career_absences"] = a
                        row["career_basho_count"] = b
                    elif rk == "幕内戦歴":
                        row["makuuchi_record_raw"] = rv
                        row["makuuchi_wins"] = w
                        row["makuuchi_losses"] = l
                        row["makuuchi_absences"] = a
                        row["makuuchi_basho_count"] = b
                    else:
                        extra_fields[f"戦歴:{rk}"] = rv

            m_asof = re.search(r'<p class="txtR fntS">(.*?)</p>', sec_body, flags=re.S)
            if m_asof:
                row["record_as_of"] = strip_tags(m_asof.group(1)) or None

        elif sec_title == "決まり手の傾向":
            kt = parse_kimarite_tendency(sec_body)
            if kt:
                row["kimarite_tendency_json"] = json.dumps(kt, ensure_ascii=False)

        elif sec_title == "過去の星取表":
            hoshitori_rows = parse_hoshitori_json(sec_body, main_clean)

        elif (
            sec_title == "同じ部屋の主な力士"
            or "出身の他の力士" in sec_title
            or "生まれの他の力士" in sec_title
        ):
            rel_list = parse_related_section(sec_title, sec_body)
            for rr in rel_list:
                known_urls.add(rr["target_profile_url"])
                if rr["target_heya_url"]:
                    known_urls.add(rr["target_heya_url"])
            related_rows.extend(rel_list)

        else:
            if sec_title:
                extra_fields[f"unhandled_h3:{sec_title}"] = strip_tags(sec_body)[:200]

    # Fallback shikona from <title> if header missing
    if not row["shikona"]:
        title = extract_title(html_text)
        row["shikona"] = title.split(" - ")[0].strip()

    row["shikona_search"] = normalize_search_text(row["shikona"])

    # Safety-net link scan: capture ANY remaining clickable links in main_clean
    extra_links = []
    seen_extra_urls = set()
    for m_a in re.finditer(r'<a[^>]+href="([^"]+)"[^>]*>(.*?)</a>', main_clean, flags=re.S):
        href = m_a.group(1).strip()
        if not href or href.startswith("#") or href.startswith("javascript:"):
            continue
        if href in known_urls or href in seen_extra_urls:
            continue
        seen_extra_urls.add(href)
        extra_links.append({"url": href, "text": strip_tags(m_a.group(2))})

    if extra_links:
        row["extra_links_json"] = json.dumps(extra_links, ensure_ascii=False)
    if extra_fields:
        row["extra_fields_json"] = json.dumps(extra_fields, ensure_ascii=False)

    return row, qa_rows, hoshitori_rows, related_rows


def upsert_rikishi_bundle(
    conn,
    row: Dict[str, Any],
    qa_rows: List[Dict[str, Any]],
    hoshitori_rows: List[Dict[str, Any]],
    related_rows: List[Dict[str, Any]],
) -> None:
    ts = now_iso()
    conn.execute(
        """
        INSERT INTO rikishi (
            nsk_id, data_source, official_profile_url, is_retired,
            shikona, shikona_search, shikona_kana, current_rank, real_name, shikona_history,
            heya_id, heya_name, heya_url,
            birth_date_raw, birth_date, shusshin, height_cm, weight_kg, tokuiwaza,
            debut_raw, debut_basho,
            shin_juryo_raw, shin_juryo_basho,
            shin_nyumaku_raw, shin_nyumaku_basho,
            shin_sanyaku_raw, shin_sanyaku_basho,
            ozeki_promo_raw, ozeki_promo_basho,
            yokozuna_promo_raw, yokozuna_promo_basho,
            highest_rank, intai_raw, intai_basho,
            photo_url, photo_local_path, thumb_url, thumb_local_path,
            career_record_raw, career_wins, career_losses, career_absences, career_basho_count,
            makuuchi_record_raw, makuuchi_wins, makuuchi_losses, makuuchi_absences, makuuchi_basho_count,
            record_as_of,
            yusho_makuuchi, yusho_juryo, yusho_makushita, yusho_sandanme, yusho_jonidan, yusho_jonokuchi,
            shukun_count, kanto_count, gino_count, kinboshi_count,
            kimarite_tendency_json, special_pages_json, youtube_videos_json,
            extra_links_json, extra_fields_json, updated_at
        ) VALUES (
            ?, 'official', ?, ?,
            ?, ?, ?, ?, ?, ?,
            ?, ?, ?,
            ?, ?, ?, ?, ?, ?,
            ?, ?,
            ?, ?,
            ?, ?,
            ?, ?,
            ?, ?,
            ?, ?,
            ?, ?, ?,
            ?, ?, ?, ?,
            ?, ?, ?, ?, ?,
            ?, ?, ?, ?, ?,
            ?,
            ?, ?, ?, ?, ?, ?,
            ?, ?, ?, ?,
            ?, ?, ?,
            ?, ?, ?
        )
        ON CONFLICT(nsk_id) DO UPDATE SET
            official_profile_url=excluded.official_profile_url,
            is_retired=excluded.is_retired,
            shikona=excluded.shikona,
            shikona_search=excluded.shikona_search,
            shikona_kana=excluded.shikona_kana,
            current_rank=excluded.current_rank,
            real_name=excluded.real_name,
            shikona_history=excluded.shikona_history,
            heya_id=excluded.heya_id,
            heya_name=excluded.heya_name,
            heya_url=excluded.heya_url,
            birth_date_raw=excluded.birth_date_raw,
            birth_date=excluded.birth_date,
            shusshin=excluded.shusshin,
            height_cm=excluded.height_cm,
            weight_kg=excluded.weight_kg,
            tokuiwaza=excluded.tokuiwaza,
            debut_raw=excluded.debut_raw,
            debut_basho=excluded.debut_basho,
            shin_juryo_raw=excluded.shin_juryo_raw,
            shin_juryo_basho=excluded.shin_juryo_basho,
            shin_nyumaku_raw=excluded.shin_nyumaku_raw,
            shin_nyumaku_basho=excluded.shin_nyumaku_basho,
            shin_sanyaku_raw=excluded.shin_sanyaku_raw,
            shin_sanyaku_basho=excluded.shin_sanyaku_basho,
            ozeki_promo_raw=excluded.ozeki_promo_raw,
            ozeki_promo_basho=excluded.ozeki_promo_basho,
            yokozuna_promo_raw=excluded.yokozuna_promo_raw,
            yokozuna_promo_basho=excluded.yokozuna_promo_basho,
            highest_rank=excluded.highest_rank,
            intai_raw=excluded.intai_raw,
            intai_basho=excluded.intai_basho,
            photo_url=excluded.photo_url,
            photo_local_path=COALESCE(excluded.photo_local_path, rikishi.photo_local_path),
            thumb_url=excluded.thumb_url,
            thumb_local_path=COALESCE(excluded.thumb_local_path, rikishi.thumb_local_path),
            career_record_raw=excluded.career_record_raw,
            career_wins=excluded.career_wins,
            career_losses=excluded.career_losses,
            career_absences=excluded.career_absences,
            career_basho_count=excluded.career_basho_count,
            makuuchi_record_raw=excluded.makuuchi_record_raw,
            makuuchi_wins=excluded.makuuchi_wins,
            makuuchi_losses=excluded.makuuchi_losses,
            makuuchi_absences=excluded.makuuchi_absences,
            makuuchi_basho_count=excluded.makuuchi_basho_count,
            record_as_of=excluded.record_as_of,
            yusho_makuuchi=excluded.yusho_makuuchi,
            yusho_juryo=excluded.yusho_juryo,
            yusho_makushita=excluded.yusho_makushita,
            yusho_sandanme=excluded.yusho_sandanme,
            yusho_jonidan=excluded.yusho_jonidan,
            yusho_jonokuchi=excluded.yusho_jonokuchi,
            shukun_count=excluded.shukun_count,
            kanto_count=excluded.kanto_count,
            gino_count=excluded.gino_count,
            kinboshi_count=excluded.kinboshi_count,
            kimarite_tendency_json=excluded.kimarite_tendency_json,
            special_pages_json=excluded.special_pages_json,
            youtube_videos_json=excluded.youtube_videos_json,
            extra_links_json=excluded.extra_links_json,
            extra_fields_json=excluded.extra_fields_json,
            updated_at=excluded.updated_at
        """,
        (
            row["nsk_id"], row["official_profile_url"], row["is_retired"],
            row["shikona"], row["shikona_search"], row["shikona_kana"], row["current_rank"], row["real_name"], row["shikona_history"],
            row["heya_id"], row["heya_name"], row["heya_url"],
            row["birth_date_raw"], row["birth_date"], row["shusshin"], row["height_cm"], row["weight_kg"], row["tokuiwaza"],
            row["debut_raw"], row["debut_basho"],
            row["shin_juryo_raw"], row["shin_juryo_basho"],
            row["shin_nyumaku_raw"], row["shin_nyumaku_basho"],
            row["shin_sanyaku_raw"], row["shin_sanyaku_basho"],
            row["ozeki_promo_raw"], row["ozeki_promo_basho"],
            row["yokozuna_promo_raw"], row["yokozuna_promo_basho"],
            row["highest_rank"], row["intai_raw"], row["intai_basho"],
            row["photo_url"], row["photo_local_path"], row["thumb_url"], row["thumb_local_path"],
            row["career_record_raw"], row["career_wins"], row["career_losses"], row["career_absences"], row["career_basho_count"],
            row["makuuchi_record_raw"], row["makuuchi_wins"], row["makuuchi_losses"], row["makuuchi_absences"], row["makuuchi_basho_count"],
            row["record_as_of"],
            row["yusho_makuuchi"], row["yusho_juryo"], row["yusho_makushita"], row["yusho_sandanme"], row["yusho_jonidan"], row["yusho_jonokuchi"],
            row["shukun_count"], row["kanto_count"], row["gino_count"], row["kinboshi_count"],
            row["kimarite_tendency_json"], row["special_pages_json"], row["youtube_videos_json"],
            row["extra_links_json"], row["extra_fields_json"], ts,
        ),
    )

    nsk_id = row["nsk_id"]
    if qa_rows:
        conn.execute("DELETE FROM rikishi_questionnaire WHERE nsk_id = ?", (nsk_id,))
        for q in qa_rows:
            conn.execute(
                "INSERT INTO rikishi_questionnaire (nsk_id, sort_order, question, answer) VALUES (?, ?, ?, ?)",
                (nsk_id, q["sort_order"], q["question"], q["answer"]),
            )

    if hoshitori_rows:
        conn.execute("DELETE FROM rikishi_hoshitori WHERE nsk_id = ?", (nsk_id,))
        for h in hoshitori_rows:
            conn.execute(
                """
                INSERT INTO rikishi_hoshitori (
                    nsk_id, basho_order, basho_name_raw, basho_id, rank_name,
                    shikona_at_basho, record_raw, wins, losses, absences, prize, days_json
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    nsk_id, h["basho_order"], h["basho_name_raw"], h["basho_id"], h["rank_name"],
                    h["shikona_at_basho"], h["record_raw"], h["wins"], h["losses"], h["absences"], h["prize"], h["days_json"],
                ),
            )

    if related_rows:
        conn.execute("DELETE FROM rikishi_related WHERE source_nsk_id = ?", (nsk_id,))
        for r in related_rows:
            conn.execute(
                """
                INSERT OR REPLACE INTO rikishi_related (
                    source_nsk_id, relation_type, section_title, sort_order,
                    target_nsk_id, target_profile_url, target_rank, target_shikona,
                    target_info, target_heya_id, target_heya_url, target_thumb_url
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    nsk_id, r["relation_type"], r["section_title"], r["sort_order"],
                    r["target_nsk_id"], r["target_profile_url"], r["target_rank"], r["target_shikona"],
                    r["target_info"], r["target_heya_id"], r["target_heya_url"], r["target_thumb_url"],
                ),
            )


def link_staff_to_rikishi(conn) -> Tuple[int, int]:
    """Auto-link heya_staff (師匠/年寄/若者頭/世話人) to rikishi.nsk_id for bidirectional navigation."""
    staff_rows = conn.execute(
        """
        SELECT id, role, name, real_name, birth_date, debut_basho,
               former_rikishi_photo_url, former_shikona
        FROM heya_staff
        WHERE role IN ('shisho', 'toshiyori', 'wakamonogashira', 'sewanin')
        """
    ).fetchall()

    # Build lookup indexes from rikishi table
    by_photo: Dict[str, int] = {}
    by_birth_real: Dict[Tuple[str, str], int] = {}
    by_birth_debut: Dict[Tuple[str, str], List[int]] = {}

    for r in conn.execute("SELECT nsk_id, photo_url, birth_date, real_name, debut_basho FROM rikishi WHERE nsk_id IS NOT NULL"):
        if r["photo_url"]:
            by_photo[r["photo_url"]] = r["nsk_id"]
        if r["birth_date"] and r["real_name"]:
            by_birth_real[(r["birth_date"], normalize_search_text(r["real_name"]))] = r["nsk_id"]
        if r["birth_date"] and r["debut_basho"]:
            by_birth_debut.setdefault((r["birth_date"], r["debut_basho"]), []).append(r["nsk_id"])

    linked = 0
    with conn:
        for s in staff_rows:
            matched_nsk: Optional[int] = None
            if s["former_rikishi_photo_url"] and s["former_rikishi_photo_url"] in by_photo:
                matched_nsk = by_photo[s["former_rikishi_photo_url"]]
            elif s["birth_date"] and s["real_name"]:
                key = (s["birth_date"], normalize_search_text(s["real_name"]))
                matched_nsk = by_birth_real.get(key)
            if matched_nsk is None and s["birth_date"] and s["debut_basho"]:
                cands = by_birth_debut.get((s["birth_date"], s["debut_basho"]), [])
                if len(cands) == 1:
                    matched_nsk = cands[0]

            if matched_nsk is not None:
                conn.execute("UPDATE heya_staff SET linked_rikishi_nsk_id = ? WHERE id = ?", (matched_nsk, s["id"]))
                linked += 1

    set_meta(conn, "staff_linked_to_rikishi", f"{linked}/{len(staff_rows)}")
    conn.commit()
    return linked, len(staff_rows)


def process_one_id(
    nsk_id: int,
    client: PoliteClient,
    valid_heya_ids: Set[int],
    download_images: bool,
    download_thumbs: bool,
) -> Dict[str, Any]:
    """Worker function: fetches, parses, and downloads images (no SQLite access)."""
    url = f"/ResultRikishiData/profile/{nsk_id}/"
    cache_rel = f"rikishi/rikishi_{nsk_id}.html"
    try:
        status, html_text = client.fetch_html(url, cache_rel, save_if_predicate=is_valid_rikishi_profile)
        title = extract_title(html_text)
        if status != 200 or not is_valid_rikishi_profile(html_text):
            return {"nsk_id": nsk_id, "state": "empty", "http_status": status, "title": title}

        row, qas, hoshis, rels = parse_rikishi_profile(nsk_id, html_text, valid_heya_ids)
        if download_images and row.get("photo_url"):
            row["photo_local_path"] = client.download_image(row["photo_url"])
        if download_thumbs and row.get("thumb_url") and row["is_retired"] == 0:
            row["thumb_local_path"] = client.download_image(row["thumb_url"])

        return {
            "nsk_id": nsk_id,
            "state": "valid",
            "http_status": status,
            "title": title,
            "row": row,
            "qas": qas,
            "hoshis": hoshis,
            "rels": rels,
        }
    except Exception as e:
        return {"nsk_id": nsk_id, "state": "error", "http_status": -1, "title": str(e)[:200]}


def main() -> None:
    parser = argparse.ArgumentParser(description="Scrape official Grand Sumo rikishi profiles.")
    parser.add_argument("--start", type=int, default=1, help="Start nsk_id (default 1)")
    parser.add_argument("--end", type=int, default=4430, help="End nsk_id inclusive (default 4430)")
    parser.add_argument("--ids", type=str, default=None, help="Comma-separated explicit nsk_ids to scrape")
    parser.add_argument("--active-only", action="store_true", help="Only scrape active roster IDs from heya_rikishi_roster")
    parser.add_argument("--workers", type=int, default=4, help="Concurrent worker threads (default 4)")
    parser.add_argument("--delay", type=float, default=0.3, help="Per-worker delay in seconds (default 0.3)")
    parser.add_argument("--no-images", action="store_true", help="Skip downloading 270x474 portraits")
    parser.add_argument("--with-thumbs", action="store_true", help="Also download 60x60 thumbnails for active rikishi")
    parser.add_argument("--refresh", action="store_true", help="Ignore rikishi_scan_state and local HTML cache")
    parser.add_argument("--reparse-cached", action="store_true", help="Re-parse all valid cached HTMLs without network fetch")
    parser.add_argument("--link-staff-only", action="store_true", help="Only run heya_staff <-> rikishi linking")
    args = parser.parse_args()

    conn = get_connection(DB_PATH)
    valid_heya_ids = {r[0] for r in conn.execute("SELECT heya_id FROM heya").fetchall()}

    if args.link_staff_only:
        linked, total = link_staff_to_rikishi(conn)
        print(f"Linked heya_staff -> rikishi: {linked}/{total}")
        conn.close()
        return

    # Determine target ID list
    if args.ids:
        target_ids = [int(x.strip()) for x in args.ids.split(",") if x.strip()]
    elif args.active_only:
        target_ids = [r[0] for r in conn.execute("SELECT DISTINCT nsk_id FROM heya_rikishi_roster ORDER BY nsk_id").fetchall()]
    elif args.reparse_cached:
        target_ids = sorted(
            int(m.group(1))
            for p in (RAW_HTML_DIR / "rikishi").glob("rikishi_*.html")
            if (m := re.match(r"rikishi_(\d+)\.html$", p.name))
        )
    else:
        target_ids = list(range(args.start, args.end + 1))

    # Resume support: skip already scanned IDs unless --refresh or --reparse-cached or explicit --ids
    if not args.refresh and not args.reparse_cached and not args.ids and not args.active_only:
        done_ids = {
            r[0]
            for r in conn.execute("SELECT nsk_id FROM rikishi_scan_state WHERE status IN ('valid', 'empty')").fetchall()
        }
        before = len(target_ids)
        target_ids = [i for i in target_ids if i not in done_ids]
        if before != len(target_ids):
            print(f"Resuming: skipping {before - len(target_ids)} already scanned IDs, {len(target_ids)} remaining.", flush=True)

    print(f"Target rikishi IDs to process: {len(target_ids)} (workers={args.workers}, delay={args.delay}s)", flush=True)

    client = PoliteClient(RAW_HTML_DIR, IMAGES_DIR, delay_seconds=args.delay, refresh=args.refresh)
    valid_cnt = 0
    empty_cnt = 0
    err_cnt = 0
    processed = 0
    batch_pending = 0

    with concurrent.futures.ThreadPoolExecutor(max_workers=max(1, args.workers)) as pool:
        # Submit in chunks so progress & memory stay super clean
        chunk_size = 100
        for c_start in range(0, len(target_ids), chunk_size):
            chunk = target_ids[c_start : c_start + chunk_size]
            futs = [
                pool.submit(
                    process_one_id,
                    nid,
                    client,
                    valid_heya_ids,
                    not args.no_images,
                    args.with_thumbs,
                )
                for nid in chunk
            ]
            for fut in concurrent.futures.as_completed(futs):
                res = fut.result()
                processed += 1
                nid = res["nsk_id"]
                st = res["state"]
                ts = now_iso()

                conn.execute(
                    """
                    INSERT INTO rikishi_scan_state (nsk_id, status, http_status, title, updated_at)
                    VALUES (?, ?, ?, ?, ?)
                    ON CONFLICT(nsk_id) DO UPDATE SET
                        status=excluded.status, http_status=excluded.http_status,
                        title=excluded.title, updated_at=excluded.updated_at
                    """,
                    (nid, st, res["http_status"], res["title"], ts),
                )
                if st == "valid":
                    upsert_rikishi_bundle(conn, res["row"], res["qas"], res["hoshis"], res["rels"])
                    valid_cnt += 1
                elif st == "empty":
                    empty_cnt += 1
                else:
                    err_cnt += 1
                    print(f"  ERROR nsk_id={nid}: {res['title']}", flush=True)

                batch_pending += 1
                if batch_pending >= 50:
                    conn.commit()
                    batch_pending = 0

            conn.commit()
            batch_pending = 0
            print(
                f"  Progress: {processed}/{len(target_ids)} | valid={valid_cnt}, empty={empty_cnt}, err={err_cnt} | client={client.stats}",
                flush=True,
            )

    linked, staff_total = link_staff_to_rikishi(conn)
    total_rikishi = conn.execute("SELECT COUNT(*) FROM rikishi").fetchone()[0]
    set_meta(conn, "rikishi_official_count", str(total_rikishi))
    set_meta(conn, "phase2_last_run_at", now_iso())
    conn.commit()
    conn.close()
    print(f"DONE! Total rikishi in DB: {total_rikishi} | Linked staff->rikishi: {linked}/{staff_total}")
    print(f"Final client stats: {client.stats}")


if __name__ == "__main__":
    main()
