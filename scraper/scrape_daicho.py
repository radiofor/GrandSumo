"""Phase 3 Scraper: Official Historical Archive (ResultRikishiDataDaicho, 2013/01..2026/11).

Captures 100% of all 4 archive modules across all 83 bashos and all 6 divisions:
  1. champions  (各段の優勝力士・三賞力士)
  2. banzuke    (番付表, auto-paginating page=1,2,3... + official pref_id links)
  3. hoshitori  (星取表, East & West across all 6 divisions -> final W/L/A + 15-day grid)
  4. torikumi   (取組結果, Days 1..15 across all 6 divisions + 優勝決定戦 + kimarite_id + PDF links)

Usage:
    python scrape_daicho.py --bashos 201301,202611 --workers 4 --delay 0.25
    python scrape_daicho.py --only champions,banzuke,hoshitori --workers 5 --delay 0.25
    python scrape_daicho.py --only torikumi --workers 6 --delay 0.2
    python scrape_daicho.py --all --workers 6 --delay 0.2
"""
from __future__ import annotations

import argparse
import concurrent.futures
import json
import re
from typing import Any, Dict, List, Optional, Tuple

from db import get_connection, now_iso, set_meta
from http_client import PoliteClient
from jp_utils import (
    clean_text,
    parse_career_record,
    parse_jp_basho,
    parse_jp_date,
    split_name_and_kana,
    strip_tags,
)
from scrape_heya import DATA_DIR, DB_PATH, IMAGES_DIR, RAW_HTML_DIR, extract_main_content

REFERER_SEARCH = "https://www.sumo.or.jp/ResultRikishiDataDaicho/search/"

DIVISIONS = {
    1: "幕内",
    2: "十両",
    3: "幕下",
    4: "三段目",
    5: "序二段",
    6: "序ノ口",
}

YUSHO_DIV_MAP = {
    "幕内優勝": 1,
    "十両優勝": 2,
    "幕下優勝": 3,
    "三段目優勝": 4,
    "序二段優勝": 5,
    "序ノ口優勝": 6,
}

HOSHITORI_ICON_CODE = {
    "result_ic01.gif": "W",
    "result_ic02.gif": "L",
    "result_ic03.gif": "W",
    "result_ic03_new.gif": "W",
    "result_ic04.gif": "L",
    "result_ic04_new.gif": "L",
    "result_ic05.gif": "FW",
    "result_ic05_new.gif": "FW",
    "result_ic06.gif": "FL",
    "result_ic06_new.gif": "FL",
    "result_ic07.gif": "A",
    "result_ic07_new.gif": "A",
    "result_ic08.gif": "D",
    "result_ic08_new.gif": "D",
}


def all_official_basho_ids(start_year: int = 2013, end_year: int = 2026, end_month: int = 11) -> List[str]:
    """Generate all valid official archive basho YYYYMM IDs (201301..202611, excluding cancelled 202005)."""
    out = []
    for y in range(start_year, end_year + 1):
        for m in (1, 3, 5, 7, 9, 11):
            if y == 2020 and m == 5:
                continue  # COVID-19 cancelled
            if y == end_year and m > end_month:
                continue
            out.append(f"{y:04d}{m:02d}")
    return out


def is_valid_daicho_html(html_text: str) -> bool:
    return bool(html_text) and ("404 Not Found" not in html_text[:2000]) and ("mainContent" in html_text)


def parse_basho_header_info(html_text: str, basho_id: str) -> Tuple[Optional[int], str]:
    """Extract official numeric basho_id (556..638) and Japanese basho name from banzuke/torikumi HTML."""
    official_id = None
    for pat in (r"banzuke\((\d+),", r"torikumi\(\d+,\d+,(\d+)\)", r"hoshitori\(\d+,(\d+),"):
        m = re.search(pat, html_text)
        if m:
            official_id = int(m.group(1))
            break

    name_jp = ""
    m_h2 = re.search(r'<h2 class="mdTtl2">\s*<span[^>]*>(.*?)</span>', html_text, flags=re.S)
    if m_h2:
        t = strip_tags(m_h2.group(1))
        # e.g. '令和八年 十一月場所 番付表' -> '令和八年十一月場所'
        m_bn = re.search(r"((?:平成|令和)[^　\s]+年\s*[^　\s]+場所)", t)
        if m_bn:
            name_jp = re.sub(r"\s+", "", m_bn.group(1))
    if not name_jp:
        m_dt = re.search(r'<p class="mdDate">(.*?)</p>', html_text, flags=re.S)
        if m_dt:
            name_jp = strip_tags(m_dt.group(1))
    if not name_jp:
        name_jp = basho_id
    return official_id, name_jp


def parse_champions_page(basho_id: str, html_text: str) -> List[Dict[str, Any]]:
    """Parse /ResultRikishiDataDaicho/champions/ into basho_awards rows."""
    main = extract_main_content(html_text)
    rows: List[Dict[str, Any]] = []

    # Split at id="sansho"
    sansho_split = re.split(r'<div[^>]*id="sansho"[^>]*>', main, maxsplit=1)
    sections = [("yusho", sansho_split[0])]
    if len(sansho_split) > 1:
        sections.append(("sansho", sansho_split[1]))

    for category, sec_html in sections:
        order_counter: Dict[str, int] = {}
        for m in re.finditer(
            r'<h3 class="mdTtl6[^"]*">(.*?)</h3>\s*<table class="mdTable3[^"]*">(.*?)</table>',
            sec_html,
            flags=re.S,
        ):
            award_name = strip_tags(m.group(1))
            tbl_html = m.group(2)
            order_counter[award_name] = order_counter.get(award_name, 0) + 1
            sort_order = order_counter[award_name]

            m_th = re.search(r"<th[^>]*>(.*?)</th>", tbl_html, flags=re.S)
            m_td = re.search(r"<td[^>]*>(.*?)</td>", tbl_html, flags=re.S)
            th_html = m_th.group(1) if m_th else ""
            td_html = m_td.group(1) if m_td else ""

            # Profile link + nsk_id + shikona
            nsk_id = None
            profile_url = None
            shikona = ""
            m_prof = re.search(r'<a[^>]+href="(/ResultRikishiData/profile/(\d+)/?)"[^>]*>(.*?)</a>', th_html, flags=re.S)
            if m_prof:
                profile_url = m_prof.group(1)
                nsk_id = int(m_prof.group(2))
                shikona = strip_tags(m_prof.group(3))

            # Rank is text before <a href=...>
            rank_name = strip_tags(th_html.split("<a", 1)[0]) if "<a" in th_html else None

            # Real name inside full-width （...）
            after_a = th_html.split("</a>", 1)[1] if "</a>" in th_html else th_html
            after_text = strip_tags(after_a)
            m_real = re.search(r"（([^）]+)）", after_text)
            real_name = clean_text(m_real.group(1)) if m_real else None

            # Record inside (...) e.g. (13勝2敗)
            m_rec = re.search(r"\(([^)]*勝[^)]*)\)", after_text)
            if not m_rec:
                m_rec = re.search(r"（([^）]*勝[^）]*)）", after_text)
            record_raw = clean_text(m_rec.group(1)) if m_rec else None
            wins, losses, absences, _ = parse_career_record(record_raw or "")

            if not shikona:
                # Fallback if unlinked
                shikona = strip_tags(th_html).split("（")[0].strip()

            # Parse <td> detail lines:
            # Line 1: '二所ノ関部屋 平成12年6月7日生'
            # Line 2: '石川県河北郡津幡町出身 令和5年5月初土俵'
            td_text = strip_tags(td_html)
            heya_name = None
            birth_raw = None
            birth_iso = None
            shusshin = None
            debut_raw = None
            debut_basho = None

            m_hy = re.search(r"^([^\s]+部屋)", td_text)
            if m_hy:
                heya_name = m_hy.group(1)
            m_bd = re.search(r"((?:明治|大正|昭和|平成|令和)[^\s]+日生)", td_text)
            if m_bd:
                birth_raw = m_bd.group(1)
                birth_iso = parse_jp_date(birth_raw)
            m_sh = re.search(r"(?:生\s+|\n)([^\s]+?)出身", td_text)
            if not m_sh:
                m_sh = re.search(r"([^\s]+?)出身", td_text)
            if m_sh:
                shusshin = clean_text(m_sh.group(1))
            m_db = re.search(r"((?:明治|大正|昭和|平成|令和)[^\s]+初土俵)", td_text)
            if m_db:
                debut_raw = m_db.group(1)
                debut_basho = parse_jp_basho(debut_raw)

            div_code = YUSHO_DIV_MAP.get(award_name, 1 if category == "sansho" else None)

            rows.append(
                {
                    "basho_id": basho_id,
                    "award_category": category,
                    "award_name": award_name,
                    "division_code": div_code,
                    "sort_order": sort_order,
                    "nsk_id": nsk_id,
                    "profile_url": profile_url,
                    "rank_name": rank_name or None,
                    "shikona": shikona,
                    "real_name": real_name,
                    "record_raw": record_raw,
                    "wins": wins,
                    "losses": losses,
                    "absences": absences,
                    "heya_name": heya_name,
                    "birth_date_raw": birth_raw,
                    "birth_date": birth_iso,
                    "shusshin": shusshin,
                    "debut_raw": debut_raw,
                    "debut_basho": debut_basho,
                    "detail_raw": td_text or None,
                }
            )
    return rows


def parse_banzuke_page(
    basho_id: str,
    division_code: int,
    html_text: str,
    start_rank_order: int,
) -> Tuple[List[Dict[str, Any]], List[Tuple[int, str, str]], List[int], int]:
    """Parse one page of banzuke.

    Returns:
        (banzuke_rows, prefectures_list, extra_page_numbers, next_rank_order)
    """
    main = extract_main_content(html_text)
    div_name = DIVISIONS[division_code]

    # Detect pagination links like banzuke(638,3,2)
    extra_pages = sorted(
        set(
            int(p)
            for p in re.findall(rf"banzuke\(\d+,\s*{division_code}\s*,\s*(\d+)\)", main)
            if int(p) > 1
        )
    )

    m_box = re.search(r'<div class="mdBox4"[^>]*>(.*?)</div>\s*(?:</div>|<div id="ticket_PC")', main, flags=re.S)
    box_html = m_box.group(1) if m_box else main

    rows: List[Dict[str, Any]] = []
    prefs: List[Tuple[int, str, str]] = []
    rank_order = start_rank_order

    for tr_m in re.finditer(r'<tr class="bTnone"[^>]*>(.*?)</tr>', box_html, flags=re.S):
        tr_html = tr_m.group(1)
        m_rk = re.search(r'<td class="rank"[^>]*>(.*?)</td>', tr_html, flags=re.S)
        m_e = re.search(r'<td class="east"[^>]*>(.*?)</td>', tr_html, flags=re.S)
        m_w = re.search(r'<td class="west"[^>]*>(.*?)</td>', tr_html, flags=re.S)
        if not m_rk:
            continue
        rank_name = strip_tags(m_rk.group(1))
        rank_order += 1

        for side, td_m in (("east", m_e), ("west", m_w)):
            if not td_m:
                continue
            td_html = td_m.group(1)
            if "display:none" in td_html:
                continue
            m_prof = re.search(r'<a[^>]+href="(/ResultRikishiData/profile/(\d+)/?)"[^>]*>(.*?)</a>', td_html, flags=re.S)
            if not m_prof:
                continue
            profile_url = m_prof.group(1)
            nsk_id = int(m_prof.group(2))
            name_raw = strip_tags(m_prof.group(3))
            shikona, shikona_kana = split_name_and_kana(name_raw)

            pref_id = None
            pref_name = None
            pref_url = None
            m_pref = re.search(r'<a[^>]+href="(/ResultRikishiData/search\?pref_id=(\d+)[^"]*)"[^>]*>(.*?)</a>', td_html, flags=re.S)
            if m_pref:
                pref_url = m_pref.group(1)
                pref_id = int(m_pref.group(2))
                pref_name = strip_tags(m_pref.group(3))
                prefs.append((pref_id, pref_name, pref_url))

            thumb_url = None
            m_img = re.search(r'<img[^>]+src="(/img/sumo_data/rikishi/60x60/[^"]+)"', td_html)
            if m_img and "dummy" not in m_img.group(1):
                thumb_url = m_img.group(1)

            side_jp = "東" if side == "east" else "西"
            rows.append(
                {
                    "basho_id": basho_id,
                    "nsk_id": nsk_id,
                    "division_code": division_code,
                    "division_name": div_name,
                    "side": side,
                    "rank_name": rank_name,
                    "full_rank_name": f"{side_jp}{rank_name}",
                    "rank_order": rank_order,
                    "shikona": shikona,
                    "shikona_kana": shikona_kana or None,
                    "pref_id": pref_id,
                    "pref_name": pref_name,
                    "pref_url": pref_url,
                    "profile_url": profile_url,
                    "thumb_url": thumb_url,
                }
            )

    return rows, prefs, extra_pages, rank_order


def parse_hoshitori_page(basho_id: str, division_code: int, side: str, html_text: str) -> List[Dict[str, Any]]:
    """Parse one side (east/west) of /ResultRikishiDataDaicho/hoshitori for a division."""
    main = extract_main_content(html_text)
    m_tbl = re.search(r'<table[^>]*id="ew_table"[^>]*>(.*?)</table>', main, flags=re.S)
    if not m_tbl:
        return []

    trs = re.findall(r"<tr[^>]*>.*?</tr>", m_tbl.group(1), flags=re.S)
    results: List[Dict[str, Any]] = []
    idx = 0
    while idx < len(trs):
        tr = trs[idx]
        if 'class="player' not in tr:
            idx += 1
            continue
        # Next tr should be opponent names row
        opp_tr = trs[idx + 1] if idx + 1 < len(trs) else ""

        m_prof = re.search(r'href="(/ResultRikishiData/profile/(\d+)/?)"', tr)
        if not m_prof:
            idx += 1
            continue
        nsk_id = int(m_prof.group(2))

        m_box = re.search(r'<div class="box">(.*?)</div>', tr, flags=re.S)
        box_html = m_box.group(1) if m_box else ""
        # Record is the last <span> inside box (e.g., 13勝2敗 or 0勝0敗7休)
        spans = [strip_tags(s) for s in re.findall(r"<span[^>]*>(.*?)</span>", box_html, flags=re.S)]
        record_raw = spans[-1] if spans else ""
        wins, losses, absences, _ = parse_career_record(record_raw)

        # Day result icons: all <td> after <td class="player ...">
        tds = re.findall(r"<td[^>]*>(.*?)</td>", tr, flags=re.S)
        day_tds = tds[1:]  # skip player td
        opp_tds = re.findall(r"<td[^>]*>(.*?)</td>", opp_tr, flags=re.S) if 'class="bBnone name"' in opp_tr or "name" in opp_tr else []

        days = []
        for d_idx, d_html in enumerate(day_tds, start=1):
            m_im = re.search(r'<img[^>]+src="([^"]+)"[^>]*alt="([^"]*)"', d_html)
            icon_file = ""
            alt = ""
            if m_im:
                icon_file = m_im.group(1).rsplit("/", 1)[-1]
                alt = clean_text(m_im.group(2))
            opp = strip_tags(opp_tds[d_idx - 1]) if d_idx - 1 < len(opp_tds) else ""
            code = HOSHITORI_ICON_CODE.get(icon_file, icon_file)
            if icon_file or opp:
                days.append({"day": d_idx, "icon": icon_file, "alt": alt, "code": code, "opponent": opp})

        results.append(
            {
                "basho_id": basho_id,
                "nsk_id": nsk_id,
                "division_code": division_code,
                "side": side,
                "record_raw": record_raw or None,
                "wins": wins,
                "losses": losses,
                "absences": absences,
                "hoshitori_days_json": json.dumps(days, ensure_ascii=False),
            }
        )
        idx += 2
    return results


def parse_torikumi_player_td(td_html: str) -> Dict[str, Any]:
    m_rk = re.search(r'<span class="rank"[^>]*>(.*?)</span>', td_html, flags=re.S)
    rank = strip_tags(m_rk.group(1)) if m_rk else None

    nsk_id = None
    profile_url = None
    shikona = ""
    m_prof = re.search(r'<a[^>]+href="(/ResultRikishiData/profile/(\d+)/?)"[^>]*>(.*?)</a>', td_html, flags=re.S)
    if m_prof:
        profile_url = m_prof.group(1)
        nsk_id = int(m_prof.group(2))
        shikona = strip_tags(m_prof.group(3))
    else:
        m_nm = re.search(r'<span class="name"[^>]*>(.*?)</span>', td_html, flags=re.S)
        shikona = strip_tags(m_nm.group(1)) if m_nm else ""

    m_pf = re.search(r'<span class="perform"[^>]*>(.*?)</span>', td_html, flags=re.S)
    rec = strip_tags(m_pf.group(1)) if m_pf else None

    return {
        "nsk_id": nsk_id,
        "profile_url": profile_url,
        "rank": rank,
        "shikona": shikona,
        "record_raw": rec,
    }


def parse_torikumi_page(
    basho_id: str,
    official_basho_id: int,
    division_code: int,
    day: int,
    html_text: str,
) -> Tuple[List[Dict[str, Any]], Optional[str]]:
    """Parse /ResultRikishiDataDaicho/torikumi for (basho, division, day), including 優勝決定戦."""
    main = extract_main_content(html_text)
    div_name = DIVISIONS[division_code]

    m_pdf = re.search(r'href="(/pdf/[^"]+\.pdf)"', main, flags=re.I)
    pdf_url = m_pdf.group(1) if m_pdf else None

    bouts: List[Dict[str, Any]] = []
    for tbl_m in re.finditer(r'<table class="mdTable1"[^>]*>(.*?)</table>', main, flags=re.S):
        tbl_html = tbl_m.group(1)
        is_playoff = 1 if "優勝決定戦" in tbl_html else 0
        bout_order = 0

        for tr_m in re.finditer(r"<tr[^>]*>(.*?)</tr>", tbl_html, flags=re.S):
            tr_html = tr_m.group(1)
            if "<th" in tr_html:
                continue
            td_matches = list(re.finditer(r"<td([^>]*)>(.*?)</td>", tr_html, flags=re.S))
            if len(td_matches) < 5:
                continue

            e_attrs, e_html = td_matches[0].group(1), td_matches[0].group(2)
            er_attrs, er_html = td_matches[1].group(1), td_matches[1].group(2)
            _, dec_html = td_matches[2].group(1), td_matches[2].group(2)
            wr_attrs, wr_html = td_matches[3].group(1), td_matches[3].group(2)
            w_attrs, w_html = td_matches[4].group(1), td_matches[4].group(2)

            east = parse_torikumi_player_td(e_html)
            west = parse_torikumi_player_td(w_html)
            if not east["shikona"] and not west["shikona"]:
                continue

            def _icon(h: str) -> Tuple[Optional[str], Optional[str]]:
                m = re.search(r'<img[^>]+src="([^"]+)"[^>]*alt="([^"]*)"', h)
                if m:
                    return m.group(1).rsplit("/", 1)[-1], clean_text(m.group(2))
                return None, None

            e_icon, e_alt = _icon(er_html)
            w_icon, w_alt = _icon(wr_html)

            kimarite_id = None
            m_tech = re.search(r"getTechnic\((\d+)\)", dec_html)
            if m_tech:
                kimarite_id = int(m_tech.group(1))
            kimarite_name = strip_tags(dec_html) or None

            e_win = ("win" in e_attrs) or ("win" in er_attrs) or (e_alt in ("白丸", "不戦勝"))
            w_win = ("win" in w_attrs) or ("win" in wr_attrs) or (w_alt in ("白丸", "不戦勝"))

            if e_win and not w_win:
                winner_side = "east"
                winner_nsk = east["nsk_id"]
            elif w_win and not e_win:
                winner_side = "west"
                winner_nsk = west["nsk_id"]
            elif (e_alt and ("分" in e_alt or "△" in e_alt)) or (kimarite_name and "分" in kimarite_name):
                winner_side = "draw"
                winner_nsk = None
            else:
                winner_side = "none"
                winner_nsk = None

            is_fusensho = 1 if (
                (e_alt and "不戦" in e_alt)
                or (w_alt and "不戦" in w_alt)
                or (kimarite_name and "不戦" in kimarite_name)
                or (e_icon in ("result_ic05.gif", "result_ic06.gif"))
                or (w_icon in ("result_ic05.gif", "result_ic06.gif"))
            ) else 0

            bout_order += 1
            bouts.append(
                {
                    "basho_id": basho_id,
                    "official_basho_id": official_basho_id,
                    "division_code": division_code,
                    "division_name": div_name,
                    "day": day,
                    "is_playoff": is_playoff,
                    "bout_order": bout_order,
                    "east_nsk_id": east["nsk_id"],
                    "east_profile_url": east["profile_url"],
                    "east_rank": east["rank"],
                    "east_shikona": east["shikona"],
                    "east_record_raw": east["record_raw"],
                    "east_result_icon": e_icon,
                    "east_result_alt": e_alt,
                    "west_nsk_id": west["nsk_id"],
                    "west_profile_url": west["profile_url"],
                    "west_rank": west["rank"],
                    "west_shikona": west["shikona"],
                    "west_record_raw": west["record_raw"],
                    "west_result_icon": w_icon,
                    "west_result_alt": w_alt,
                    "winner_side": winner_side,
                    "winner_nsk_id": winner_nsk,
                    "is_fusensho": is_fusensho,
                    "kimarite_id": kimarite_id,
                    "kimarite_name": kimarite_name,
                    "pdf_url": pdf_url,
                }
            )
    return bouts, pdf_url


def upsert_basho(conn, basho_id: str, official_basho_id: int, name_jp: str) -> None:
    y, m = int(basho_id[:4]), int(basho_id[4:6])
    conn.execute(
        """
        INSERT INTO basho (basho_id, official_basho_id, year, month, name_jp, data_source, updated_at)
        VALUES (?, ?, ?, ?, ?, 'official', ?)
        ON CONFLICT(basho_id) DO UPDATE SET
            official_basho_id=COALESCE(excluded.official_basho_id, basho.official_basho_id),
            name_jp=CASE WHEN excluded.name_jp != excluded.basho_id THEN excluded.name_jp ELSE basho.name_jp END,
            updated_at=excluded.updated_at
        """,
        (basho_id, official_basho_id, y, m, name_jp, now_iso()),
    )


def mark_task(conn, task_key: str, status: str, item_count: int, note: str = "") -> None:
    conn.execute(
        """
        INSERT INTO daicho_scan_state (task_key, status, item_count, note, updated_at)
        VALUES (?, ?, ?, ?, ?)
        ON CONFLICT(task_key) DO UPDATE SET
            status=excluded.status, item_count=excluded.item_count,
            note=excluded.note, updated_at=excluded.updated_at
        """,
        (task_key, status, item_count, note, now_iso()),
    )


def run_champions_and_basho_discovery(
    conn,
    client: PoliteClient,
    basho_ids: List[str],
    workers: int,
    refresh: bool,
) -> Dict[str, int]:
    """Ensure every basho has its official_basho_id + name_jp (via banzuke div1) and scrape champions."""
    done_keys = set() if refresh else {
        r[0] for r in conn.execute("SELECT task_key FROM daicho_scan_state WHERE status='done'").fetchall()
    }
    existing_map = {
        r[0]: r[1]
        for r in conn.execute("SELECT basho_id, official_basho_id FROM basho WHERE official_basho_id IS NOT NULL").fetchall()
    }

    # 1. Discover official_basho_id for any basho not yet in basho table (using banzuke div1 POST, cached for reuse!)
    need_meta = [b for b in basho_ids if b not in existing_map]
    if need_meta:
        print(f"[Discovery] Fetching official_basho_id for {len(need_meta)} bashos via banzuke div1...", flush=True)

        def _fetch_meta(bid: str):
            y, m = bid[:4], bid[4:6]
            _, html_text = client.post_html(
                "/ResultRikishiDataDaicho/banzuke/",
                {"year": y, "basho_month": m, "contents": "banzuke"},
                cache_rel_path=f"daicho/{bid}/banzuke_k1_p1.html.gz",
                referer=REFERER_SEARCH,
                save_if_predicate=is_valid_daicho_html,
            )
            oid, name_jp = parse_basho_header_info(html_text, bid)
            return bid, oid, name_jp

        with concurrent.futures.ThreadPoolExecutor(max_workers=workers) as pool:
            for bid, oid, name_jp in pool.map(_fetch_meta, need_meta):
                if oid is None:
                    raise RuntimeError(f"Could not resolve official_basho_id for {bid}")
                upsert_basho(conn, bid, oid, name_jp)
                existing_map[bid] = oid
        conn.commit()
        print(f"[Discovery] Resolved {len(need_meta)} bashos (range: {min(existing_map.values())}..{max(existing_map.values())}).", flush=True)

    # 2. Scrape champions for each basho
    todo_champ = [b for b in basho_ids if f"champions:{b}" not in done_keys]
    if todo_champ:
        print(f"[Champions] Scraping {len(todo_champ)} bashos...", flush=True)

        def _fetch_champ(bid: str):
            y, m = bid[:4], bid[4:6]
            _, html_text = client.post_html(
                "/ResultRikishiDataDaicho/champions/",
                {"year": y, "basho_month": m, "contents": "champions"},
                cache_rel_path=f"daicho/{bid}/champions.html.gz",
                referer=REFERER_SEARCH,
                save_if_predicate=is_valid_daicho_html,
            )
            return bid, parse_champions_page(bid, html_text)

        done_cnt = 0
        with concurrent.futures.ThreadPoolExecutor(max_workers=workers) as pool:
            for bid, award_rows in pool.map(_fetch_champ, todo_champ):
                if award_rows:
                    conn.execute("DELETE FROM basho_awards WHERE basho_id = ?", (bid,))
                for ar in award_rows:
                    conn.execute(
                        """
                        INSERT INTO basho_awards (
                            basho_id, award_category, award_name, division_code, sort_order,
                            nsk_id, profile_url, rank_name, shikona, real_name,
                            record_raw, wins, losses, absences,
                            heya_name, birth_date_raw, birth_date, shusshin, debut_raw, debut_basho, detail_raw
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                        (
                            ar["basho_id"], ar["award_category"], ar["award_name"], ar["division_code"], ar["sort_order"],
                            ar["nsk_id"], ar["profile_url"], ar["rank_name"], ar["shikona"], ar["real_name"],
                            ar["record_raw"], ar["wins"], ar["losses"], ar["absences"],
                            ar["heya_name"], ar["birth_date_raw"], ar["birth_date"], ar["shusshin"], ar["debut_raw"], ar["debut_basho"], ar["detail_raw"],
                        ),
                    )
                mark_task(conn, f"champions:{bid}", "done", len(award_rows))
                done_cnt += 1
                if done_cnt % 20 == 0 or done_cnt == len(todo_champ):
                    conn.commit()
                    print(f"  [Champions] {done_cnt}/{len(todo_champ)} | stats={client.stats}", flush=True)
        conn.commit()

    return existing_map


def run_banzuke(
    conn,
    client: PoliteClient,
    basho_ids: List[str],
    official_map: Dict[str, int],
    workers: int,
    refresh: bool,
) -> None:
    done_keys = set() if refresh else {
        r[0] for r in conn.execute("SELECT task_key FROM daicho_scan_state WHERE status='done'").fetchall()
    }
    tasks = [(b, k) for b in basho_ids for k in range(1, 7) if f"banzuke:{b}:{k}" not in done_keys]
    if not tasks:
        print("[Banzuke] All tasks already done.", flush=True)
        return
    print(f"[Banzuke] Scraping {len(tasks)} (basho, division) groups (auto-paginating)...", flush=True)

    def _fetch_div(item: Tuple[str, int]):
        bid, k = item
        oid = official_map[bid]
        if k == 1:
            _, h1 = client.post_html(
                "/ResultRikishiDataDaicho/banzuke/",
                {"year": bid[:4], "basho_month": bid[4:6], "contents": "banzuke"},
                cache_rel_path=f"daicho/{bid}/banzuke_k1_p1.html.gz",
                referer=REFERER_SEARCH,
                save_if_predicate=is_valid_daicho_html,
            )
        else:
            _, h1 = client.post_html(
                "/ResultRikishiDataDaicho/banzuke",
                {"basho_id": oid, "kakuzuke": k},
                cache_rel_path=f"daicho/{bid}/banzuke_k{k}_p1.html.gz",
                referer=REFERER_SEARCH,
                save_if_predicate=is_valid_daicho_html,
            )

        rows, prefs, extra_pages, next_ord = parse_banzuke_page(bid, k, h1, 0)
        for p in extra_pages:
            _, hp = client.post_html(
                "/ResultRikishiDataDaicho/banzuke",
                {"basho_id": oid, "kakuzuke": k, "page": p},
                cache_rel_path=f"daicho/{bid}/banzuke_k{k}_p{p}.html.gz",
                referer=REFERER_SEARCH,
                save_if_predicate=is_valid_daicho_html,
            )
            r2, pr2, _, next_ord = parse_banzuke_page(bid, k, hp, next_ord)
            rows.extend(r2)
            prefs.extend(pr2)
        return bid, k, rows, prefs

    done_cnt = 0
    ts = now_iso()
    with concurrent.futures.ThreadPoolExecutor(max_workers=workers) as pool:
        for chunk_start in range(0, len(tasks), 30):
            chunk = tasks[chunk_start : chunk_start + 30]
            for bid, k, rows, prefs in pool.map(_fetch_div, chunk):
                for pid, pname, purl in prefs:
                    conn.execute(
                        "INSERT INTO prefectures (pref_id, name, search_url) VALUES (?, ?, ?) ON CONFLICT(pref_id) DO UPDATE SET name=excluded.name",
                        (pid, pname, purl),
                    )
                for r in rows:
                    conn.execute(
                        """
                        INSERT INTO banzuke (
                            basho_id, nsk_id, division_code, division_name, side,
                            rank_name, full_rank_name, rank_order, shikona, shikona_kana,
                            pref_id, pref_name, pref_url, profile_url, thumb_url, updated_at
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT(basho_id, nsk_id) DO UPDATE SET
                            division_code=excluded.division_code,
                            division_name=excluded.division_name,
                            side=excluded.side,
                            rank_name=excluded.rank_name,
                            full_rank_name=excluded.full_rank_name,
                            rank_order=excluded.rank_order,
                            shikona=excluded.shikona,
                            shikona_kana=COALESCE(excluded.shikona_kana, banzuke.shikona_kana),
                            pref_id=excluded.pref_id,
                            pref_name=excluded.pref_name,
                            pref_url=excluded.pref_url,
                            profile_url=excluded.profile_url,
                            thumb_url=COALESCE(excluded.thumb_url, banzuke.thumb_url),
                            updated_at=excluded.updated_at
                        """,
                        (
                            r["basho_id"], r["nsk_id"], r["division_code"], r["division_name"], r["side"],
                            r["rank_name"], r["full_rank_name"], r["rank_order"], r["shikona"], r["shikona_kana"],
                            r["pref_id"], r["pref_name"], r["pref_url"], r["profile_url"], r["thumb_url"], ts,
                        ),
                    )
                mark_task(conn, f"banzuke:{bid}:{k}", "done", len(rows))
                done_cnt += 1
            conn.commit()
            print(f"  [Banzuke] {done_cnt}/{len(tasks)} | stats={client.stats}", flush=True)


def run_hoshitori(
    conn,
    client: PoliteClient,
    basho_ids: List[str],
    official_map: Dict[str, int],
    workers: int,
    refresh: bool,
) -> None:
    done_keys = set() if refresh else {
        r[0] for r in conn.execute("SELECT task_key FROM daicho_scan_state WHERE status='done'").fetchall()
    }
    tasks = [
        (b, k, ew)
        for b in basho_ids
        for k in range(1, 7)
        for ew in (1, 2)
        if f"hoshitori:{b}:{k}:{ew}" not in done_keys
    ]
    if not tasks:
        print("[Hoshitori] All tasks already done.", flush=True)
        return
    print(f"[Hoshitori] Scraping {len(tasks)} (basho, division, side) pages...", flush=True)

    def _fetch_hoshi(item: Tuple[str, int, int]):
        bid, k, ew = item
        oid = official_map[bid]
        side = "east" if ew == 1 else "west"
        _, html_text = client.post_html(
            "/ResultRikishiDataDaicho/hoshitori",
            {"basho_id": oid, "kakuzuke": k, "day": 15, "ew_flg": ew},
            cache_rel_path=f"daicho/{bid}/hoshitori_k{k}_ew{ew}.html.gz",
            referer=REFERER_SEARCH,
            save_if_predicate=is_valid_daicho_html,
        )
        return bid, k, ew, parse_hoshitori_page(bid, k, side, html_text)

    done_cnt = 0
    ts = now_iso()
    with concurrent.futures.ThreadPoolExecutor(max_workers=workers) as pool:
        for chunk_start in range(0, len(tasks), 48):
            chunk = tasks[chunk_start : chunk_start + 48]
            for bid, k, ew, rows in pool.map(_fetch_hoshi, chunk):
                for r in rows:
                    conn.execute(
                        """
                        UPDATE banzuke
                        SET record_raw = ?, wins = ?, losses = ?, absences = ?,
                            hoshitori_days_json = ?, updated_at = ?
                        WHERE basho_id = ? AND nsk_id = ?
                        """,
                        (
                            r["record_raw"], r["wins"], r["losses"], r["absences"],
                            r["hoshitori_days_json"], ts, r["basho_id"], r["nsk_id"],
                        ),
                    )
                mark_task(conn, f"hoshitori:{bid}:{k}:{ew}", "done", len(rows))
                done_cnt += 1
            conn.commit()
            print(f"  [Hoshitori] {done_cnt}/{len(tasks)} | stats={client.stats}", flush=True)


def run_torikumi(
    conn,
    client: PoliteClient,
    basho_ids: List[str],
    official_map: Dict[str, int],
    workers: int,
    refresh: bool,
) -> None:
    done_keys = set() if refresh else {
        r[0] for r in conn.execute("SELECT task_key FROM daicho_scan_state WHERE status='done'").fetchall()
    }
    tasks = [
        (b, k, d)
        for b in basho_ids
        for k in range(1, 7)
        for d in range(1, 16)
        if f"torikumi:{b}:{k}:{d}" not in done_keys
    ]
    if not tasks:
        print("[Torikumi] All tasks already done.", flush=True)
        return
    print(f"[Torikumi] Scraping {len(tasks)} (basho, division, day) pages...", flush=True)

    # Load existing PDF maps per basho
    pdf_maps: Dict[str, Dict[str, str]] = {}
    for r in conn.execute("SELECT basho_id, torikumi_pdfs_json FROM basho"):
        pdf_maps[r[0]] = json.loads(r[1]) if r[1] else {}

    def _fetch_tori(item: Tuple[str, int, int]):
        bid, k, d = item
        oid = official_map[bid]
        try:
            _, html_text = client.post_html(
                "/ResultRikishiDataDaicho/torikumi",
                {"basho_id": oid, "kakuzuke": k, "day": d},
                cache_rel_path=f"daicho/{bid}/torikumi_k{k}_d{d:02d}.html.gz",
                referer=REFERER_SEARCH,
                save_if_predicate=is_valid_daicho_html,
            )
            bouts, pdf_url = parse_torikumi_page(bid, oid, k, d, html_text)
            return bid, k, d, bouts, pdf_url, None
        except Exception as e:
            return bid, k, d, [], None, str(e)

    done_cnt = 0
    err_cnt = 0
    total_bouts = 0
    ts = now_iso()
    dirty_pdfs = set()

    with concurrent.futures.ThreadPoolExecutor(max_workers=workers) as pool:
        for chunk_start in range(0, len(tasks), 30):
            chunk = tasks[chunk_start : chunk_start + 30]
            for bid, k, d, bouts, pdf_url, err in pool.map(_fetch_tori, chunk):
                if err:
                    mark_task(conn, f"torikumi:{bid}:{k}:{d}", "error", 0, err[:200])
                    err_cnt += 1
                    print(f"  ERROR torikumi:{bid}:{k}:{d} -> {err[:120]}", flush=True)
                    continue
                if not bouts:
                    continue
                conn.execute(
                    "DELETE FROM torikumi WHERE basho_id = ? AND division_code = ? AND day = ?",
                    (bid, k, d),
                )
                for b in bouts:
                    conn.execute(
                        """
                        INSERT INTO torikumi (
                            basho_id, official_basho_id, division_code, division_name, day,
                            is_playoff, bout_order,
                            east_nsk_id, east_profile_url, east_rank, east_shikona, east_record_raw,
                            east_result_icon, east_result_alt,
                            west_nsk_id, west_profile_url, west_rank, west_shikona, west_record_raw,
                            west_result_icon, west_result_alt,
                            winner_side, winner_nsk_id, is_fusensho,
                            kimarite_id, kimarite_name, pdf_url, updated_at
                        ) VALUES (
                            ?, ?, ?, ?, ?,
                            ?, ?,
                            ?, ?, ?, ?, ?,
                            ?, ?,
                            ?, ?, ?, ?, ?,
                            ?, ?,
                            ?, ?, ?,
                            ?, ?, ?, ?
                        )
                        """,
                        (
                            b["basho_id"], b["official_basho_id"], b["division_code"], b["division_name"], b["day"],
                            b["is_playoff"], b["bout_order"],
                            b["east_nsk_id"], b["east_profile_url"], b["east_rank"], b["east_shikona"], b["east_record_raw"],
                            b["east_result_icon"], b["east_result_alt"],
                            b["west_nsk_id"], b["west_profile_url"], b["west_rank"], b["west_shikona"], b["west_record_raw"],
                            b["west_result_icon"], b["west_result_alt"],
                            b["winner_side"], b["winner_nsk_id"], b["is_fusensho"],
                            b["kimarite_id"], b["kimarite_name"], b["pdf_url"], ts,
                        ),
                    )
                if pdf_url:
                    pm = pdf_maps.setdefault(bid, {})
                    if pm.get(str(d)) != pdf_url:
                        pm[str(d)] = pdf_url
                        dirty_pdfs.add(bid)
                mark_task(conn, f"torikumi:{bid}:{k}:{d}", "done", len(bouts))
                done_cnt += 1
                total_bouts += len(bouts)

            for bid in dirty_pdfs:
                conn.execute(
                    "UPDATE basho SET torikumi_pdfs_json = ?, updated_at = ? WHERE basho_id = ?",
                    (json.dumps(pdf_maps[bid], ensure_ascii=False, sort_keys=True), ts, bid),
                )
            dirty_pdfs.clear()
            conn.commit()
            print(f"  [Torikumi] {done_cnt}/{len(tasks)} pages (err={err_cnt}) | bouts={total_bouts} | stats={client.stats}", flush=True)


def main() -> None:
    parser = argparse.ArgumentParser(description="Scrape official Grand Sumo historical archive (2013..2026).")
    parser.add_argument("--bashos", type=str, default=None, help="Comma-separated YYYYMM basho IDs (default: all 83)")
    parser.add_argument(
        "--only",
        type=str,
        default="champions,banzuke,hoshitori,torikumi",
        help="Comma-separated subset of: champions,banzuke,hoshitori,torikumi",
    )
    parser.add_argument("--workers", type=int, default=5, help="Concurrent worker threads (default 5)")
    parser.add_argument("--delay", type=float, default=0.25, help="Per-worker delay seconds (default 0.25)")
    parser.add_argument("--refresh", action="store_true", help="Ignore daicho_scan_state & cached HTMLs")
    args = parser.parse_args()

    basho_ids = (
        [x.strip() for x in args.bashos.split(",") if x.strip()]
        if args.bashos
        else all_official_basho_ids()
    )
    steps = {x.strip().lower() for x in args.only.split(",") if x.strip()}

    conn = get_connection(DB_PATH)
    client = PoliteClient(RAW_HTML_DIR, IMAGES_DIR, delay_seconds=args.delay, refresh=args.refresh)

    # Always resolve official_basho_ids; run champions if requested
    if "champions" in steps:
        official_map = run_champions_and_basho_discovery(conn, client, basho_ids, args.workers, args.refresh)
    else:
        # Resolve only basho discovery without champions
        existing_map = {
            r[0]: r[1]
            for r in conn.execute("SELECT basho_id, official_basho_id FROM basho WHERE official_basho_id IS NOT NULL").fetchall()
        }
        missing = [b for b in basho_ids if b not in existing_map]
        if missing:
            official_map = run_champions_and_basho_discovery(conn, client, missing, args.workers, args.refresh)
            official_map.update(existing_map)
        else:
            official_map = existing_map

    if "banzuke" in steps:
        run_banzuke(conn, client, basho_ids, official_map, args.workers, args.refresh)
    if "hoshitori" in steps:
        run_hoshitori(conn, client, basho_ids, official_map, args.workers, args.refresh)
    if "torikumi" in steps:
        run_torikumi(conn, client, basho_ids, official_map, args.workers, args.refresh)

    set_meta(conn, "phase3_last_run_at", now_iso())
    conn.commit()
    conn.close()
    print(f"Phase 3 run COMPLETE! Final client stats: {client.stats}")


if __name__ == "__main__":
    main()
