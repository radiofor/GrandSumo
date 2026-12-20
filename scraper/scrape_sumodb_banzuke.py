"""Phase 5B: Scrape SumoDB Yusho.aspx (1757..2026), Sansho.aspx (1947..2026),
and ALL historical Banzuke.aspx rich pages (1757..2026, 831 bashos) including:
  - Basho venue_jp, Japanese title, exact start/end dates
  - All 8 divisions (幕内..序ノ口 + 前相撲 + 番付外)
  - New highest rank, division debut, retired highlights, award marks (優/同/準/技/殊/敢)
  - Per-basho heya, university, height/weight (merged into rikishi_measurements), hoshi stars
  - Previous basho rank/record & promotion/demotion indicators
  - Per-basho 改名力士一覧, 新弟子一覧, 引退力士一覧
  - Deterministic 2013..2026 nsk_id <-> sumodb_id <-> sumo_api_id lossless merging!

Pure Python 3 stdlib. Resumable via disk .html.gz cache and phase5_scan_state.
"""
from __future__ import annotations

import argparse
import concurrent.futures
import datetime
import re
import sqlite3
import sys
import time
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

sys.path.insert(0, str(Path(__file__).resolve().parent))
from db import get_connection, now_iso, set_meta
from http_client import PoliteClient
from jp_utils import clean_text, normalize_search_text, parse_jp_date, strip_tags
from rikishi_utils import (
    DIVISION_CODE_TO_NAME,
    DIVISION_NAME_TO_CODE,
    compute_rank_value,
    decode_hoshi_html,
    expand_sumodb_rank_name,
    merge_rikishi_rows,
    parse_height_weight_jp,
    parse_sumodb_tooltip,
)

SUMODB_BASE = "https://sumodb.sumogames.de"


def _is_ascii_only(s: Optional[str]) -> bool:
    if not s:
        return True
    try:
        s.encode("ascii")
        return True
    except UnicodeEncodeError:
        return False


def _parse_record_and_awards(raw: str) -> Tuple[Optional[str], Optional[int], Optional[int], Optional[int], Optional[str]]:
    """Parse '13勝2敗 優' or '7勝2敗6休' or '13勝2敗 同技' -> (record_raw, w, l, a, award_marks)."""
    s = clean_text(raw)
    if not s or s == "&nbsp;":
        return None, None, None, None, None
    # Strip trailing arrow if present
    s_clean = s.replace("↑", "").replace("↓", "").strip()
    w = re.search(r"(\d+)\s*勝", s_clean)
    l = re.search(r"(\d+)\s*敗", s_clean)
    a = re.search(r"(\d+)\s*休", s_clean)
    wins = int(w.group(1)) if w else None
    losses = int(l.group(1)) if l else None
    absences = int(a.group(1)) if a else (0 if (w or l) else None)
    awards = "".join(ch for ch in s_clean if ch in "優同準技殊敢")
    return s_clean, wins, losses, absences, (awards or None)


def _extract_rikishi_link(cell_html: str) -> Tuple[Optional[int], str, Dict[str, Optional[str]]]:
    """Extract (sumodb_id, shikona, tooltip_dict) from a SumoDB table cell."""
    m = re.search(
        r"<a\b([^>]*?)href=['\"]Rikishi\.aspx\?r=(\d+)[^'\"]*['\"]([^>]*?)>(.*?)</a>",
        cell_html,
        re.S | re.I,
    )
    if not m:
        return None, strip_tags(cell_html), {}
    attrs = (m.group(1) + " " + m.group(3))
    sdb_id = int(m.group(2))
    shikona = strip_tags(m.group(4))
    tm = re.search(r"title=['\"]([^'\"]*)['\"]", attrs, re.I)
    tip = parse_sumodb_tooltip(tm.group(1)) if tm else {}
    return sdb_id, shikona, tip


def _parse_td_list(tr_html: str) -> List[Tuple[str, str, int]]:
    """Parse <td> cells in a <tr> returning [(attrs, inner_html, colspan)]."""
    out = []
    for m in re.finditer(r"<td([^>]*)>(.*?)</td>", tr_html, re.S | re.I):
        attrs = m.group(1)
        body = m.group(2)
        cm = re.search(r"colspan=['\"]?(\d+)", attrs, re.I)
        colspan = int(cm.group(1)) if cm else 1
        out.append((attrs, body, colspan))
    return out


# =============================================================================
# 1. Yusho.aspx & Sansho.aspx
# =============================================================================

def scrape_yusho_and_sansho(client: PoliteClient, conn: sqlite3.Connection) -> Dict[str, int]:
    print("=== Step 5B.1: Scraping SumoDB Yusho.aspx & Sansho.aspx ===", flush=True)
    y_url = f"{SUMODB_BASE}/Yusho.aspx?l=j"
    status, y_html = client.fetch_html(y_url, cache_rel_path="sumodb/yusho.html.gz", global_pacing=True)
    if status != 200 or not y_html:
        raise RuntimeError(f"Failed to fetch Yusho.aspx: HTTP {status}")

    s_url = f"{SUMODB_BASE}/Sansho.aspx?l=j"
    status2, s_html = client.fetch_html(s_url, cache_rel_path="sumodb/sansho.html.gz", global_pacing=True)
    if status2 != 200 or not s_html:
        raise RuntimeError(f"Failed to fetch Sansho.aspx: HTTP {status2}")

    # Build sumodb_id -> rikishi.id cache
    sdb_to_rid = {
        int(r[0]): int(r[1])
        for r in conn.execute("SELECT sumodb_id, id FROM rikishi WHERE sumodb_id IS NOT NULL").fetchall()
    }

    y_count = 0
    m_yt = re.search(r"<table[^>]*class=['\"]yusho['\"][^>]*>(.*?)</table>", y_html, re.S | re.I)
    if m_yt:
        trs = re.findall(r"<tr[^>]*>(.*?)</tr>", m_yt.group(1), re.S | re.I)
        for tr in trs[1:]:
            tds = _parse_td_list(tr)
            if not tds:
                continue
            bm = re.search(r"b=(\d{6})", tds[0][1])
            if not bm:
                continue
            basho_id = bm.group(1)
            basho_label = strip_tags(tds[0][1])

            # Expand colspans into 12 division cells (6 pairs of [winner_cell, record_cell])
            expanded: List[Tuple[str, str]] = []
            for attrs, body, cs in tds[1:]:
                expanded.append((attrs, body))
                for _ in range(cs - 1):
                    expanded.append(("", ""))

            for div_idx in range(6):
                c_win_idx = div_idx * 2
                c_rec_idx = div_idx * 2 + 1
                if c_win_idx >= len(expanded):
                    break
                win_html = expanded[c_win_idx][1]
                rec_html = expanded[c_rec_idx][1] if c_rec_idx < len(expanded) else ""
                if not strip_tags(win_html):
                    continue
                div_code = div_idx + 1
                div_name = DIVISION_CODE_TO_NAME[div_code]
                rec_txt = strip_tags(rec_html) or None
                has_playoff = 1 if "d=16" in rec_html else 0

                # Handle multiple winners separated by <br>
                parts = re.split(r"<br\s*/?>", win_html, flags=re.I)
                sort_order = 0
                for part in parts:
                    pt = strip_tags(part)
                    if not pt or pt == "該当者無し":
                        continue
                    sort_order += 1
                    sdb_id, link_txt, _ = _extract_rikishi_link(part)
                    # link_txt is like '東横綱1 大の里'
                    toks = link_txt.split(" ", 1)
                    if len(toks) == 2:
                        rank_jp, shikona = toks[0], toks[1]
                    else:
                        rank_jp, shikona = None, link_txt or pt
                    cm = re.search(r"\((\d+回目)\)", pt)
                    cnt_note = cm.group(1) if cm else None
                    rid = sdb_to_rid.get(sdb_id) if sdb_id else None
                    conn.execute(
                        """
                        INSERT INTO all_time_yusho (
                            basho_id, basho_label, division_code, division_name, sort_order,
                            sumodb_id, rikishi_id, rank_jp, shikona, yusho_count_note,
                            record_raw, has_playoff
                        )
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT(basho_id, division_code, sort_order) DO UPDATE SET
                            basho_label=excluded.basho_label, sumodb_id=excluded.sumodb_id,
                            rikishi_id=COALESCE(excluded.rikishi_id, all_time_yusho.rikishi_id),
                            rank_jp=excluded.rank_jp, shikona=excluded.shikona,
                            yusho_count_note=excluded.yusho_count_note,
                            record_raw=excluded.record_raw, has_playoff=excluded.has_playoff
                        """,
                        (
                            basho_id, basho_label, div_code, div_name, sort_order,
                            sdb_id, rid, rank_jp, shikona, cnt_note, rec_txt, has_playoff,
                        ),
                    )
                    y_count += 1

    s_count = 0
    award_cols = ["技能賞", "殊勲賞", "敢闘賞"]
    m_st = re.search(r"<table[^>]*>(.*?)</table>", s_html, re.S | re.I)
    # Find the table containing 技能賞
    for tm in re.finditer(r"<table[^>]*>(.*?)</table>", s_html, re.S | re.I):
        if "技能賞" in tm.group(1) and "殊勲賞" in tm.group(1):
            m_st = tm
            break
    if m_st:
        trs = re.findall(r"<tr[^>]*>(.*?)</tr>", m_st.group(1), re.S | re.I)
        for tr in trs[1:]:
            tds = _parse_td_list(tr)
            if len(tds) < 4:
                continue
            bm = re.search(r"b=(\d{6})", tds[0][1])
            if not bm:
                continue
            basho_id = bm.group(1)
            basho_label = strip_tags(tds[0][1])
            for a_idx, award_name in enumerate(award_cols):
                cell_html = tds[1 + a_idx][1]
                parts = re.split(r"<br\s*/?>", cell_html, flags=re.I)
                sort_order = 0
                for part in parts:
                    pt = strip_tags(part)
                    if not pt or "該当者無し" in pt or pt == "-":
                        continue
                    sort_order += 1
                    sdb_id, link_txt, _ = _extract_rikishi_link(part)
                    toks = link_txt.split(" ", 1)
                    if len(toks) == 2:
                        rank_jp, shikona = toks[0], toks[1]
                    else:
                        rank_jp, shikona = None, link_txt or pt
                    cm = re.search(r"\((\d+回目)\)", pt)
                    cnt_note = cm.group(1) if cm else None
                    rid = sdb_to_rid.get(sdb_id) if sdb_id else None
                    conn.execute(
                        """
                        INSERT INTO all_time_sansho (
                            basho_id, basho_label, award_name, sort_order,
                            sumodb_id, rikishi_id, rank_jp, shikona, award_count_note, display_text
                        )
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT(basho_id, award_name, sort_order) DO UPDATE SET
                            basho_label=excluded.basho_label, sumodb_id=excluded.sumodb_id,
                            rikishi_id=COALESCE(excluded.rikishi_id, all_time_sansho.rikishi_id),
                            rank_jp=excluded.rank_jp, shikona=excluded.shikona,
                            award_count_note=excluded.award_count_note, display_text=excluded.display_text
                        """,
                        (
                            basho_id, basho_label, award_name, sort_order,
                            sdb_id, rid, rank_jp, shikona, cnt_note, pt,
                        ),
                    )
                    s_count += 1

    conn.commit()
    print(f"  [SumoDB] Yusho rows={y_count}, Sansho rows={s_count}", flush=True)
    return {"yusho": y_count, "sansho": s_count}


# =============================================================================
# 2. Banzuke.aspx Rich Parser
# =============================================================================

def parse_banzuke_page(basho_id: str, html_text: str) -> Dict[str, Any]:
    """Parse a rich SumoDB Banzuke.aspx HTML page cleanly into structured dicts."""
    h1_m = re.search(r"<h1[^>]*>(.*?)</h1>", html_text, re.S | re.I)
    title_jp = strip_tags(h1_m.group(1)) if h1_m else ""

    h2s = [strip_tags(x) for x in re.findall(r"<h2[^>]*>(.*?)</h2>", html_text, re.S | re.I)]
    venue_jp = None
    for h2 in h2s:
        if h2 and h2 != "番付情報":
            venue_jp = h2
            break

    h3_m = re.search(r"<h3[^>]*>(.*?)</h3>", html_text, re.S | re.I)
    date_range_jp = strip_tags(h3_m.group(1)) if h3_m else None
    start_date, end_date = None, None
    if date_range_jp:
        parts = re.split(r"[～~\-－]", date_range_jp)
        if len(parts) >= 1:
            start_date = parse_jp_date(parts[0])
        if len(parts) >= 2:
            end_date = parse_jp_date(parts[1])

    entries: List[Dict[str, Any]] = []
    kaimei: List[Dict[str, Any]] = []
    shindeshi: List[Dict[str, Any]] = []
    intai: List[Dict[str, Any]] = []

    for tm in re.finditer(r"<table([^>]*)>(.*?)</table>", html_text, re.S | re.I):
        attrs, body = tm.group(1), tm.group(2)
        if 'class="banzuke"' not in attrs and "class='banzuke'" not in attrs:
            continue
        cap_m = re.search(r"<caption[^>]*>(.*?)</caption>", body, re.S | re.I)
        if not cap_m:
            continue
        caption = strip_tags(cap_m.group(1))
        trs = re.findall(r"<tr[^>]*>(.*?)</tr>", body, re.S | re.I)
        if len(trs) <= 1:
            continue

        # Standard 6 divisions (East/West 17-column rich layout or dynamic header layout)
        if caption in ("幕内", "十両", "幕下", "三段目", "序二段", "序ノ口"):
            div_code = DIVISION_NAME_TO_CODE[caption]
            headers = [strip_tags(x) for x in re.findall(r"<th[^>]*>(.*?)</th>", trs[0], re.S | re.I)]
            if "位" not in headers:
                continue
            rank_col = headers.index("位")
            east_headers = headers[:rank_col]
            west_headers = headers[rank_col + 1 :]

            rank_order = 0
            for tr in trs[1:]:
                raw_tds = _parse_td_list(tr)
                tds: List[Tuple[str, str, int]] = []
                for a, b, cs in raw_tds:
                    tds.append((a, b, 1))
                    for _ in range(cs - 1):
                        tds.append(("", "", 1))
                if len(tds) != len(headers):
                    continue
                rank_order += 1
                rank_short = strip_tags(tds[rank_col][1])

                for side, col_headers, col_tds in (
                    ("east", east_headers, tds[:rank_col]),
                    ("west", west_headers, tds[rank_col + 1 :]),
                ):
                    col_map = {col_headers[i]: col_tds[i] for i in range(len(col_headers))}
                    side_hdr = "東" if side == "east" else "西"
                    if side_hdr not in col_map:
                        continue
                    sh_attrs, sh_html, _ = col_map[side_hdr]
                    sdb_id, shikona, tip = _extract_rikishi_link(sh_html)
                    if not sdb_id or not shikona:
                        continue

                    rec_raw_str = strip_tags(col_map["成績"][1]) if "成績" in col_map else ""
                    record_raw, wins, losses, absences, award_marks = _parse_record_and_awards(rec_raw_str)

                    heya_at_basho = strip_tags(col_map["部屋"][1]) if "部屋" in col_map else None
                    heya_at_basho = heya_at_basho or tip.get("heya")
                    univ = strip_tags(col_map["出身大学"][1]) if "出身大学" in col_map else None
                    univ = univ or None

                    h_cm, w_kg = (None, None)
                    if "身長 体重" in col_map:
                        h_cm, w_kg = parse_height_weight_jp(strip_tags(col_map["身長 体重"][1]))

                    hoshi_str = decode_hoshi_html(col_map["星取表"][1]) if "星取表" in col_map else ""
                    prev_rank = strip_tags(col_map["先位"][1]) if "先位" in col_map else None
                    prev_rank = prev_rank if (prev_rank and prev_rank != "&nbsp;") else None
                    prev_rec = strip_tags(col_map["先成績"][1]) if "先成績" in col_map else None
                    prev_rec = prev_rec if (prev_rec and prev_rec != "&nbsp;") else None

                    is_new_high = 1 if ("border-color:Red" in sh_attrs or "border-color:red" in sh_attrs) else 0
                    is_debut = 1 if ('class="debut"' in sh_attrs or "class='debut'" in sh_attrs) else 0
                    is_retired_at = 1 if ('class="retired"' in sh_attrs or "class='retired'" in sh_attrs) else 0

                    rank_name, full_rank_name = expand_sumodb_rank_name(rank_short, side, div_code)
                    rank_val = compute_rank_value(div_code, rank_short, fallback_num=rank_order)

                    entries.append(
                        {
                            "division_code": div_code,
                            "division_name": caption,
                            "side": side,
                            "rank_order": rank_order,
                            "rank_short_jp": rank_short,
                            "rank_name": rank_name,
                            "full_rank_name": full_rank_name,
                            "rank_value": rank_val,
                            "sumodb_id": sdb_id,
                            "shikona": shikona,
                            "tooltip": tip,
                            "heya_name_at_basho": heya_at_basho,
                            "university": univ,
                            "height_cm": h_cm,
                            "weight_kg": w_kg,
                            "record_raw": record_raw,
                            "wins": wins,
                            "losses": losses,
                            "absences": absences,
                            "award_marks": award_marks,
                            "sumodb_hoshi_str": hoshi_str or None,
                            "prev_rank_jp": prev_rank,
                            "prev_record_raw": prev_rec,
                            "is_new_highest_rank": is_new_high,
                            "is_division_debut": is_debut,
                            "is_retired_at_basho": is_retired_at,
                        }
                    )

        elif caption in ("前相撲", "番付外"):
            div_code = DIVISION_NAME_TO_CODE[caption]
            headers = [strip_tags(x) for x in re.findall(r"<th[^>]*>(.*?)</th>", trs[0], re.S | re.I)]
            rank_order = 0
            for tr in trs[1:]:
                tds = _parse_td_list(tr)
                if len(tds) != len(headers):
                    continue
                col_map = {headers[i]: tds[i] for i in range(len(headers))}
                if "力士名" not in col_map:
                    continue
                sh_attrs, sh_html, _ = col_map["力士名"]
                sdb_id, shikona, tip = _extract_rikishi_link(sh_html)
                if not sdb_id or not shikona:
                    continue
                rank_order += 1
                rec_raw_str = strip_tags(col_map["成績"][1]) if "成績" in col_map else ""
                record_raw, wins, losses, absences, award_marks = _parse_record_and_awards(rec_raw_str)
                heya_at_basho = (strip_tags(col_map["部屋"][1]) if "部屋" in col_map else None) or tip.get("heya")
                univ = (strip_tags(col_map["出身大学"][1]) if "出身大学" in col_map else None) or None
                h_cm, w_kg = (None, None)
                if "身長 体重" in col_map:
                    h_cm, w_kg = parse_height_weight_jp(strip_tags(col_map["身長 体重"][1]))
                prev_rank = strip_tags(col_map["先位"][1]) if "先位" in col_map else None
                prev_rank = prev_rank if (prev_rank and prev_rank != "&nbsp;") else None
                prev_rec = strip_tags(col_map["先成績"][1]) if "先成績" in col_map else None
                prev_rec = prev_rec if (prev_rec and prev_rec != "&nbsp;") else None
                is_new_high = 1 if ("border-color:Red" in sh_attrs or "border-color:red" in sh_attrs) else 0
                is_debut = 1 if ('class="debut"' in sh_attrs or "class='debut'" in sh_attrs) else 0
                is_retired_at = 1 if ('class="retired"' in sh_attrs or "class='retired'" in sh_attrs) else 0

                entries.append(
                    {
                        "division_code": div_code,
                        "division_name": caption,
                        "side": "none",
                        "rank_order": rank_order,
                        "rank_short_jp": "前相" if div_code == 7 else "外",
                        "rank_name": caption,
                        "full_rank_name": caption,
                        "rank_value": 1100 if div_code == 7 else 1200,
                        "sumodb_id": sdb_id,
                        "shikona": shikona,
                        "tooltip": tip,
                        "heya_name_at_basho": heya_at_basho,
                        "university": univ,
                        "height_cm": h_cm,
                        "weight_kg": w_kg,
                        "record_raw": record_raw,
                        "wins": wins,
                        "losses": losses,
                        "absences": absences,
                        "award_marks": award_marks,
                        "sumodb_hoshi_str": None,
                        "prev_rank_jp": prev_rank,
                        "prev_record_raw": prev_rec,
                        "is_new_highest_rank": is_new_high,
                        "is_division_debut": is_debut,
                        "is_retired_at_basho": is_retired_at,
                    }
                )

        elif caption == "改名力士一覧":
            for idx, tr in enumerate(trs[1:], 1):
                tds = _parse_td_list(tr)
                if len(tds) < 4:
                    continue
                sdb_id, new_sh, _ = _extract_rikishi_link(tds[1][1])
                if not new_sh:
                    continue
                kaimei.append(
                    {
                        "sort_order": idx,
                        "rank_jp": strip_tags(tds[0][1]) or None,
                        "sumodb_id": sdb_id,
                        "new_shikona": new_sh,
                        "kana": strip_tags(tds[2][1]) or None,
                        "old_shikona": strip_tags(tds[3][1]) or None,
                    }
                )

        elif caption == "新弟子一覧":
            for idx, tr in enumerate(trs[1:], 1):
                tds = _parse_td_list(tr)
                if len(tds) < 5:
                    continue
                sdb_id, sh, _ = _extract_rikishi_link(tds[0][1])
                if not sh:
                    continue
                bd_raw = strip_tags(tds[4][1]) or None
                shindeshi.append(
                    {
                        "sort_order": idx,
                        "sumodb_id": sdb_id,
                        "shikona": sh,
                        "kana": strip_tags(tds[1][1]) or None,
                        "heya_name": strip_tags(tds[2][1]) or None,
                        "shusshin": strip_tags(tds[3][1]) or None,
                        "birth_date_raw": bd_raw,
                        "birth_date": parse_jp_date(bd_raw) if bd_raw else None,
                    }
                )

        elif caption == "引退力士一覧":
            for idx, tr in enumerate(trs[1:], 1):
                tds = _parse_td_list(tr)
                if len(tds) < 7:
                    continue
                sdb_id, sh, _ = _extract_rikishi_link(tds[1][1])
                if not sh:
                    continue
                bd_raw = strip_tags(tds[5][1]) or None
                intai.append(
                    {
                        "sort_order": idx,
                        "rank_jp": strip_tags(tds[0][1]) or None,
                        "sumodb_id": sdb_id,
                        "shikona": sh,
                        "kana": strip_tags(tds[2][1]) or None,
                        "heya_name": strip_tags(tds[3][1]) or None,
                        "shusshin": strip_tags(tds[4][1]) or None,
                        "birth_date_raw": bd_raw,
                        "birth_date": parse_jp_date(bd_raw) if bd_raw else None,
                        "highest_rank": strip_tags(tds[6][1]) or None,
                    }
                )

    return {
        "basho_id": basho_id,
        "title_jp": title_jp,
        "venue_jp": venue_jp,
        "date_range_jp": date_range_jp,
        "start_date": start_date,
        "end_date": end_date,
        "entries": entries,
        "kaimei": kaimei,
        "shindeshi": shindeshi,
        "intai": intai,
    }


class RikishiResolver:
    """In-memory fast index + deterministic merger for sumodb_id <-> rikishi.id."""

    def __init__(self, conn: sqlite3.Connection):
        self.conn = conn
        self.sdb_to_rid: Dict[int, int] = {}
        self.rid_info: Dict[int, Dict[str, Any]] = {}
        self.unlinked_by_bd_debut: Dict[Tuple[str, str], List[int]] = {}
        self.heya_short_to_id: Dict[str, int] = {}
        self.merges_performed = 0
        self.inserted_new = 0
        self._reload()

    def _reload(self) -> None:
        self.sdb_to_rid.clear()
        self.rid_info.clear()
        self.unlinked_by_bd_debut.clear()
        for r in self.conn.execute(
            """
            SELECT id, nsk_id, sumo_api_id, sumodb_id, shikona, shikona_kana,
                   birth_date, debut_basho, intai_basho, university, data_source
            FROM rikishi
            """
        ).fetchall():
            rid = int(r["id"])
            info = dict(r)
            self.rid_info[rid] = info
            if r["sumodb_id"] is not None:
                self.sdb_to_rid[int(r["sumodb_id"])] = rid
            elif r["nsk_id"] is not None and r["birth_date"] and r["debut_basho"]:
                self.unlinked_by_bd_debut.setdefault((r["birth_date"], r["debut_basho"]), []).append(rid)

        for r in self.conn.execute("SELECT heya_id, short_name, name FROM heya").fetchall():
            self.heya_short_to_id[clean_text(r["short_name"])] = int(r["heya_id"])
            self.heya_short_to_id[clean_text(r["name"])] = int(r["heya_id"])

    def bind_official_to_sumodb(self, official_rid: int, sdb_id: int) -> int:
        """Deterministically link an official rikishi_id to sumodb_id, merging any duplicate row."""
        existing_rid = self.sdb_to_rid.get(sdb_id)
        if existing_rid == official_rid:
            return official_rid
        if existing_rid is not None and existing_rid != official_rid:
            ex_info = self.rid_info.get(existing_rid, {})
            off_info = self.rid_info.get(official_rid, {})
            # Only merge if the existing sumodb_id row does NOT have a different nsk_id!
            if ex_info.get("nsk_id") is None:
                merge_rikishi_rows(self.conn, keep_id=official_rid, drop_id=existing_rid)
                self.merges_performed += 1
                self.sdb_to_rid[sdb_id] = official_rid
                self.rid_info.pop(existing_rid, None)
                if official_rid in self.rid_info:
                    self.rid_info[official_rid]["sumodb_id"] = sdb_id
                return official_rid
            else:
                # Both already have different nsk_ids — do NOT blindly merge! Keep official_rid.
                return official_rid

        # official_rid has no sumodb_id yet (or different? check first)
        off_info = self.rid_info.get(official_rid, {})
        if off_info.get("sumodb_id") is None:
            self.conn.execute("UPDATE rikishi SET sumodb_id = ? WHERE id = ?", (sdb_id, official_rid))
            self.sdb_to_rid[sdb_id] = official_rid
            off_info["sumodb_id"] = sdb_id
        return official_rid

    def resolve_or_create(self, sdb_id: int, shikona: str, tip: Dict[str, Optional[str]], univ: Optional[str], ts: str) -> int:
        rid = self.sdb_to_rid.get(sdb_id)
        if rid is None and tip.get("birth_date") and tip.get("debut_basho"):
            key = (str(tip["birth_date"]), str(tip["debut_basho"]))
            cands = self.unlinked_by_bd_debut.get(key, [])
            for cand_rid in list(cands):
                cinfo = self.rid_info.get(cand_rid)
                if not cinfo or cinfo.get("sumodb_id") is not None:
                    continue
                # Verify surname/shikona or intai match
                c_sh = normalize_search_text(cinfo["shikona"].split(" ")[0]) if cinfo["shikona"] else ""
                s_sh = normalize_search_text(shikona)
                if c_sh == s_sh or (tip.get("intai_basho") and cinfo.get("intai_basho") == tip.get("intai_basho")) or len(cands) == 1:
                    self.conn.execute("UPDATE rikishi SET sumodb_id = ? WHERE id = ?", (sdb_id, cand_rid))
                    self.sdb_to_rid[sdb_id] = cand_rid
                    cinfo["sumodb_id"] = sdb_id
                    rid = cand_rid
                    break

        if rid is not None:
            # Enrich missing Japanese fields / university cleanly without overwriting official data
            info = self.rid_info.get(rid, {})
            updates = {}
            if _is_ascii_only(info.get("shikona")) and not _is_ascii_only(shikona):
                updates["shikona"] = shikona
                updates["shikona_search"] = normalize_search_text(shikona)
                info["shikona"] = shikona
            if not info.get("shikona_kana") and tip.get("kana"):
                updates["shikona_kana"] = tip["kana"]
                info["shikona_kana"] = tip["kana"]
            if univ and not info.get("university"):
                updates["university"] = univ
                info["university"] = univ
            if tip.get("birth_date") and not info.get("birth_date"):
                updates["birth_date"] = tip["birth_date"]
                info["birth_date"] = tip["birth_date"]
            if tip.get("debut_basho") and not info.get("debut_basho"):
                updates["debut_basho"] = tip["debut_basho"]
                info["debut_basho"] = tip["debut_basho"]
            if tip.get("intai_basho") and not info.get("intai_basho"):
                updates["intai_basho"] = tip["intai_basho"]
                info["intai_basho"] = tip["intai_basho"]
            if updates:
                set_clause = ", ".join(f"{k} = ?" for k in updates.keys())
                self.conn.execute(f"UPDATE rikishi SET {set_clause} WHERE id = ?", (*updates.values(), rid))
            return rid

        # Create new historical rikishi row
        heya_name = tip.get("heya")
        heya_id = self.heya_short_to_id.get(heya_name) if heya_name else None
        is_ret = 1 if tip.get("intai_basho") else 0
        cur = self.conn.execute(
            """
            INSERT INTO rikishi (
                sumodb_id, data_source, is_retired,
                shikona, shikona_search, shikona_kana,
                heya_id, heya_name, university,
                birth_date_raw, birth_date, shusshin,
                height_cm, weight_kg,
                debut_basho, intai_basho, highest_rank,
                updated_at
            )
            VALUES (?, 'sumodb', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            (
                sdb_id, is_ret,
                shikona, normalize_search_text(shikona), tip.get("kana"),
                heya_id, heya_name, univ,
                tip.get("birth_date_raw"), tip.get("birth_date"), tip.get("shusshin"),
                tip.get("height_cm"), tip.get("weight_kg"),
                tip.get("debut_basho"), tip.get("intai_basho"), tip.get("highest_rank"),
                ts,
            ),
        )
        rid = int(cur.lastrowid)
        self.sdb_to_rid[sdb_id] = rid
        self.rid_info[rid] = {
            "id": rid,
            "nsk_id": None,
            "sumo_api_id": None,
            "sumodb_id": sdb_id,
            "shikona": shikona,
            "shikona_kana": tip.get("kana"),
            "birth_date": tip.get("birth_date"),
            "debut_basho": tip.get("debut_basho"),
            "intai_basho": tip.get("intai_basho"),
            "university": univ,
            "data_source": "sumodb",
        }
        self.inserted_new += 1
        return rid


def persist_basho_banzuke(
    conn: sqlite3.Connection,
    resolver: RikishiResolver,
    parsed: Dict[str, Any],
    sumodb_label: str,
    ts: str,
) -> int:
    bid = parsed["basho_id"]
    yr, mo = int(bid[:4]), int(bid[4:])

    # 1. Upsert basho row (never overwriting official name_jp or torikumi_pdfs_json)
    exists = conn.execute("SELECT data_source FROM basho WHERE basho_id = ?", (bid,)).fetchone()
    if exists:
        conn.execute(
            """
            UPDATE basho SET
                sumodb_label = COALESCE(?, sumodb_label),
                venue_jp = COALESCE(?, venue_jp),
                date_range_jp = COALESCE(?, date_range_jp),
                start_date = COALESCE(?, start_date),
                end_date = COALESCE(?, end_date),
                name_jp = CASE
                    WHEN data_source = 'official' THEN name_jp
                    WHEN ? != '' THEN ?
                    ELSE name_jp
                END,
                updated_at = ?
            WHERE basho_id = ?
            """,
            (
                sumodb_label, parsed["venue_jp"], parsed["date_range_jp"],
                parsed["start_date"], parsed["end_date"],
                parsed["title_jp"], parsed["title_jp"],
                ts, bid,
            ),
        )
    else:
        conn.execute(
            """
            INSERT INTO basho (
                basho_id, year, month, name_jp, sumodb_label,
                venue_jp, date_range_jp, start_date, end_date,
                data_source, updated_at
            )
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'sumodb', ?)
            """,
            (
                bid, yr, mo, parsed["title_jp"] or f"{yr}年{mo}月場所", sumodb_label,
                parsed["venue_jp"], parsed["date_range_jp"],
                parsed["start_date"], parsed["end_date"], ts,
            ),
        )

    # 2. Load any existing official banzuke rows for this basho to align deterministically!
    off_rows = conn.execute(
        """
        SELECT b.rikishi_id, b.nsk_id, b.division_code, b.side, b.rank_order,
               b.rank_name, b.full_rank_name, b.shikona, r.sumodb_id AS rk_sumodb_id
        FROM banzuke b
        JOIN rikishi r ON r.id = b.rikishi_id
        WHERE b.basho_id = ? AND b.data_source IN ('official', 'merged') AND b.division_code <= 6
        """,
        (bid,),
    ).fetchall()
    off_by_sdb: Dict[int, sqlite3.Row] = {}
    off_by_div_first: Dict[Tuple[int, str], List[sqlite3.Row]] = {}
    off_by_rv: Dict[Tuple[int, str, int], sqlite3.Row] = {}
    for r in off_rows:
        if r["rk_sumodb_id"] is not None:
            off_by_sdb[int(r["rk_sumodb_id"])] = r
        first_tok = clean_text(r["shikona"]).split(" ")[0] if r["shikona"] else ""
        norm_first = normalize_search_text(first_tok)
        if norm_first:
            off_by_div_first.setdefault((int(r["division_code"]), norm_first), []).append(r)
        rv_off = compute_rank_value(int(r["division_code"]), r["rank_name"], fallback_num=int(r["rank_order"]))
        off_by_rv[(int(r["division_code"]), r["side"], rv_off)] = r

    # 3. Persist every banzuke entry
    entry_count = 0
    matched_off_rids = set()
    for e in parsed["entries"]:
        sdb_id = int(e["sumodb_id"])
        div_code = int(e["division_code"])
        side = e["side"]
        rank_order = int(e["rank_order"])
        shikona = e["shikona"]
        norm_sh = normalize_search_text(shikona.split(" ")[0])

        # Deterministic official alignment for 2013..2026 divisions 1..6 (3-tier exact matcher)
        matched_off = None
        if off_rows and div_code <= 6:
            # Tier 1: Already linked exact sumodb_id in this basho
            c1 = off_by_sdb.get(sdb_id)
            if c1 is not None and int(c1["rikishi_id"]) not in matched_off_rids:
                matched_off = c1
            # Tier 2: Exact first-token normalized shikona in same division (handles '逸ノ城 駿' vs '逸ノ城'!)
            if matched_off is None:
                cands = [
                    c for c in off_by_div_first.get((div_code, norm_sh), [])
                    if int(c["rikishi_id"]) not in matched_off_rids
                ]
                if len(cands) == 1:
                    matched_off = cands[0]
                elif len(cands) > 1:
                    # Disambiguate same-shikona wrestlers in same division by side/rank_value
                    for c in cands:
                        if c["side"] == side:
                            matched_off = c
                            break
                    if matched_off is None:
                        matched_off = cands[0]
            # Tier 3: Exact (division_code, side, rank_value) — immune to Yokozuna/Ozeki row count shifts
            if matched_off is None:
                c3 = off_by_rv.get((div_code, side, int(e["rank_value"])))
                if c3 is not None and int(c3["rikishi_id"]) not in matched_off_rids:
                    matched_off = c3

        if matched_off is not None:
            matched_off_rids.add(int(matched_off["rikishi_id"]))
            rid = resolver.bind_official_to_sumodb(int(matched_off["rikishi_id"]), sdb_id)
            # Also enrich university/kana on rikishi if missing
            if e["university"]:
                conn.execute(
                    "UPDATE rikishi SET university = COALESCE(university, ?) WHERE id = ?",
                    (e["university"], rid),
                )
            # Enrich existing official banzuke row in-place!
            conn.execute(
                """
                UPDATE banzuke SET
                    sumodb_id = ?,
                    rank_short_jp = ?,
                    rank_value = ?,
                    heya_name_at_basho = ?,
                    height_cm = COALESCE(?, height_cm),
                    weight_kg = COALESCE(?, weight_kg),
                    sumodb_hoshi_str = ?,
                    is_new_highest_rank = ?,
                    is_division_debut = ?,
                    is_retired_at_basho = ?,
                    award_marks = ?,
                    prev_rank_jp = ?,
                    prev_record_raw = ?,
                    record_raw = COALESCE(record_raw, ?),
                    wins = COALESCE(wins, ?),
                    losses = COALESCE(losses, ?),
                    absences = COALESCE(absences, ?),
                    data_source = 'merged',
                    updated_at = ?
                WHERE basho_id = ? AND rikishi_id = ?
                """,
                (
                    sdb_id, e["rank_short_jp"], e["rank_value"], e["heya_name_at_basho"],
                    e["height_cm"], e["weight_kg"], e["sumodb_hoshi_str"],
                    e["is_new_highest_rank"], e["is_division_debut"], e["is_retired_at_basho"],
                    e["award_marks"], e["prev_rank_jp"], e["prev_record_raw"],
                    e["record_raw"], e["wins"], e["losses"], e["absences"],
                    ts, bid, rid,
                ),
            )
        else:
            rid = resolver.resolve_or_create(sdb_id, shikona, e["tooltip"], e["university"], ts)
            nsk_id = resolver.rid_info.get(rid, {}).get("nsk_id")
            conn.execute(
                """
                INSERT INTO banzuke (
                    basho_id, rikishi_id, nsk_id, sumodb_id,
                    division_code, division_name, side,
                    rank_name, full_rank_name, rank_short_jp, rank_order, rank_value,
                    shikona, shikona_kana, pref_name,
                    heya_name_at_basho, height_cm, weight_kg,
                    record_raw, wins, losses, absences, sumodb_hoshi_str,
                    is_new_highest_rank, is_division_debut, is_retired_at_basho,
                    award_marks, prev_rank_jp, prev_record_raw,
                    data_source, updated_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'sumodb', ?)
                ON CONFLICT(basho_id, rikishi_id) DO UPDATE SET
                    sumodb_id = COALESCE(excluded.sumodb_id, banzuke.sumodb_id),
                    rank_short_jp = COALESCE(excluded.rank_short_jp, banzuke.rank_short_jp),
                    rank_value = COALESCE(excluded.rank_value, banzuke.rank_value),
                    heya_name_at_basho = COALESCE(excluded.heya_name_at_basho, banzuke.heya_name_at_basho),
                    height_cm = COALESCE(excluded.height_cm, banzuke.height_cm),
                    weight_kg = COALESCE(excluded.weight_kg, banzuke.weight_kg),
                    sumodb_hoshi_str = COALESCE(excluded.sumodb_hoshi_str, banzuke.sumodb_hoshi_str),
                    is_new_highest_rank = MAX(banzuke.is_new_highest_rank, excluded.is_new_highest_rank),
                    is_division_debut = MAX(banzuke.is_division_debut, excluded.is_division_debut),
                    is_retired_at_basho = MAX(banzuke.is_retired_at_basho, excluded.is_retired_at_basho),
                    award_marks = COALESCE(excluded.award_marks, banzuke.award_marks),
                    prev_rank_jp = COALESCE(excluded.prev_rank_jp, banzuke.prev_rank_jp),
                    prev_record_raw = COALESCE(excluded.prev_record_raw, banzuke.prev_record_raw),
                    updated_at = excluded.updated_at
                """,
                (
                    bid, rid, nsk_id, sdb_id,
                    div_code, e["division_name"], side,
                    e["rank_name"], e["full_rank_name"], e["rank_short_jp"], rank_order, e["rank_value"],
                    shikona, e["tooltip"].get("kana"), e["tooltip"].get("shusshin"),
                    e["heya_name_at_basho"], e["height_cm"], e["weight_kg"],
                    e["record_raw"], e["wins"], e["losses"], e["absences"], e["sumodb_hoshi_str"],
                    e["is_new_highest_rank"], e["is_division_debut"], e["is_retired_at_basho"],
                    e["award_marks"], e["prev_rank_jp"], e["prev_record_raw"],
                    ts,
                ),
            )

        # Upsert measurement timeline if height/weight present on this basho
        if e["height_cm"] is not None or e["weight_kg"] is not None:
            conn.execute(
                """
                INSERT INTO rikishi_measurements (rikishi_id, basho_id, height_cm, weight_kg, data_source)
                VALUES (?, ?, ?, ?, 'sumodb')
                ON CONFLICT(rikishi_id, basho_id) DO UPDATE SET
                    height_cm = COALESCE(excluded.height_cm, rikishi_measurements.height_cm),
                    weight_kg = COALESCE(excluded.weight_kg, rikishi_measurements.weight_kg),
                    data_source = CASE
                        WHEN rikishi_measurements.data_source = 'sumo_api' THEN 'merged'
                        ELSE rikishi_measurements.data_source
                    END
                """,
                (rid, bid, e["height_cm"], e["weight_kg"]),
            )
        entry_count += 1

    # 4. Persist bottom 3 tables (kaimei, shindeshi, intai)
    for k in parsed["kaimei"]:
        rid = resolver.sdb_to_rid.get(k["sumodb_id"]) if k["sumodb_id"] else None
        conn.execute(
            """
            INSERT INTO basho_kaimei (basho_id, sort_order, rank_jp, sumodb_id, rikishi_id, new_shikona, kana, old_shikona)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(basho_id, sort_order) DO UPDATE SET
                rank_jp=excluded.rank_jp, sumodb_id=excluded.sumodb_id,
                rikishi_id=COALESCE(excluded.rikishi_id, basho_kaimei.rikishi_id),
                new_shikona=excluded.new_shikona, kana=excluded.kana, old_shikona=excluded.old_shikona
            """,
            (bid, k["sort_order"], k["rank_jp"], k["sumodb_id"], rid, k["new_shikona"], k["kana"], k["old_shikona"]),
        )
        if rid is not None:
            conn.execute(
                """
                INSERT INTO rikishi_shikona_history (
                    rikishi_id, basho_id, shikona_jp, shikona_kana, old_shikona_jp, data_source
                )
                VALUES (?, ?, ?, ?, ?, 'sumodb')
                ON CONFLICT(rikishi_id, basho_id) DO UPDATE SET
                    shikona_jp = COALESCE(excluded.shikona_jp, rikishi_shikona_history.shikona_jp),
                    shikona_kana = COALESCE(excluded.shikona_kana, rikishi_shikona_history.shikona_kana),
                    old_shikona_jp = COALESCE(excluded.old_shikona_jp, rikishi_shikona_history.old_shikona_jp),
                    data_source = CASE
                        WHEN rikishi_shikona_history.data_source = 'sumo_api' THEN 'merged'
                        ELSE rikishi_shikona_history.data_source
                    END
                """,
                (rid, bid, k["new_shikona"], k["kana"], k["old_shikona"]),
            )

    for sd in parsed["shindeshi"]:
        rid = resolver.sdb_to_rid.get(sd["sumodb_id"]) if sd["sumodb_id"] else None
        conn.execute(
            """
            INSERT INTO basho_shindeshi (
                basho_id, sort_order, sumodb_id, rikishi_id, shikona, kana,
                heya_name, shusshin, birth_date_raw, birth_date
            )
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(basho_id, sort_order) DO UPDATE SET
                sumodb_id=excluded.sumodb_id, rikishi_id=COALESCE(excluded.rikishi_id, basho_shindeshi.rikishi_id),
                shikona=excluded.shikona, kana=excluded.kana, heya_name=excluded.heya_name,
                shusshin=excluded.shusshin, birth_date_raw=excluded.birth_date_raw, birth_date=excluded.birth_date
            """,
            (
                bid, sd["sort_order"], sd["sumodb_id"], rid, sd["shikona"], sd["kana"],
                sd["heya_name"], sd["shusshin"], sd["birth_date_raw"], sd["birth_date"],
            ),
        )

    for it in parsed["intai"]:
        rid = resolver.sdb_to_rid.get(it["sumodb_id"]) if it["sumodb_id"] else None
        conn.execute(
            """
            INSERT INTO basho_intai (
                basho_id, sort_order, rank_jp, sumodb_id, rikishi_id, shikona, kana,
                heya_name, shusshin, birth_date_raw, birth_date, highest_rank
            )
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(basho_id, sort_order) DO UPDATE SET
                rank_jp=excluded.rank_jp, sumodb_id=excluded.sumodb_id,
                rikishi_id=COALESCE(excluded.rikishi_id, basho_intai.rikishi_id),
                shikona=excluded.shikona, kana=excluded.kana, heya_name=excluded.heya_name,
                shusshin=excluded.shusshin, birth_date_raw=excluded.birth_date_raw,
                birth_date=excluded.birth_date, highest_rank=excluded.highest_rank
            """,
            (
                bid, it["sort_order"], it["rank_jp"], it["sumodb_id"], rid, it["shikona"], it["kana"],
                it["heya_name"], it["shusshin"], it["birth_date_raw"], it["birth_date"], it["highest_rank"],
            ),
        )

    return entry_count


def _dates_within_one_day(d1: Optional[str], d2: Optional[str]) -> bool:
    if not d1 or not d2 or len(d1) != 10 or len(d2) != 10:
        return False
    if d1 == d2:
        return True
    try:
        return abs((datetime.date.fromisoformat(d1) - datetime.date.fromisoformat(d2)).days) <= 1
    except ValueError:
        return False


def post_process_links_and_deltas(conn: sqlite3.Connection) -> None:
    print("=== Step 5B.3: Post-processing 3-source unification, rank deltas, cross-links, and bout dates ===", flush=True)
    # 0. Pre-2013 & edge-case Official <-> SumoDB/sumo-api unification (handles ±1 day timezone & missing debut_basho)
    unlinked_off = conn.execute(
        """
        SELECT id, nsk_id, shikona, shikona_history, birth_date, debut_basho, intai_basho
        FROM rikishi
        WHERE nsk_id IS NOT NULL AND sumodb_id IS NULL
        """
    ).fetchall()
    unlinked_sdb = conn.execute(
        """
        SELECT id, sumodb_id, sumo_api_id, shikona, birth_date, debut_basho, intai_basho
        FROM rikishi
        WHERE nsk_id IS NULL AND sumodb_id IS NOT NULL
        """
    ).fetchall()

    sdb_by_first: Dict[str, List[sqlite3.Row]] = {}
    sdb_by_bd_intai: Dict[Tuple[str, str], List[sqlite3.Row]] = {}
    for s in unlinked_sdb:
        ft = normalize_search_text(clean_text(s["shikona"] or "").split(" ")[0])
        if ft:
            sdb_by_first.setdefault(ft, []).append(s)
        if s["birth_date"] and s["intai_basho"]:
            sdb_by_bd_intai.setdefault((s["birth_date"], s["intai_basho"]), []).append(s)

    used_drop_ids = set()
    unified_cnt = 0
    for off in unlinked_off:
        # Collect all known first-token shikona variants (current + history)
        names = set()
        if off["shikona"]:
            names.add(normalize_search_text(clean_text(off["shikona"]).split(" ")[0]))
        if off["shikona_history"]:
            for part in re.split(r"[→→\-\s　,、]+", clean_text(off["shikona_history"])):
                np = normalize_search_text(part)
                if np:
                    names.add(np)

        cands: List[sqlite3.Row] = []
        seen_c = set()
        for nm in names:
            for s in sdb_by_first.get(nm, []):
                if s["id"] not in used_drop_ids and s["id"] not in seen_c:
                    cands.append(s)
                    seen_c.add(s["id"])
        if off["birth_date"] and off["intai_basho"]:
            for s in sdb_by_bd_intai.get((off["birth_date"], off["intai_basho"]), []):
                if s["id"] not in used_drop_ids and s["id"] not in seen_c:
                    cands.append(s)
                    seen_c.add(s["id"])

        best = None
        for s in cands:
            bd_ok = _dates_within_one_day(off["birth_date"], s["birth_date"])
            deb_ok = bool(off["debut_basho"] and s["debut_basho"] and off["debut_basho"] == s["debut_basho"])
            int_ok = bool(off["intai_basho"] and s["intai_basho"] and off["intai_basho"] == s["intai_basho"])
            nm_ok = normalize_search_text(clean_text(s["shikona"] or "").split(" ")[0]) in names
            if (nm_ok and (bd_ok or deb_ok or int_ok)) or (bd_ok and deb_ok) or (bd_ok and int_ok):
                best = s
                break
        if best is not None:
            merge_rikishi_rows(conn, keep_id=int(off["id"]), drop_id=int(best["id"]))
            used_drop_ids.add(int(best["id"]))
            unified_cnt += 1
    print(f"  [SumoDB] Pre-2013 / edge-case Official<->SumoDB unified merges: {unified_cnt}", flush=True)

    # 1. Re-link all_time_yusho, all_time_sansho, kaimei, shindeshi, intai rikishi_id via sumodb_id
    for tbl in ("all_time_yusho", "all_time_sansho", "basho_kaimei", "basho_shindeshi", "basho_intai"):
        conn.execute(
            f"""
            UPDATE {tbl}
            SET rikishi_id = (SELECT r.id FROM rikishi r WHERE r.sumodb_id = {tbl}.sumodb_id)
            WHERE rikishi_id IS NULL AND sumodb_id IS NOT NULL
            """
        )

    # 2. Fill rank_value on any banzuke row where it's still NULL
    null_rv = conn.execute(
        "SELECT basho_id, rikishi_id, division_code, rank_name, rank_order FROM banzuke WHERE rank_value IS NULL"
    ).fetchall()
    for r in null_rv:
        rv = compute_rank_value(int(r["division_code"]), r["rank_name"], fallback_num=int(r["rank_order"]))
        conn.execute(
            "UPDATE banzuke SET rank_value = ? WHERE basho_id = ? AND rikishi_id = ?",
            (rv, r["basho_id"], r["rikishi_id"]),
        )

    # 3. Compute exact rank_movement & rank_delta per rikishi ordered by basho_id
    rows = conn.execute(
        """
        SELECT basho_id, rikishi_id, rank_value, side, prev_rank_jp
        FROM banzuke
        ORDER BY rikishi_id, basho_id
        """
    ).fetchall()
    updates: List[Tuple[str, Optional[int], str, int]] = []
    prev_rid = None
    prev_rv = None
    prev_side = None
    for r in rows:
        rid = int(r["rikishi_id"])
        rv = int(r["rank_value"]) if r["rank_value"] is not None else 1200
        side = r["side"]
        if rid != prev_rid:
            mv = "debut" if not r["prev_rank_jp"] else "reentry"
            delta = None
        else:
            # Lower rank_value is higher rank (101=Y1, 501=M1). Multiply by 2 + side offset (east=0, west=1)
            cur_slot = rv * 2 + (1 if side == "west" else 0)
            prv_slot = prev_rv * 2 + (1 if prev_side == "west" else 0)
            delta = prv_slot - cur_slot  # positive = promoted, negative = demoted
            mv = "up" if delta > 0 else ("down" if delta < 0 else "same")
        updates.append((mv, delta, r["basho_id"], rid))
        prev_rid = rid
        prev_rv = rv
        prev_side = side

    conn.executemany(
        "UPDATE banzuke SET rank_movement = ?, rank_delta = ? WHERE basho_id = ? AND rikishi_id = ?",
        updates,
    )

    # 4. Backfill torikumi sumodb_ids & bout_dates for existing official 2013..2026 bouts
    conn.execute(
        """
        UPDATE torikumi
        SET east_sumodb_id = (SELECT sumodb_id FROM rikishi WHERE id = torikumi.east_rikishi_id)
        WHERE east_sumodb_id IS NULL AND east_rikishi_id IS NOT NULL
        """
    )
    conn.execute(
        """
        UPDATE torikumi
        SET west_sumodb_id = (SELECT sumodb_id FROM rikishi WHERE id = torikumi.west_rikishi_id)
        WHERE west_sumodb_id IS NULL AND west_rikishi_id IS NOT NULL
        """
    )
    conn.execute(
        """
        UPDATE torikumi
        SET winner_sumodb_id = (SELECT sumodb_id FROM rikishi WHERE id = torikumi.winner_rikishi_id)
        WHERE winner_sumodb_id IS NULL AND winner_rikishi_id IS NOT NULL
        """
    )

    # Compute bout_date = basho.start_date + (day - 1) where basho.start_date is ISO YYYY-MM-DD
    basho_starts = {
        r["basho_id"]: r["start_date"]
        for r in conn.execute("SELECT basho_id, start_date FROM basho WHERE start_date IS NOT NULL").fetchall()
    }
    b_updates = []
    for bid, sd in basho_starts.items():
        if len(sd) == 10:
            try:
                dt0 = datetime.date.fromisoformat(sd)
                for day in range(1, 17):
                    d_iso = (dt0 + datetime.timedelta(days=min(day - 1, 14))).isoformat()
                    b_updates.append((d_iso, bid, day))
            except ValueError:
                pass
    conn.executemany(
        "UPDATE torikumi SET bout_date = ? WHERE basho_id = ? AND day = ? AND bout_date IS NULL",
        b_updates,
    )

    # 5. Link rekidai_yokozuna_ozeki -> rikishi.id & sumodb_id (all 128 Yokozuna + Ozeki!)
    rek_rows = conn.execute(
        """
        SELECT profile_id, shikona, birth_date, debut_basho, intai_basho,
               linked_rikishi_nsk_id, sumodb_id, linked_rikishi_id
        FROM rekidai_yokozuna_ozeki
        """
    ).fetchall()
    for rr in rek_rows:
        if rr["linked_rikishi_id"] and rr["sumodb_id"]:
            continue
        found = None
        if rr["linked_rikishi_nsk_id"]:
            found = conn.execute(
                "SELECT id, sumodb_id FROM rikishi WHERE nsk_id = ?",
                (rr["linked_rikishi_nsk_id"],),
            ).fetchone()
        if not found and rr["birth_date"] and rr["debut_basho"]:
            found = conn.execute(
                "SELECT id, sumodb_id FROM rikishi WHERE birth_date = ? AND debut_basho = ? LIMIT 1",
                (rr["birth_date"], rr["debut_basho"]),
            ).fetchone()
        if not found:
            # Match by normalized shikona + (birth_date OR debut_basho OR intai_basho)
            norm = normalize_search_text(rr["shikona"].split(" ")[0])
            cands = conn.execute(
                """
                SELECT id, sumodb_id, birth_date, debut_basho, intai_basho, highest_rank
                FROM rikishi
                WHERE shikona_search LIKE ?
                """,
                (f"{norm}%",),
            ).fetchall()
            for c in cands:
                if (
                    (rr["birth_date"] and c["birth_date"] and c["birth_date"][:4] == rr["birth_date"][:4])
                    or (rr["debut_basho"] and c["debut_basho"] == rr["debut_basho"])
                    or (rr["intai_basho"] and c["intai_basho"] == rr["intai_basho"])
                ):
                    found = c
                    break
            if not found and len(cands) == 1:
                found = cands[0]
        if found:
            conn.execute(
                "UPDATE rekidai_yokozuna_ozeki SET linked_rikishi_id = ?, sumodb_id = ? WHERE profile_id = ?",
                (found["id"], found["sumodb_id"], rr["profile_id"]),
            )

    conn.commit()
    print(f"  [SumoDB] Rank deltas computed for {len(updates)} banzuke rows.", flush=True)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--db", default="data/sumo.db")
    ap.add_argument("--raw-dir", default="data/raw_html")
    ap.add_argument("--images-dir", default="data/images")
    ap.add_argument("--delay", type=float, default=0.25)
    ap.add_argument("--workers", type=int, default=3)
    ap.add_argument("--min-basho", default="175710", help="Earliest basho_id YYYYMM to scrape (default 175710 = all 831)")
    ap.add_argument("--refresh", action="store_true")
    args = ap.parse_args()

    t0 = time.time()
    conn = get_connection(Path(args.db))
    client = PoliteClient(
        raw_html_dir=Path(args.raw_dir),
        images_dir=Path(args.images_dir),
        delay_seconds=args.delay,
        refresh=args.refresh,
    )

    # Step 1: Yusho & Sansho
    scrape_yusho_and_sansho(client, conn)

    # Step 2: Discover exact list of all bashos from newest Banzuke page
    print("=== Step 5B.2: Discovering & Scraping SumoDB Rich Banzuke Pages ===", flush=True)
    seed_url = f"{SUMODB_BASE}/Banzuke.aspx?b=202611&heya=-1&shusshin=-1&l=j&h=on&su=on&w=on&ho=on&spr=on&sps=on"
    st, seed_html = client.fetch_html(seed_url, cache_rel_path="sumodb/banzuke/202611.html.gz", global_pacing=True)
    if st != 200 or not seed_html:
        raise RuntimeError(f"Failed to fetch seed Banzuke 202611: HTTP {st}")

    opts = re.findall(r"<option[^>]*value=['\"]?(\d{6})['\"]?[^>]*>(.*?)</option>", seed_html, re.S | re.I)
    basho_list = [(bid, clean_text(lbl)) for bid, lbl in opts if bid >= args.min_basho]
    # Order newest -> oldest so 2013..2026 align official rows first, and historical wrestlers take newest shikona first!
    basho_list.sort(key=lambda x: x[0], reverse=True)
    print(f"[SumoDB] Target bashos: {len(basho_list)} ({basho_list[-1][0]}..{basho_list[0][0]})", flush=True)

    done = {
        r[0]
        for r in conn.execute(
            "SELECT task_key FROM phase5_scan_state WHERE task_key LIKE 'sumodb_bz:%' AND status='done'"
        ).fetchall()
    }
    todo = [(bid, lbl) for bid, lbl in basho_list if f"sumodb_bz:{bid}" not in done]
    print(f"[SumoDB] Already done={len(done)}, todo={len(todo)}", flush=True)

    resolver = RikishiResolver(conn)

    def _fetch_bz(item: Tuple[str, str]) -> Tuple[str, str, Optional[Dict[str, Any]], Optional[str]]:
        bid, lbl = item
        url = f"{SUMODB_BASE}/Banzuke.aspx?b={bid}&heya=-1&shusshin=-1&l=j&h=on&su=on&w=on&ho=on&spr=on&sps=on"
        try:
            st_c, html_c = client.fetch_html(
                url, cache_rel_path=f"sumodb/banzuke/{bid}.html.gz", global_pacing=True
            )
            if st_c != 200 or not html_c:
                return bid, lbl, None, f"http_{st_c}"
            parsed = parse_banzuke_page(bid, html_c)
            return bid, lbl, parsed, None
        except Exception as e:
            # First historical basho (175710) throws HTTP 500 when spr=on&sps=on is requested
            if "500" in str(e):
                try:
                    url2 = f"{SUMODB_BASE}/Banzuke.aspx?b={bid}&heya=-1&shusshin=-1&l=j&h=on&su=on&w=on&ho=on"
                    st_c, html_c = client.fetch_html(
                        url2, cache_rel_path=f"sumodb/banzuke/{bid}.html.gz", global_pacing=True
                    )
                    if st_c == 200 and html_c:
                        return bid, lbl, parse_banzuke_page(bid, html_c), None
                except Exception as e2:
                    return bid, lbl, None, str(e2)
            return bid, lbl, None, str(e)

    # Fetch in ordered batches of 20 so DB writes stay strictly newest -> oldest while HTTP fetches concurrently!
    total_entries = 0
    errors = 0
    ts = now_iso()
    batch_size = 20

    for b_start in range(0, len(todo), batch_size):
        batch = todo[b_start : b_start + batch_size]
        results_map: Dict[str, Tuple[str, Optional[Dict[str, Any]], Optional[str]]] = {}
        with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as ex:
            futs = [ex.submit(_fetch_bz, item) for item in batch]
            for fut in concurrent.futures.as_completed(futs):
                bid, lbl, parsed, err = fut.result()
                results_map[bid] = (lbl, parsed, err)

        # Persist in exact newest -> oldest order
        for bid, _ in batch:
            lbl, parsed, err = results_map[bid]
            if err or parsed is None:
                errors += 1
                conn.execute(
                    """
                    INSERT INTO phase5_scan_state(task_key, status, item_count, note, updated_at)
                    VALUES (?, 'error', 0, ?, ?)
                    ON CONFLICT(task_key) DO UPDATE SET status='error', note=excluded.note, updated_at=excluded.updated_at
                    """,
                    (f"sumodb_bz:{bid}", (err or "parse_none")[:200], ts),
                )
                continue
            cnt = persist_basho_banzuke(conn, resolver, parsed, lbl, ts)
            total_entries += cnt
            conn.execute(
                """
                INSERT INTO phase5_scan_state(task_key, status, item_count, note, updated_at)
                VALUES (?, 'done', ?, ?, ?)
                ON CONFLICT(task_key) DO UPDATE SET status='done', item_count=excluded.item_count,
                    note=excluded.note, updated_at=excluded.updated_at
                """,
                (f"sumodb_bz:{bid}", cnt, lbl, ts),
            )
        conn.commit()
        done_now = min(b_start + len(batch), len(todo))
        print(
            f"  banzuke progress: {done_now}/{len(todo)} (last={batch[-1][0]} {batch[-1][1]}, "
            f"rows={total_entries}, merges={resolver.merges_performed}, new_rikishi={resolver.inserted_new}, err={errors})",
            flush=True,
        )

    post_process_links_and_deltas(conn)
    set_meta(conn, "phase5b_sumodb_banzuke_completed_at", now_iso())
    conn.commit()
    print(f"[SumoDB Banzuke] ALL DONE in {time.time() - t0:.1f}s | HTTP stats: {client.stats}", flush=True)


if __name__ == "__main__":
    main()
