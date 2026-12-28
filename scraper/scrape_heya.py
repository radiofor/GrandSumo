"""Phase 1 Scraper: Complete Heya (45 stables) + All Linked Staff Profiles & Portraits.

Usage:
    python scrape_heya.py                # Full Phase 1 (45 heyas + all staff profiles + portraits)
    python scrape_heya.py --heya-only    # Only scrape the 45 heya pages
    python scrape_heya.py --no-images    # Skip portrait image downloads
    python scrape_heya.py --refresh      # Re-fetch even if cached locally
"""
from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

from db import get_connection, now_iso, set_meta
from http_client import PoliteClient
from jp_utils import (
    clean_text,
    parse_career_record,
    parse_float_measure,
    parse_jp_basho,
    parse_jp_date,
    parse_jp_year_month,
    split_name_and_kana,
    strip_tags,
)

PROJECT_ROOT = Path(__file__).resolve().parent.parent
DATA_DIR = PROJECT_ROOT / "data"
DB_PATH = DATA_DIR / "sumo.db"
RAW_HTML_DIR = DATA_DIR / "raw_html"
IMAGES_DIR = DATA_DIR / "images"

ROLE_MAP = {
    "師匠": "shisho",
    "年寄": "toshiyori",
    "若者頭": "wakamonogashira",
    "世話人": "sewanin",
    "行司": "gyoji",
    "呼出": "yobidashi",
    "床山": "tokoyama",
}


def extract_main_content(html_text: str) -> str:
    m = re.search(r'<div id="mainContent">(.*?)<div id="ticket_PC">', html_text, flags=re.S)
    if m:
        return m.group(1)
    m2 = re.search(r'<div id="mainContent">(.*?)</section>', html_text, flags=re.S)
    if m2:
        return m2.group(1)
    return html_text


def sanitize_table_html(tbl_html: str) -> str:
    """Fix official sumo.or.jp HTML typos such as <td>...場所</dd></tr> and </td></dd><tr."""
    s = re.sub(r"(<td[^>]*>.*?)</dd>", r"\1</td>", tbl_html, flags=re.S | re.I)
    s = re.sub(r"</td>\s*</dd>", "</td></tr>", s, flags=re.S | re.I)
    return s


def parse_kv_table(tbl_html: str) -> Tuple[Optional[str], List[Tuple[str, str, str]]]:
    """Parse an mdTable2 / mdTable3 key-value table.

    Returns:
        (header_cell_raw_html_or_None, list of (th_text, td_text, td_raw_html))
    """
    s = sanitize_table_html(tbl_html)
    header_raw: Optional[str] = None
    m_hdr = re.search(r'<td[^>]*colspan="2"[^>]*>(.*?)</td>', s, flags=re.S | re.I)
    if m_hdr:
        header_raw = m_hdr.group(1)

    pairs: List[Tuple[str, str, str]] = []
    # Sequentially match every <th>...</th> followed by its <td>...</td>
    for m in re.finditer(r"<th[^>]*>(.*?)</th>\s*<td[^>]*>(.*?)</td>", s, flags=re.S | re.I):
        k = strip_tags(m.group(1))
        v_raw = m.group(2)
        v = strip_tags(v_raw)
        if k:
            pairs.append((k, v, v_raw))
    return header_raw, pairs


def parse_heya_index(html_text: str) -> List[Dict[str, Any]]:
    """Parse /ResultRikishiData/sumo_beya/ to get all 45 heyas in 50-on order."""
    main = extract_main_content(html_text)
    heyas: List[Dict[str, Any]] = []
    seen = set()
    for idx, m in enumerate(
        re.finditer(r'<a[^>]+href="(/ResultRikishiDataSumoBeya/detail/(\d+)/)"[^>]*>(.*?)</a>', main, flags=re.S),
        start=1,
    ):
        url = m.group(1)
        heya_id = int(m.group(2))
        name = strip_tags(m.group(3))
        if heya_id in seen:
            continue
        seen.add(heya_id)
        short_name = name[:-2] if name.endswith("部屋") else name
        heyas.append(
            {
                "heya_id": heya_id,
                "name": name,
                "short_name": short_name,
                "display_order": idx,
                "official_url": url,
            }
        )
    return heyas


def parse_former_shikona_cell(td_raw: str) -> Tuple[str, str, str]:
    """Parse e.g. '横綱<span class=\"fnt16\"> 照ノ富士</span><br>（てるのふじ）' or '前頭十一枚目 栃乃藤（とちのふじ）'."""
    # Check span.fnt16 pattern first (師匠 / 年寄)
    m_span = re.search(r"^(.*?)<span[^>]*class=\"fnt16\"[^>]*>(.*?)</span>(.*)$", td_raw, flags=re.S | re.I)
    if m_span:
        rank = strip_tags(m_span.group(1))
        shikona = strip_tags(m_span.group(2))
        rest = strip_tags(m_span.group(3))
        m_kana = re.search(r"[（(]([^）)]+)[）)]", rest)
        kana = clean_text(m_kana.group(1)) if m_kana else ""
        return rank, shikona, kana

    # Plain text pattern (若者頭 / 世話人): '前頭十一枚目 栃乃藤（とちのふじ）'
    txt = strip_tags(td_raw)
    base, kana = split_name_and_kana(txt)
    parts = base.split(" ", 1)
    if len(parts) == 2:
        return parts[0], parts[1], kana
    return "", base, kana


def parse_awards_summary(raw: str) -> Dict[str, Optional[int]]:
    """Parse '優勝10回／殊勲賞3回／敢闘賞3回／技能賞3回'."""
    s = clean_text(raw)
    def _num(pat: str) -> Optional[int]:
        m = re.search(pat, s)
        return int(m.group(1)) if m else None
    return {
        "yusho_makuuchi": _num(r"優勝\s*(\d+)\s*回"),
        "shukun_count": _num(r"殊勲賞\s*(\d+)\s*回"),
        "kanto_count": _num(r"敢闘賞\s*(\d+)\s*回"),
        "gino_count": _num(r"技能賞\s*(\d+)\s*回"),
    }


def parse_heya_detail(heya_meta: Dict[str, Any], html_text: str) -> Tuple[Dict[str, Any], List[Dict[str, Any]], List[Dict[str, Any]]]:
    """Parse a heya detail page completely into (heya_row, staff_rows, roster_rows)."""
    main = extract_main_content(html_text)

    # Area grouping from bottom '<h3 ...>{area}の他の部屋</h3>'
    m_area = re.search(r"<h3[^>]*>([^<]+)の他の部屋</h3>", main)
    area_group = clean_text(m_area.group(1)) if m_area else None

    # Core section before '〇〇の他の部屋'
    main_core = re.split(r"<h3[^>]*>[^<]*の他の部屋</h3>", main)[0]

    # Heya title
    m_h2 = re.search(r"<h2[^>]*>(.*?)</h2>", main_core, flags=re.S)
    heya_name = strip_tags(m_h2.group(1)) if m_h2 else heya_meta["name"]
    short_name = heya_name[:-2] if heya_name.endswith("部屋") else heya_name

    # Top table (mdTable3 type2)
    postal_code = None
    address = None
    heya_extra: Dict[str, str] = {}
    m_top = re.search(r'<table[^>]*class="mdTable3 type2"[^>]*>(.*?)</table>', main_core, flags=re.S)
    if m_top:
        _, top_pairs = parse_kv_table(m_top.group(1))
        for k, v, v_raw in top_pairs:
            if k == "所在地":
                m_zip = re.search(r"〒\s*([0-9\-]+)", v)
                if m_zip:
                    postal_code = m_zip.group(1)
                # Strip postal code from address
                addr = re.sub(r"〒\s*[0-9\-]+\s*", "", v).strip()
                address = addr
            else:
                heya_extra[k] = v

    heya_row = {
        "heya_id": heya_meta["heya_id"],
        "name": heya_name,
        "short_name": short_name,
        "postal_code": postal_code,
        "address": address,
        "area_group": area_group,
        "display_order": heya_meta["display_order"],
        "official_url": heya_meta["official_url"],
        "extra_fields_json": json.dumps(heya_extra, ensure_ascii=False) if heya_extra else None,
    }

    staff_rows: List[Dict[str, Any]] = []
    roster_rows: List[Dict[str, Any]] = []

    # Split main_core by <h3> sections
    parts = re.split(r"(<h3[^>]*>.*?</h3>)", main_core, flags=re.S)
    roster_order = 0
    for i in range(1, len(parts), 2):
        sec_title = strip_tags(parts[i])
        sec_body = parts[i + 1] if i + 1 < len(parts) else ""

        if sec_title == "力士":
            # Split by <h4> division headers
            sub_parts = re.split(r"(<h4[^>]*>.*?</h4>)", sec_body, flags=re.S)
            for j in range(1, len(sub_parts), 2):
                division = strip_tags(sub_parts[j])
                div_body = sub_parts[j + 1] if j + 1 < len(sub_parts) else ""
                for tr_m in re.finditer(r"<tr[^>]*>(.*?)</tr>", div_body, flags=re.S):
                    tr_html = tr_m.group(1)
                    m_th = re.search(r"<th[^>]*>(.*?)</th>", tr_html, flags=re.S)
                    m_td = re.search(r"<td[^>]*>(.*?)</td>", tr_html, flags=re.S)
                    if not (m_th and m_td):
                        continue
                    th_html, td_html = m_th.group(1), m_td.group(1)
                    rank_name = strip_tags(th_html)

                    hoshitori_url = None
                    division_code = None
                    side_code = None
                    m_hoshi = re.search(r'href="(/ResultData/hoshitori/(\d+)/(\d+)/?)"', th_html)
                    if m_hoshi:
                        hoshitori_url = m_hoshi.group(1)
                        division_code = int(m_hoshi.group(2))
                        side_code = int(m_hoshi.group(3))

                    m_prof = re.search(r'href="(/ResultRikishiData/profile/(\d+)/?)"', td_html)
                    if not m_prof:
                        continue
                    profile_url = m_prof.group(1)
                    nsk_id = int(m_prof.group(2))

                    m_sh = re.search(r'<span[^>]*class="fnt16"[^>]*>(.*?)</span>', td_html, flags=re.S)
                    shikona = strip_tags(m_sh.group(1)) if m_sh else ""
                    m_kn = re.search(r"[（(]([^）)]+)[）)]", strip_tags(td_html))
                    shikona_kana = clean_text(m_kn.group(1)) if m_kn else ""
                    if not shikona:
                        shikona, shikona_kana = split_name_and_kana(strip_tags(td_html))

                    roster_order += 1
                    roster_rows.append(
                        {
                            "heya_id": heya_meta["heya_id"],
                            "nsk_id": nsk_id,
                            "division": division,
                            "division_code": division_code,
                            "side_code": side_code,
                            "rank_name": rank_name,
                            "shikona": shikona,
                            "shikona_kana": shikona_kana,
                            "profile_url": profile_url,
                            "hoshitori_url": hoshitori_url,
                            "sort_order": roster_order,
                        }
                    )

        elif sec_title in ROLE_MAP:
            role_key = ROLE_MAP[sec_title]
            # Each person is an <h4> followed by <table class="mdTable2">
            sub_parts = re.split(r"(<h4[^>]*>.*?</h4>)", sec_body, flags=re.S)
            role_order = 0
            for j in range(1, len(sub_parts), 2):
                h4_html = sub_parts[j]
                person_body = sub_parts[j + 1] if j + 1 < len(sub_parts) else ""
                m_tbl = re.search(r'<table[^>]*class="mdTable2"[^>]*>(.*?)</table>', person_body, flags=re.S)
                if not m_tbl:
                    continue

                role_order += 1
                m_t1 = re.search(r'class="txt1"[^>]*>(.*?)</span>', h4_html, flags=re.S)
                m_t2 = re.search(r'class="txt2"[^>]*>(.*?)</span>', h4_html, flags=re.S)
                txt1 = strip_tags(m_t1.group(1)) if m_t1 else sec_title
                txt2_raw = m_t2.group(1) if m_t2 else ""
                txt2_clean = strip_tags(txt2_raw)
                person_name, person_kana = split_name_and_kana(txt2_clean)

                # Extract literal <年寄>/<委員>/<主任>/<参与> etc. inside <span><...></span>
                m_grade = re.search(r"<span>\s*<([^<>]+)>\s*</span>", h4_html)
                if m_grade:
                    title_grade = clean_text(m_grade.group(1))
                elif role_key in ("gyoji", "yobidashi", "tokoyama"):
                    title_grade = txt1
                else:
                    title_grade = None

                # Extract profile link if present
                prof_type = None
                prof_id = None
                prof_url = None
                m_oy = re.search(r'href="(/Oyakata/profile/(\d+)/?)"', h4_html)
                m_pr = re.search(r'href="(/Profile/(gyoji|yobidashi|tokoyama)/(\d+)/?)"', h4_html)
                if m_oy:
                    prof_type = "oyakata"
                    prof_id = int(m_oy.group(2))
                    prof_url = m_oy.group(1)
                elif m_pr:
                    prof_type = m_pr.group(2)
                    prof_id = int(m_pr.group(3))
                    prof_url = m_pr.group(1)

                _, kv_pairs = parse_kv_table(m_tbl.group(1))
                row: Dict[str, Any] = {
                    "heya_id": heya_meta["heya_id"],
                    "role": role_key,
                    "role_jp": sec_title,
                    "sort_order": role_order,
                    "official_profile_type": prof_type,
                    "official_profile_id": prof_id,
                    "official_profile_url": prof_url,
                    "name": person_name,
                    "name_kana": person_kana or None,
                    "title_grade": title_grade,
                    "real_name": None,
                    "birth_date_raw": None,
                    "birth_date": None,
                    "shusshin": None,
                    "shusshin_heya_page": None,
                    "debut_raw": None,
                    "debut_basho": None,
                    "former_highest_rank": None,
                    "former_shikona": None,
                    "former_shikona_kana": None,
                    "career_record_raw": None,
                    "career_wins": None,
                    "career_losses": None,
                    "career_absences": None,
                    "career_basho_count": None,
                    "awards_raw": None,
                    "yusho_makuuchi": None,
                    "shukun_count": None,
                    "kanto_count": None,
                    "gino_count": None,
                    "extra_fields": {},
                }

                for k, v, v_raw in kv_pairs:
                    if k == "しこ名":
                        rk, sh, kn = parse_former_shikona_cell(v_raw)
                        row["former_highest_rank"] = rk or None
                        row["former_shikona"] = sh or None
                        row["former_shikona_kana"] = kn or None
                    elif k == "本名":
                        row["real_name"] = v or None
                    elif k == "生年月日":
                        row["birth_date_raw"] = v or None
                        row["birth_date"] = parse_jp_date(v)
                    elif k == "出身地":
                        row["shusshin"] = v or None
                        row["shusshin_heya_page"] = v or None
                    elif k == "初土俵":
                        row["debut_raw"] = v or None
                        row["debut_basho"] = parse_jp_basho(v)
                    elif k == "生涯戦歴":
                        row["career_record_raw"] = v or None
                        w, l, a, b = parse_career_record(v)
                        row["career_wins"] = w
                        row["career_losses"] = l
                        row["career_absences"] = a
                        row["career_basho_count"] = b
                    elif k == "受賞歴":
                        row["awards_raw"] = v or None
                        aw = parse_awards_summary(v)
                        row.update(aw)
                    else:
                        row["extra_fields"][f"heya_page:{k}"] = v

                staff_rows.append(row)
        else:
            if sec_title:
                heya_extra[f"unhandled_h3:{sec_title}"] = strip_tags(sec_body)[:200]
                heya_row["extra_fields_json"] = json.dumps(heya_extra, ensure_ascii=False)

    return heya_row, staff_rows, roster_rows


def parse_kimarite_tendency(sec_html: str) -> Optional[Dict[str, Any]]:
    """Extract past-6-basho kimarite tendency counts, percentages, and summary."""
    items: List[Dict[str, Any]] = []
    # Counts from Google Charts arrayToDataTable
    counts_map: Dict[str, int] = {}
    for m in re.finditer(r"\['([^']+)',\s*(\d+)\]", sec_html):
        tech = clean_text(m.group(1))
        if tech != "Tech":
            counts_map[tech] = int(m.group(2))

    # Percentages from <ol class="txt">
    pct_list: List[Tuple[str, str]] = []
    for m in re.finditer(r"<dt>(.*?)</dt>\s*<dd>(.*?)</dd>", sec_html, flags=re.S):
        pct_list.append((strip_tags(m.group(1)), strip_tags(m.group(2))))

    if pct_list:
        for tech, pct in pct_list:
            items.append({"kimarite": tech, "count": counts_map.get(tech), "percent": pct})
    elif counts_map:
        for tech, cnt in counts_map.items():
            items.append({"kimarite": tech, "count": cnt, "percent": None})

    m_sum = re.search(r'<div class="mdBox5">\s*<p>(.*?)</p>', sec_html, flags=re.S)
    summary = strip_tags(m_sum.group(1)) if m_sum else None
    if not items and not summary:
        return None
    return {"summary": summary, "breakdown": items}


def parse_staff_profile_page(prof_type: str, html_text: str) -> Dict[str, Any]:
    """Parse /Oyakata/profile/{id}/ or /Profile/{gyoji|yobidashi|tokoyama}/{id}/ completely."""
    main = extract_main_content(html_text)
    result: Dict[str, Any] = {"extra_fields": {}}

    # Special page links (if any, e.g., Yokozuna/Ozeki celebration pages)
    special_pages = []
    for m in re.finditer(r'<a[^>]+href="(/IrohaKyokaiInformation/detail\?id=\d+[^"]*)"[^>]*>(.*?)</a>', main, flags=re.S):
        special_pages.append({"title": strip_tags(m.group(2)), "url": m.group(1)})
    if special_pages:
        result["special_pages_json"] = json.dumps(special_pages, ensure_ascii=False)

    # Split by <h3> sections
    parts = re.split(r"(<h3[^>]*>.*?</h3>)", main, flags=re.S)
    for i in range(1, len(parts), 2):
        sec_title = strip_tags(parts[i])
        sec_body = parts[i + 1] if i + 1 < len(parts) else ""

        if sec_title in ("年寄基本情報", "行司基本情報", "呼出基本情報", "床山基本情報"):
            # Portrait image
            m_img = re.search(r'<img[^>]+src="(/img/sumo_data/(?:oyakata|gyoji|yobidashi|tokoyama)/[^"]+)"', sec_body)
            if m_img:
                result["photo_url"] = m_img.group(1)

            m_tbl = re.search(r'<table[^>]*class="mdTable2"[^>]*>(.*?)</table>', sec_body, flags=re.S)
            if m_tbl:
                hdr_raw, pairs = parse_kv_table(m_tbl.group(1))
                if hdr_raw:
                    # Extract kana from header: '(いせがはま)' or '(しきもり せいいちろう)'
                    hdr_lines = [clean_text(x) for x in re.split(r"<br\s*/?>", hdr_raw, flags=re.I)]
                    if len(hdr_lines) >= 2:
                        m_kn = re.search(r"[（(]([^）)]+)[）)]", strip_tags(hdr_lines[1]))
                        if m_kn:
                            result["name_kana"] = clean_text(m_kn.group(1))
                    # Extract title_grade if present after &emsp; in first line
                    if hdr_lines:
                        first_parts = re.split(r"(?:&emsp;|\u2003){2,}", hdr_lines[0])
                        if len(first_parts) >= 2:
                            grade = strip_tags(first_parts[-1])
                            if grade:
                                result["title_grade_profile"] = grade

                for k, v, _ in pairs:
                    if k == "本名":
                        result["real_name"] = v or None
                    elif k == "生年月日":
                        result["birth_date_raw"] = v or None
                        result["birth_date"] = parse_jp_date(v)
                    elif k == "出身地":
                        result["shusshin"] = v or None
                    elif k == "所属部屋":
                        pass  # Already linked via heya_id
                    elif k in ("年寄名履歴", "行司名履歴", "呼出名履歴", "床山名履歴"):
                        result["name_history"] = v or None
                    elif k == "採用年月":
                        result["hired_date_raw"] = v or None
                        result["hired_date"] = parse_jp_year_month(v)
                    elif k == "初土俵":
                        result["debut_raw"] = v or None
                        result["debut_basho"] = parse_jp_basho(v)
                    else:
                        result["extra_fields"][f"{sec_title}:{k}"] = v

        elif sec_title == "力士基本情報":
            m_img = re.search(r'<img[^>]+src="(/img/sumo_data/rikishi/[^"]+)"', sec_body)
            if m_img:
                result["former_rikishi_photo_url"] = m_img.group(1)

            m_tbl = re.search(r'<table[^>]*class="mdTable2"[^>]*>(.*?)</table>', sec_body, flags=re.S)
            if m_tbl:
                hdr_raw, pairs = parse_kv_table(m_tbl.group(1))
                if hdr_raw:
                    sh_name, sh_kana = split_name_and_kana(strip_tags(hdr_raw))
                    if sh_name:
                        result["former_shikona"] = sh_name
                    if sh_kana:
                        result["former_shikona_kana"] = sh_kana

                for k, v, _ in pairs:
                    if k == "所属部屋":
                        result["former_heya"] = v or None
                    elif k == "しこ名履歴":
                        result["former_shikona_history"] = v or None
                    elif k == "身長":
                        result["height_cm"] = parse_float_measure(v)
                    elif k == "体重":
                        result["weight_kg"] = parse_float_measure(v)
                    elif k == "得意技":
                        result["tokuiwaza"] = v or None
                    elif k == "初土俵":
                        result["debut_raw"] = v or None
                        result["debut_basho"] = parse_jp_basho(v)
                    elif k == "新十両":
                        result["shin_juryo_raw"] = v or None
                        result["shin_juryo_basho"] = parse_jp_basho(v)
                    elif k == "新入幕":
                        result["shin_nyumaku_raw"] = v or None
                        result["shin_nyumaku_basho"] = parse_jp_basho(v)
                    elif k == "新三役":
                        result["shin_sanyaku_raw"] = v or None
                        result["shin_sanyaku_basho"] = parse_jp_basho(v)
                    elif k == "大関昇進":
                        result["ozeki_promo_raw"] = v or None
                        result["ozeki_promo_basho"] = parse_jp_basho(v)
                    elif k == "横綱昇進":
                        result["yokozuna_promo_raw"] = v or None
                        result["yokozuna_promo_basho"] = parse_jp_basho(v)
                    elif k == "最高位":
                        result["former_highest_rank"] = v or None
                    elif k == "引退場所":
                        result["intai_raw"] = v or None
                        result["intai_basho"] = parse_jp_basho(v)
                    else:
                        result["extra_fields"][f"力士基本情報:{k}"] = v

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
            for m_dl in re.finditer(r"<dt><img[^>]+alt=\"([^\"]+)\"[^>]*></dt>\s*<dd>(.*?)</dd>", sec_body, flags=re.S):
                label = clean_text(m_dl.group(1))
                val_txt = strip_tags(m_dl.group(2))
                m_n = re.search(r"(\d+)", val_txt)
                if label in prize_col_map and m_n:
                    result[prize_col_map[label]] = int(m_n.group(1))
                else:
                    result["extra_fields"][f"受賞:{label}"] = val_txt

            m_box = re.search(r'<div class="mdBox5">(.*?)</div>', sec_body, flags=re.S)
            if m_box:
                for m_rec in re.finditer(r"<dt>(.*?)</dt>\s*<dd>(.*?)</dd>", m_box.group(1), flags=re.S):
                    rk = strip_tags(m_rec.group(1))
                    rv = strip_tags(m_rec.group(2))
                    w, l, a, b = parse_career_record(rv)
                    if rk == "生涯戦歴":
                        result["career_record_raw"] = rv
                        result["career_wins"] = w
                        result["career_losses"] = l
                        result["career_absences"] = a
                        result["career_basho_count"] = b
                    elif rk == "幕内戦歴":
                        result["makuuchi_record_raw"] = rv
                        result["makuuchi_wins"] = w
                        result["makuuchi_losses"] = l
                        result["makuuchi_absences"] = a
                        result["makuuchi_basho_count"] = b
                    else:
                        result["extra_fields"][f"戦歴:{rk}"] = rv

        elif sec_title == "決まり手の傾向":
            kt = parse_kimarite_tendency(sec_body)
            if kt:
                result["kimarite_tendency_json"] = json.dumps(kt, ensure_ascii=False)

        else:
            if sec_title and not sec_title.endswith("の他の部屋"):
                result["extra_fields"][f"unhandled_h3:{sec_title}"] = strip_tags(sec_body)[:200]

    return result


def upsert_heya(conn, row: Dict[str, Any]) -> None:
    conn.execute(
        """
        INSERT INTO heya (
            heya_id, name, short_name, postal_code, address, area_group,
            display_order, official_url, extra_fields_json, updated_at
        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        ON CONFLICT(heya_id) DO UPDATE SET
            name=excluded.name,
            short_name=excluded.short_name,
            postal_code=excluded.postal_code,
            address=excluded.address,
            area_group=excluded.area_group,
            display_order=excluded.display_order,
            official_url=excluded.official_url,
            extra_fields_json=excluded.extra_fields_json,
            updated_at=excluded.updated_at
        """,
        (
            row["heya_id"],
            row["name"],
            row["short_name"],
            row["postal_code"],
            row["address"],
            row["area_group"],
            row["display_order"],
            row["official_url"],
            row["extra_fields_json"],
            now_iso(),
        ),
    )


def upsert_roster(conn, heya_id: int, roster_rows: List[Dict[str, Any]]) -> None:
    if not roster_rows:
        prev_cnt = conn.execute("SELECT COUNT(*) FROM heya_rikishi_roster WHERE heya_id = ?", (heya_id,)).fetchone()[0]
        if prev_cnt >= 2:
            print(f"  Warning: heya_id={heya_id} parsed 0 roster rows (had {prev_cnt}); preserving existing.", flush=True)
            return
    conn.execute("DELETE FROM heya_rikishi_roster WHERE heya_id = ?", (heya_id,))
    ts = now_iso()
    for r in roster_rows:
        conn.execute(
            """
            INSERT INTO heya_rikishi_roster (
                heya_id, nsk_id, division, division_code, side_code,
                rank_name, shikona, shikona_kana, profile_url, hoshitori_url,
                sort_order, updated_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            (
                r["heya_id"],
                r["nsk_id"],
                r["division"],
                r["division_code"],
                r["side_code"],
                r["rank_name"],
                r["shikona"],
                r["shikona_kana"],
                r["profile_url"],
                r["hoshitori_url"],
                r["sort_order"],
                ts,
            ),
        )


def upsert_staff(conn, row: Dict[str, Any]) -> None:
    extra = row.get("extra_fields") or {}
    extra_json = json.dumps(extra, ensure_ascii=False) if extra else None
    ts = now_iso()
    conn.execute(
        """
        INSERT INTO heya_staff (
            heya_id, role, role_jp, sort_order,
            official_profile_type, official_profile_id, official_profile_url,
            name, name_kana, title_grade, real_name,
            birth_date_raw, birth_date, shusshin, shusshin_heya_page,
            debut_raw, debut_basho, hired_date_raw, hired_date, name_history,
            photo_url, photo_local_path,
            former_rikishi_photo_url, former_rikishi_photo_local_path,
            former_heya, former_highest_rank, former_shikona, former_shikona_kana, former_shikona_history,
            height_cm, weight_kg, tokuiwaza,
            shin_juryo_raw, shin_juryo_basho,
            shin_nyumaku_raw, shin_nyumaku_basho,
            shin_sanyaku_raw, shin_sanyaku_basho,
            ozeki_promo_raw, ozeki_promo_basho,
            yokozuna_promo_raw, yokozuna_promo_basho,
            intai_raw, intai_basho,
            career_record_raw, career_wins, career_losses, career_absences, career_basho_count,
            makuuchi_record_raw, makuuchi_wins, makuuchi_losses, makuuchi_absences, makuuchi_basho_count,
            awards_raw,
            yusho_makuuchi, yusho_juryo, yusho_makushita, yusho_sandanme, yusho_jonidan, yusho_jonokuchi,
            shukun_count, kanto_count, gino_count, kinboshi_count,
            kimarite_tendency_json, special_pages_json, extra_fields_json, updated_at
        ) VALUES (
            ?, ?, ?, ?,
            ?, ?, ?,
            ?, ?, ?, ?,
            ?, ?, ?, ?,
            ?, ?, ?, ?, ?,
            ?, ?,
            ?, ?,
            ?, ?, ?, ?, ?,
            ?, ?, ?,
            ?, ?,
            ?, ?,
            ?, ?,
            ?, ?,
            ?, ?,
            ?, ?,
            ?, ?, ?, ?, ?,
            ?, ?, ?, ?, ?,
            ?,
            ?, ?, ?, ?, ?, ?,
            ?, ?, ?, ?,
            ?, ?, ?, ?
        )
        ON CONFLICT(heya_id, role, name) DO UPDATE SET
            sort_order=excluded.sort_order,
            official_profile_type=excluded.official_profile_type,
            official_profile_id=excluded.official_profile_id,
            official_profile_url=excluded.official_profile_url,
            name_kana=COALESCE(excluded.name_kana, heya_staff.name_kana),
            title_grade=COALESCE(excluded.title_grade, heya_staff.title_grade),
            real_name=COALESCE(excluded.real_name, heya_staff.real_name),
            birth_date_raw=COALESCE(excluded.birth_date_raw, heya_staff.birth_date_raw),
            birth_date=COALESCE(excluded.birth_date, heya_staff.birth_date),
            shusshin=COALESCE(excluded.shusshin, heya_staff.shusshin),
            shusshin_heya_page=COALESCE(excluded.shusshin_heya_page, heya_staff.shusshin_heya_page),
            debut_raw=COALESCE(excluded.debut_raw, heya_staff.debut_raw),
            debut_basho=COALESCE(excluded.debut_basho, heya_staff.debut_basho),
            hired_date_raw=COALESCE(excluded.hired_date_raw, heya_staff.hired_date_raw),
            hired_date=COALESCE(excluded.hired_date, heya_staff.hired_date),
            name_history=COALESCE(excluded.name_history, heya_staff.name_history),
            photo_url=COALESCE(excluded.photo_url, heya_staff.photo_url),
            photo_local_path=COALESCE(excluded.photo_local_path, heya_staff.photo_local_path),
            former_rikishi_photo_url=COALESCE(excluded.former_rikishi_photo_url, heya_staff.former_rikishi_photo_url),
            former_rikishi_photo_local_path=COALESCE(excluded.former_rikishi_photo_local_path, heya_staff.former_rikishi_photo_local_path),
            former_heya=COALESCE(excluded.former_heya, heya_staff.former_heya),
            former_highest_rank=COALESCE(excluded.former_highest_rank, heya_staff.former_highest_rank),
            former_shikona=COALESCE(excluded.former_shikona, heya_staff.former_shikona),
            former_shikona_kana=COALESCE(excluded.former_shikona_kana, heya_staff.former_shikona_kana),
            former_shikona_history=COALESCE(excluded.former_shikona_history, heya_staff.former_shikona_history),
            height_cm=COALESCE(excluded.height_cm, heya_staff.height_cm),
            weight_kg=COALESCE(excluded.weight_kg, heya_staff.weight_kg),
            tokuiwaza=COALESCE(excluded.tokuiwaza, heya_staff.tokuiwaza),
            shin_juryo_raw=COALESCE(excluded.shin_juryo_raw, heya_staff.shin_juryo_raw),
            shin_juryo_basho=COALESCE(excluded.shin_juryo_basho, heya_staff.shin_juryo_basho),
            shin_nyumaku_raw=COALESCE(excluded.shin_nyumaku_raw, heya_staff.shin_nyumaku_raw),
            shin_nyumaku_basho=COALESCE(excluded.shin_nyumaku_basho, heya_staff.shin_nyumaku_basho),
            shin_sanyaku_raw=COALESCE(excluded.shin_sanyaku_raw, heya_staff.shin_sanyaku_raw),
            shin_sanyaku_basho=COALESCE(excluded.shin_sanyaku_basho, heya_staff.shin_sanyaku_basho),
            ozeki_promo_raw=COALESCE(excluded.ozeki_promo_raw, heya_staff.ozeki_promo_raw),
            ozeki_promo_basho=COALESCE(excluded.ozeki_promo_basho, heya_staff.ozeki_promo_basho),
            yokozuna_promo_raw=COALESCE(excluded.yokozuna_promo_raw, heya_staff.yokozuna_promo_raw),
            yokozuna_promo_basho=COALESCE(excluded.yokozuna_promo_basho, heya_staff.yokozuna_promo_basho),
            intai_raw=COALESCE(excluded.intai_raw, heya_staff.intai_raw),
            intai_basho=COALESCE(excluded.intai_basho, heya_staff.intai_basho),
            career_record_raw=COALESCE(excluded.career_record_raw, heya_staff.career_record_raw),
            career_wins=COALESCE(excluded.career_wins, heya_staff.career_wins),
            career_losses=COALESCE(excluded.career_losses, heya_staff.career_losses),
            career_absences=COALESCE(excluded.career_absences, heya_staff.career_absences),
            career_basho_count=COALESCE(excluded.career_basho_count, heya_staff.career_basho_count),
            makuuchi_record_raw=COALESCE(excluded.makuuchi_record_raw, heya_staff.makuuchi_record_raw),
            makuuchi_wins=COALESCE(excluded.makuuchi_wins, heya_staff.makuuchi_wins),
            makuuchi_losses=COALESCE(excluded.makuuchi_losses, heya_staff.makuuchi_losses),
            makuuchi_absences=COALESCE(excluded.makuuchi_absences, heya_staff.makuuchi_absences),
            makuuchi_basho_count=COALESCE(excluded.makuuchi_basho_count, heya_staff.makuuchi_basho_count),
            awards_raw=COALESCE(excluded.awards_raw, heya_staff.awards_raw),
            yusho_makuuchi=COALESCE(excluded.yusho_makuuchi, heya_staff.yusho_makuuchi),
            yusho_juryo=COALESCE(excluded.yusho_juryo, heya_staff.yusho_juryo),
            yusho_makushita=COALESCE(excluded.yusho_makushita, heya_staff.yusho_makushita),
            yusho_sandanme=COALESCE(excluded.yusho_sandanme, heya_staff.yusho_sandanme),
            yusho_jonidan=COALESCE(excluded.yusho_jonidan, heya_staff.yusho_jonidan),
            yusho_jonokuchi=COALESCE(excluded.yusho_jonokuchi, heya_staff.yusho_jonokuchi),
            shukun_count=COALESCE(excluded.shukun_count, heya_staff.shukun_count),
            kanto_count=COALESCE(excluded.kanto_count, heya_staff.kanto_count),
            gino_count=COALESCE(excluded.gino_count, heya_staff.gino_count),
            kinboshi_count=COALESCE(excluded.kinboshi_count, heya_staff.kinboshi_count),
            kimarite_tendency_json=COALESCE(excluded.kimarite_tendency_json, heya_staff.kimarite_tendency_json),
            special_pages_json=COALESCE(excluded.special_pages_json, heya_staff.special_pages_json),
            extra_fields_json=excluded.extra_fields_json,
            updated_at=excluded.updated_at
        """,
        (
            row["heya_id"], row["role"], row["role_jp"], row["sort_order"],
            row.get("official_profile_type"), row.get("official_profile_id"), row.get("official_profile_url"),
            row["name"], row.get("name_kana"), row.get("title_grade"), row.get("real_name"),
            row.get("birth_date_raw"), row.get("birth_date"), row.get("shusshin"), row.get("shusshin_heya_page"),
            row.get("debut_raw"), row.get("debut_basho"), row.get("hired_date_raw"), row.get("hired_date"), row.get("name_history"),
            row.get("photo_url"), row.get("photo_local_path"),
            row.get("former_rikishi_photo_url"), row.get("former_rikishi_photo_local_path"),
            row.get("former_heya"), row.get("former_highest_rank"), row.get("former_shikona"), row.get("former_shikona_kana"), row.get("former_shikona_history"),
            row.get("height_cm"), row.get("weight_kg"), row.get("tokuiwaza"),
            row.get("shin_juryo_raw"), row.get("shin_juryo_basho"),
            row.get("shin_nyumaku_raw"), row.get("shin_nyumaku_basho"),
            row.get("shin_sanyaku_raw"), row.get("shin_sanyaku_basho"),
            row.get("ozeki_promo_raw"), row.get("ozeki_promo_basho"),
            row.get("yokozuna_promo_raw"), row.get("yokozuna_promo_basho"),
            row.get("intai_raw"), row.get("intai_basho"),
            row.get("career_record_raw"), row.get("career_wins"), row.get("career_losses"), row.get("career_absences"), row.get("career_basho_count"),
            row.get("makuuchi_record_raw"), row.get("makuuchi_wins"), row.get("makuuchi_losses"), row.get("makuuchi_absences"), row.get("makuuchi_basho_count"),
            row.get("awards_raw"),
            row.get("yusho_makuuchi"), row.get("yusho_juryo"), row.get("yusho_makushita"), row.get("yusho_sandanme"), row.get("yusho_jonidan"), row.get("yusho_jonokuchi"),
            row.get("shukun_count"), row.get("kanto_count"), row.get("gino_count"), row.get("kinboshi_count"),
            row.get("kimarite_tendency_json"), row.get("special_pages_json"), extra_json, ts,
        ),
    )


def main() -> None:
    parser = argparse.ArgumentParser(description="Scrape all Sumo Heyas and their staff profiles.")
    parser.add_argument("--delay", type=float, default=0.5, help="Seconds between live HTTP requests (default 0.5)")
    parser.add_argument("--heya-only", action="store_true", help="Only scrape the 45 heya pages, skip staff detail pages")
    parser.add_argument("--no-images", action="store_true", help="Skip downloading official portrait images")
    parser.add_argument("--refresh", action="store_true", help="Ignore local cache and re-download")
    args = parser.parse_args()

    client = PoliteClient(RAW_HTML_DIR, IMAGES_DIR, delay_seconds=args.delay, refresh=args.refresh)
    conn = get_connection(DB_PATH)

    print("[1/3] Fetching Heya index page...", flush=True)
    _, idx_html = client.fetch_html("/ResultRikishiData/sumo_beya/", "heya/sumo_beya_index.html")
    heyas = parse_heya_index(idx_html)
    print(f"      Found {len(heyas)} heyas on official index.", flush=True)

    all_staff_to_enrich: List[Dict[str, Any]] = []
    total_roster = 0
    total_staff = 0

    print("[2/3] Fetching and parsing all Heya detail pages...", flush=True)
    for idx, hm in enumerate(heyas, start=1):
        hid = hm["heya_id"]
        _, h_html = client.fetch_html(hm["official_url"], f"heya/heya_{hid}.html")
        heya_row, staff_rows, roster_rows = parse_heya_detail(hm, h_html)

        with conn:
            upsert_heya(conn, heya_row)
            upsert_roster(conn, hid, roster_rows)
            for srow in staff_rows:
                upsert_staff(conn, srow)

        total_roster += len(roster_rows)
        total_staff += len(staff_rows)
        for srow in staff_rows:
            if srow.get("official_profile_url"):
                all_staff_to_enrich.append(srow)

        if idx % 10 == 0 or idx == len(heyas):
            print(f"      Heya progress: {idx}/{len(heyas)} (roster={total_roster}, staff={total_staff})", flush=True)

    set_meta(conn, "heya_count", str(len(heyas)))
    set_meta(conn, "heya_roster_count", str(total_roster))
    set_meta(conn, "heya_staff_count", str(total_staff))
    conn.commit()

    if args.heya_only:
        print(f"Done (--heya-only). Client stats: {client.stats}")
        conn.close()
        return

    print(f"[3/3] Fetching and parsing {len(all_staff_to_enrich)} linked staff profile pages...", flush=True)
    for idx, srow in enumerate(all_staff_to_enrich, start=1):
        ptype = srow["official_profile_type"]
        pid = srow["official_profile_id"]
        purl = srow["official_profile_url"]
        cache_path = f"staff/{ptype}/{ptype}_{pid}.html"

        status, p_html = client.fetch_html(purl, cache_path)
        if status == 200 and p_html:
            prof = parse_staff_profile_page(ptype, p_html)
            # Merge extra_fields cleanly
            merged_extra = dict(srow.get("extra_fields") or {})
            merged_extra.update(prof.pop("extra_fields", {}))

            # Preserve title_grade from heya page if present; fallback to profile page
            tg_prof = prof.pop("title_grade_profile", None)
            if not srow.get("title_grade") and tg_prof:
                srow["title_grade"] = tg_prof

            # Merge all parsed profile fields (profile page has richer shusshin, milestones, photos, etc.)
            for k, v in prof.items():
                if v is not None:
                    srow[k] = v
            srow["extra_fields"] = merged_extra

            if not args.no_images:
                if srow.get("photo_url"):
                    srow["photo_local_path"] = client.download_image(srow["photo_url"])
                if srow.get("former_rikishi_photo_url"):
                    srow["former_rikishi_photo_local_path"] = client.download_image(srow["former_rikishi_photo_url"])

            with conn:
                upsert_staff(conn, srow)
        else:
            print(f"      WARNING: Failed to fetch {purl} (status={status})", flush=True)

        if idx % 25 == 0 or idx == len(all_staff_to_enrich):
            print(f"      Staff profile progress: {idx}/{len(all_staff_to_enrich)} | stats={client.stats}", flush=True)

    set_meta(conn, "phase1_completed_at", now_iso())
    conn.commit()
    conn.close()
    print(f"Phase 1 COMPLETE! DB: {DB_PATH}")
    print(f"Final client stats: {client.stats}")


if __name__ == "__main__":
    main()
