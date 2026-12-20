"""Phase 4B: Scrape all historical Yokozuna (75) and Ozeki (53) list + detail pages
from sumo.or.jp (/Yokozuna/yokozuna/, /Yokozuna/ozeki/, /Yokozuna/profile/{id}/),
archive all historical & modern portraits, and auto-link to heya and rikishi tables.
"""
from __future__ import annotations

import argparse
import json
import re
import sqlite3
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path
from typing import Dict, List, Optional, Tuple

from db import get_connection, now_iso, set_meta
from http_client import PoliteClient
from jp_utils import (
    clean_text,
    normalize_search_text,
    parse_career_record,
    parse_float_measure,
    parse_jp_basho,
    parse_jp_date,
    strip_tags,
)

ROOT = Path(__file__).resolve().parent.parent
DATA_DIR = ROOT / "data"
DB_PATH = DATA_DIR / "sumo.db"
RAW_HTML_DIR = DATA_DIR / "raw_html"
IMAGES_DIR = DATA_DIR / "images"

PRIZE_ALT_TO_COL = {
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


def extract_main_content(html_text: str) -> str:
    m = re.search(r'<div[^>]+id="mainContent"[^>]*>(.*?)</section>\s*<dl[^>]+class="local_nav"', html_text, re.S)
    if m:
        return m.group(1)
    m2 = re.search(r'<div[^>]+id="mainContent"[^>]*>(.*)<dl[^>]+class="local_nav"', html_text, re.S)
    return m2.group(1) if m2 else html_text


def sanitize_table_html(tbl_html: str) -> str:
    """Fix malformed closing tags like </dd></tr> or </th></th> found on sumo.or.jp."""
    s = re.sub(r"</dd>\s*</tr>", "</td></tr>", tbl_html, flags=re.I)
    s = re.sub(r"</td>\s*</dd>\s*<tr", "</td></tr><tr", s, flags=re.I)
    return s


def parse_ruby_text(ruby_html: str) -> Tuple[str, str]:
    """Extract (base_text, kana_text) from official <ruby><rb>...</rb><rt>...</rt></ruby>."""
    rbs = [strip_tags(x) for x in re.findall(r"<rb[^>]*>(.*?)</rb>", ruby_html, re.S)]
    rts = [strip_tags(x) for x in re.findall(r"<rt[^>]*>(.*?)</rt>", ruby_html, re.S)]
    base = clean_text(" ".join(x for x in rbs if x))
    kana = clean_text(" ".join(x for x in rts if x))
    return base, kana


def parse_list_page(role_type: str, html_text: str) -> List[Dict]:
    """Parse /Yokozuna/yokozuna/ or /Yokozuna/ozeki/.
    Official HTML omits opening <tr> from row 2 onward, so we split on </tr>.
    """
    main = extract_main_content(html_text)
    tbl_m = re.search(r'<table[^>]+class="mdTable5[^"]*"[^>]*>(.*?)</table>', main, re.S)
    if not tbl_m:
        raise ValueError(f"Could not find mdTable5 table on {role_type} list page")
    tbl = tbl_m.group(1)

    chunks = tbl.split("</tr>")
    items: List[Dict] = []
    current_era: Optional[str] = None
    order = 0

    for chunk in chunks:
        pm = re.search(r'href=["\'](/Yokozuna/profile/(\d+)/?)["\']', chunk)
        if not pm:
            continue
        order += 1
        official_url, pid_s = pm.groups()
        if not official_url.endswith("/"):
            official_url += "/"
        profile_id = int(pid_s)

        # Track era group anchor (edo, meiji, taisho, showa, heisei, reiwa)
        era_m = re.search(r'id=["\'](edo|meiji|taisho|showa|heisei|reiwa)["\']', chunk)
        if era_m:
            current_era = era_m.group(1)

        # Generation (for yokozuna: <th> contains 初代 or 第N代)
        generation: Optional[int] = None
        generation_label = "大関"
        if role_type == "yokozuna":
            th_m = re.search(r"<th[^>]*>(.*?)</th>", chunk, re.S)
            if th_m:
                th_txt = re.sub(r"\s+", "", strip_tags(th_m.group(1)))
                generation_label = th_txt
                if "初代" in th_txt:
                    generation = 1
                else:
                    gm = re.search(r"(\d+)", th_txt)
                    if gm:
                        generation = int(gm.group(1))

        tds = re.findall(r"<td[^>]*>(.*?)</td>", chunk, re.S)
        if len(tds) < 4:
            raise ValueError(f"Unexpected column count ({len(tds)}) for profile_id={profile_id}")

        name_cell, shusshin_cell, tenure_cell, yusho_cell = tds[0], tds[1], tds[2], tds[3]

        img_m = re.search(r'<img[^>]+src=["\']([^"\']+)["\']', name_cell)
        thumb_url = img_m.group(1).strip() if img_m else None

        ruby_m = re.search(r"<ruby[^>]*>(.*?)</ruby>", name_cell, re.S)
        ruby_html = ruby_m.group(0) if ruby_m else None
        if ruby_m:
            shikona, shikona_kana = parse_ruby_text(ruby_m.group(1))
        else:
            am = re.search(r"<a[^>]*>(.*?)</a>", name_cell, re.S)
            shikona = strip_tags(am.group(1)) if am else strip_tags(name_cell)
            shikona_kana = ""

        shusshin_list = strip_tags(shusshin_cell) or None

        # Preserve line breaks for multi-stint ozeki tenures
        t_html = re.sub(r"<br\s*/?>", "\n", tenure_cell, flags=re.I)
        t_lines = [clean_text(x) for x in re.sub(r"<[^>]+>", "", t_html).splitlines()]
        t_lines = [x for x in t_lines if x]
        # Rejoin lone '～...' lines cleanly for single-stint yokozuna formatting
        tenure_list_parts: List[str] = []
        for line in t_lines:
            if line.startswith("～") and tenure_list_parts:
                tenure_list_parts[-1] = tenure_list_parts[-1] + line
            else:
                tenure_list_parts.append(line)
        tenure_list_raw = " / ".join(tenure_list_parts) if tenure_list_parts else None

        y_txt = strip_tags(yusho_cell)
        list_yusho = int(y_txt) if y_txt.isdigit() else None

        items.append({
            "profile_id": profile_id,
            "role_type": role_type,
            "list_order": order,
            "generation": generation,
            "generation_label": generation_label,
            "era_group": current_era,
            "official_url": official_url,
            "shikona": shikona,
            "shikona_kana": shikona_kana,
            "ruby_html": ruby_html,
            "shusshin_list": shusshin_list,
            "tenure_list_raw": tenure_list_raw,
            "thumb_url": thumb_url,
            "list_yusho_count": list_yusho,
        })

    return items


def parse_profile_page(profile_id: int, html_text: str) -> Dict:
    """Parse /Yokozuna/profile/{profile_id}/ extracting all fields, awards, records, links & safety nets."""
    main = extract_main_content(html_text)
    # Remove ticket CTA block at bottom of mainContent so its link doesn't pollute extra_links
    main_clean = re.sub(r'<div[^>]+id="ticket_PC"[^>]*>.*', "", main, flags=re.S)

    # Portrait (270x474)
    img_m = re.search(r'<div[^>]+class="mdColSet1"[^>]*>\s*<img[^>]+src=["\']([^"\']+)["\']', main_clean, re.S)
    photo_url = img_m.group(1).strip() if img_m else None

    # Basic info table (mdTable2)
    basic_fields: Dict[str, str] = {}
    extra_fields: Dict[str, object] = {}
    detail_shikona = ""
    detail_kana = ""

    t2_m = re.search(r'<table[^>]+class="mdTable2"[^>]*>(.*?)</table>', main_clean, re.S)
    if t2_m:
        t2 = sanitize_table_html(t2_m.group(1))
        # Header cell (colspan="2") with shikona + kana
        hdr_m = re.search(r'<td[^>]+colspan=["\']2["\'][^>]*>(.*?)</td>', t2, re.S)
        if hdr_m:
            s18 = re.search(r'<span[^>]+class="fnt18"[^>]*>(.*?)</span>', hdr_m.group(1), re.S)
            s16 = re.search(r'<span[^>]+class="fnt16"[^>]*>(.*?)</span>', hdr_m.group(1), re.S)
            if s18:
                detail_shikona = strip_tags(s18.group(1))
            if s16:
                detail_kana = strip_tags(s16.group(1)).strip("()（） ")

        for th_raw, td_raw in re.findall(r"<th[^>]*>(.*?)</th>\s*<td[^>]*>(.*?)</td>", t2, re.S):
            k = strip_tags(th_raw)
            v = strip_tags(td_raw)
            if k:
                basic_fields[k] = v

    known_basic = {
        "所属部屋", "本名", "しこ名履歴", "横綱在位", "大関在位",
        "生年月日", "出身地", "身長", "体重", "得意技",
    }
    for k, v in basic_fields.items():
        if k not in known_basic and v:
            extra_fields[f"basic:{k}"] = v

    # Awards (10 prize icons in mdRankBox1)
    awards: Dict[str, Optional[int]] = {col: None for col in PRIZE_ALT_TO_COL.values()}
    box1_m = re.search(r'<div[^>]+class="mdRankBox1[^"]*"[^>]*>(.*?)<div[^>]+class="mdRankBox2', main_clean, re.S)
    box1 = box1_m.group(1) if box1_m else ""
    if not box1:
        box1_m2 = re.search(r'<div[^>]+class="mdRankBox1[^"]*"[^>]*>(.*)', main_clean, re.S)
        box1 = box1_m2.group(1) if box1_m2 else ""

    for dl_raw in re.findall(r"<dl[^>]*>(.*?)</dl>", box1, re.S):
        alt_m = re.search(r'<img[^>]+alt=["\']([^"\']+)["\']', dl_raw)
        dd_m = re.search(r"<dd[^>]*>(.*?)</dd>", dl_raw, re.S)
        if alt_m and dd_m:
            alt = clean_text(alt_m.group(1))
            dd_txt = strip_tags(dd_m.group(1))
            col = PRIZE_ALT_TO_COL.get(alt)
            if col:
                nm = re.search(r"(\d+)", dd_txt)
                awards[col] = int(nm.group(1)) if nm else None
            elif dd_txt:
                extra_fields[f"prize:{alt}"] = dd_txt

    # Career / Makuuchi / Ozeki / Yokozuna / Osaka Makuuchi records in mdBox5 inside mdRankBox1
    career_raw = None
    makuuchi_raw = None
    rank_record_label = None
    rank_record_raw = None
    osaka_makuuchi_raw = None
    for mbox in re.findall(r'<div[^>]+class="mdBox5"[^>]*>(.*?)</div>', box1, re.S):
        for dt_raw, dd_raw in re.findall(r"<dt[^>]*>(.*?)</dt>\s*<dd[^>]*>(.*?)</dd>", mbox, re.S):
            k = strip_tags(dt_raw)
            v = strip_tags(dd_raw)
            if not v:
                continue
            if k == "生涯戦歴":
                career_raw = v
            elif k == "幕内戦歴":
                makuuchi_raw = v
            elif k in ("大関戦歴", "横綱戦歴"):
                rank_record_label = k
                rank_record_raw = v
            elif k == "幕内戦歴（大阪）":
                osaka_makuuchi_raw = v
            else:
                extra_fields[f"record:{k}"] = v

    # Banzuke Progression Milestones (番付推移 in mdRankBox2)
    milestones: Dict[str, str] = {}
    box2_m = re.search(r'<div[^>]+class="mdRankBox2[^"]*"[^>]*>(.*?)</div>\s*</div>\s*</div>', main_clean, re.S)
    if box2_m:
        b2 = sanitize_table_html(box2_m.group(1))
        for th_raw, td_raw in re.findall(r"<th[^>]*>(.*?)</th>\s*<td[^>]*>(.*?)</td>", b2, re.S):
            k = strip_tags(th_raw)
            v = strip_tags(td_raw)
            if k:
                milestones[k] = v

    known_ms = {"初土俵", "新十両", "新入幕", "新三役", "新大関", "再大関", "新横綱", "引退"}
    for k, v in milestones.items():
        if k not in known_ms and v:
            extra_fields[f"milestone:{k}"] = v

    # YouTube embeds (CSS has .youtube iframe)
    youtube_urls = re.findall(r'<iframe[^>]+src=["\']([^"\']*youtube[^"\']*)["\']', main_clean, re.I)

    # Navigation links at bottom (prev / back / next) + special promotion pages + safety net
    prev_id = prev_url = prev_label = None
    next_id = next_url = next_label = None
    back_url = None
    special_pages: List[Dict] = []
    extra_links: List[Dict] = []

    for href, inner in re.findall(r'<a[^>]+href=["\']([^"\']+)["\'][^>]*>(.*?)</a>', main_clean, re.S):
        lbl = strip_tags(inner)
        if href in ("/Yokozuna/", "/Yokozuna/yokozuna/", "/Yokozuna/ozeki/"):
            back_url = href
            continue
        if href.startswith("/IrohaKyokaiInformation/detail"):
            special_pages.append({"title": lbl, "url": href})
            continue
        pm = re.match(r"^/Yokozuna/profile/(\d+)/?$", href)
        if pm:
            tid = int(pm.group(1))
            norm_href = f"/Yokozuna/profile/{tid}/"
            if "＜＜" in lbl or "前" in lbl:
                prev_id, prev_url, prev_label = tid, norm_href, lbl
            elif "＞＞" in lbl or "次" in lbl:
                next_id, next_url, next_label = tid, norm_href, lbl
            elif prev_id is None and tid < profile_id:
                prev_id, prev_url, prev_label = tid, norm_href, lbl
            else:
                next_id, next_url, next_label = tid, norm_href, lbl
            continue
        if href.startswith("#"):
            continue
        extra_links.append({"href": href, "text": lbl})

    return {
        "detail_shikona": detail_shikona,
        "detail_kana": detail_kana,
        "photo_url": photo_url,
        "heya_name": basic_fields.get("所属部屋") or None,
        "real_name": basic_fields.get("本名") or None,
        "shikona_history": basic_fields.get("しこ名履歴") or None,
        "tenure_raw": basic_fields.get("横綱在位") or basic_fields.get("大関在位") or None,
        "birth_date_raw": basic_fields.get("生年月日") or None,
        "shusshin_detail": basic_fields.get("出身地") or None,
        "height_cm": parse_float_measure(basic_fields.get("身長", "")),
        "weight_kg": parse_float_measure(basic_fields.get("体重", "")),
        "tokuiwaza": basic_fields.get("得意技") or None,
        "awards": awards,
        "career_record_raw": career_raw,
        "makuuchi_record_raw": makuuchi_raw,
        "rank_record_label": rank_record_label,
        "rank_record_raw": rank_record_raw,
        "osaka_makuuchi_record_raw": osaka_makuuchi_raw,
        "debut_raw": milestones.get("初土俵") or None,
        "shin_juryo_raw": milestones.get("新十両") or None,
        "shin_nyumaku_raw": milestones.get("新入幕") or None,
        "shin_sanyaku_raw": milestones.get("新三役") or None,
        "ozeki_promo_raw": milestones.get("新大関") or None,
        "re_ozeki_promo_raw": milestones.get("再大関") or None,
        "yokozuna_promo_raw": milestones.get("新横綱") or None,
        "intai_raw": milestones.get("引退") or None,
        "prev_profile_id": prev_id,
        "prev_profile_url": prev_url,
        "prev_label": prev_label,
        "next_profile_id": next_id,
        "next_profile_url": next_url,
        "next_label": next_label,
        "back_list_url": back_url,
        "special_pages": special_pages,
        "youtube_videos": youtube_urls,
        "extra_fields": extra_fields,
        "extra_links": extra_links,
    }


def build_linkers(conn: sqlite3.Connection):
    """Build exact linkers to heya.heya_id and rikishi.nsk_id."""
    heya_map: Dict[str, int] = {}
    for r in conn.execute("SELECT heya_id, name, short_name FROM heya").fetchall():
        for nm in (r["name"], r["short_name"]):
            if nm:
                heya_map[normalize_search_text(nm)] = r["heya_id"]

    by_photo_code: Dict[str, int] = {}
    by_birth: Dict[str, List[sqlite3.Row]] = {}
    by_shikona: Dict[str, List[sqlite3.Row]] = {}
    for r in conn.execute(
        "SELECT nsk_id, shikona, shikona_search, real_name, birth_date, debut_basho, photo_url, thumb_url FROM rikishi WHERE nsk_id IS NOT NULL"
    ).fetchall():
        for u in (r["photo_url"], r["thumb_url"]):
            if u and "no_photo" not in u and "no_image" not in u:
                m = re.search(r"/(\d+)\.jpg$", u)
                if m:
                    by_photo_code[m.group(1)] = r["nsk_id"]
        if r["birth_date"]:
            by_birth.setdefault(r["birth_date"], []).append(r)
        if r["shikona_search"]:
            by_shikona.setdefault(r["shikona_search"], []).append(r)
        short = normalize_search_text(r["shikona"].split()[0]) if r["shikona"] else ""
        if short:
            by_shikona.setdefault(short, []).append(r)

    def link_heya(heya_name: Optional[str]) -> Optional[int]:
        if not heya_name:
            return None
        # Handle stable transfer chains like '間垣 → 伊勢ヶ濱' or '貴乃花 → 千賀ノ浦 → 常盤山'
        candidates = [p.strip() for p in re.split(r"[→・/／]", heya_name) if p.strip()]
        for part in reversed(candidates):
            k = normalize_search_text(part)
            if k in heya_map:
                return heya_map[k]
            if k.endswith("部屋") and k[:-2] in heya_map:
                return heya_map[k[:-2]]
        return None

    def link_rikishi(rec: Dict) -> Optional[int]:
        # 1. Exact official photo filename code (e.g. /img/sumo_data/rikishi/270x474/20002320.jpg)
        for u in (rec.get("photo_url"), rec.get("thumb_url")):
            if u and "/img/sumo_data/rikishi/" in u and "no_photo" not in u:
                m = re.search(r"/(\d+)\.jpg$", u)
                if m and m.group(1) in by_photo_code:
                    return by_photo_code[m.group(1)]

        # 2. Exact birth_date + (debut_basho or shikona or real_name)
        bd = rec.get("birth_date")
        if bd and bd in by_birth:
            cands = by_birth[bd]
            if len(cands) == 1:
                # Verify shikona or debut matches so we never mislink same-birthday wrestlers
                c = cands[0]
                s1 = normalize_search_text(rec["shikona"].split()[0])
                s2 = normalize_search_text(c["shikona"].split()[0])
                if s1 == s2 or (rec.get("debut_basho") and rec["debut_basho"] == c["debut_basho"]):
                    return c["nsk_id"]
            else:
                s1 = normalize_search_text(rec["shikona"].split()[0])
                for c in cands:
                    if normalize_search_text(c["shikona"].split()[0]) == s1:
                        return c["nsk_id"]
                if rec.get("debut_basho"):
                    for c in cands:
                        if c["debut_basho"] == rec["debut_basho"]:
                            return c["nsk_id"]
        return None

    return link_heya, link_rikishi


def main() -> None:
    parser = argparse.ArgumentParser(description="Scrape official historical Yokozuna & Ozeki pages")
    parser.add_argument("--workers", type=int, default=4)
    parser.add_argument("--delay", type=float, default=0.35)
    parser.add_argument("--refresh", action="store_true")
    parser.add_argument("--skip-images", action="store_true")
    args = parser.parse_args()

    client = PoliteClient(RAW_HTML_DIR, IMAGES_DIR, delay_seconds=args.delay, refresh=args.refresh)

    print("[1/4] Fetching /Yokozuna/yokozuna/ and /Yokozuna/ozeki/ list pages...")
    _, yoko_html = client.fetch_html("/Yokozuna/yokozuna/", "yokozuna/yokozuna_list.html")
    _, ozeki_html = client.fetch_html("/Yokozuna/ozeki/", "yokozuna/ozeki_list.html")

    yoko_items = parse_list_page("yokozuna", yoko_html)
    ozeki_items = parse_list_page("ozeki", ozeki_html)
    all_items = yoko_items + ozeki_items
    print(f"  Parsed {len(yoko_items)} Yokozuna + {len(ozeki_items)} Ozeki = {len(all_items)} total profiles")

    # Fetch all 128 detail pages
    print(f"[2/4] Fetching {len(all_items)} /Yokozuna/profile/{{id}}/ detail pages...")
    detail_map: Dict[int, Dict] = {}

    def _fetch_profile(pid: int) -> Tuple[int, Dict]:
        _, html_txt = client.fetch_html(f"/Yokozuna/profile/{pid}/", f"yokozuna/profile_{pid:03d}.html")
        return pid, parse_profile_page(pid, html_txt)

    with ThreadPoolExecutor(max_workers=args.workers) as pool:
        futs = [pool.submit(_fetch_profile, it["profile_id"]) for it in all_items]
        for f in as_completed(futs):
            pid, parsed = f.result()
            detail_map[pid] = parsed

    # Merge list + detail data & collect image URLs
    merged: List[Dict] = []
    img_urls: List[str] = []
    for it in all_items:
        pid = it["profile_id"]
        d = detail_map[pid]
        shikona = d["detail_shikona"] or it["shikona"]
        shikona_kana = it["shikona_kana"] or d["detail_kana"]
        shusshin = d["shusshin_detail"] or it["shusshin_list"]
        birth_date = parse_jp_date(d["birth_date_raw"] or "")
        cw, cl, ca, cb = parse_career_record(d["career_record_raw"] or "")
        mw, ml, ma, mb = parse_career_record(d["makuuchi_record_raw"] or "")

        rec = {
            **it,
            "shikona": shikona,
            "shikona_search": normalize_search_text(shikona),
            "shikona_kana": shikona_kana,
            "real_name": d["real_name"],
            "shikona_history": d["shikona_history"],
            "heya_name": d["heya_name"],
            "tenure_raw": d["tenure_raw"],
            "birth_date_raw": d["birth_date_raw"],
            "birth_date": birth_date,
            "shusshin": shusshin,
            "height_cm": d["height_cm"],
            "weight_kg": d["weight_kg"],
            "tokuiwaza": d["tokuiwaza"],
            "photo_url": d["photo_url"],
            "awards": d["awards"],
            "career_record_raw": d["career_record_raw"],
            "career_wins": cw,
            "career_losses": cl,
            "career_absences": ca,
            "career_basho_count": cb,
            "makuuchi_record_raw": d["makuuchi_record_raw"],
            "makuuchi_wins": mw,
            "makuuchi_losses": ml,
            "makuuchi_absences": ma,
            "makuuchi_basho_count": mb,
            "rank_record_label": d["rank_record_label"],
            "rank_record_raw": d["rank_record_raw"],
            "osaka_makuuchi_record_raw": d["osaka_makuuchi_record_raw"],
            "debut_raw": d["debut_raw"],
            "debut_basho": parse_jp_basho(d["debut_raw"] or ""),
            "shin_juryo_raw": d["shin_juryo_raw"],
            "shin_juryo_basho": parse_jp_basho(d["shin_juryo_raw"] or ""),
            "shin_nyumaku_raw": d["shin_nyumaku_raw"],
            "shin_nyumaku_basho": parse_jp_basho(d["shin_nyumaku_raw"] or ""),
            "shin_sanyaku_raw": d["shin_sanyaku_raw"],
            "shin_sanyaku_basho": parse_jp_basho(d["shin_sanyaku_raw"] or ""),
            "ozeki_promo_raw": d["ozeki_promo_raw"],
            "ozeki_promo_basho": parse_jp_basho(d["ozeki_promo_raw"] or ""),
            "re_ozeki_promo_raw": d["re_ozeki_promo_raw"],
            "re_ozeki_promo_basho": parse_jp_basho(d["re_ozeki_promo_raw"] or ""),
            "yokozuna_promo_raw": d["yokozuna_promo_raw"],
            "yokozuna_promo_basho": parse_jp_basho(d["yokozuna_promo_raw"] or ""),
            "intai_raw": d["intai_raw"],
            "intai_basho": parse_jp_basho(d["intai_raw"] or ""),
            "prev_profile_id": d["prev_profile_id"],
            "prev_profile_url": d["prev_profile_url"],
            "prev_label": d["prev_label"],
            "next_profile_id": d["next_profile_id"],
            "next_profile_url": d["next_profile_url"],
            "next_label": d["next_label"],
            "back_list_url": d["back_list_url"],
            "special_pages": d["special_pages"],
            "youtube_videos": d["youtube_videos"],
            "extra_fields": d["extra_fields"],
            "extra_links": d["extra_links"],
        }
        merged.append(rec)
        if rec["thumb_url"]:
            img_urls.append(rec["thumb_url"])
        if rec["photo_url"]:
            img_urls.append(rec["photo_url"])

    unique_imgs = sorted(set(img_urls))
    img_map: Dict[str, Optional[str]] = {}
    if not args.skip_images:
        print(f"[3/4] Archiving {len(unique_imgs)} unique Yokozuna/Ozeki portraits & thumbs...")
        with ThreadPoolExecutor(max_workers=args.workers) as pool:
            futs = {pool.submit(client.download_image, u): u for u in unique_imgs}
            done = 0
            for f in as_completed(futs):
                u = futs[f]
                img_map[u] = f.result()
                done += 1
                if done % 60 == 0 or done == len(unique_imgs):
                    print(f"  images: {done}/{len(unique_imgs)}")
    else:
        print("[3/4] Skipping images (--skip-images).")

    print("[4/4] Writing to SQLite and auto-linking heya & rikishi...")
    conn = get_connection(DB_PATH)
    link_heya, link_rikishi = build_linkers(conn)
    ts = now_iso()

    linked_heya_cnt = 0
    linked_rikishi_cnt = 0
    with conn:
        for rec in merged:
            hid = link_heya(rec["heya_name"])
            nsk = link_rikishi(rec)
            if hid is not None:
                linked_heya_cnt += 1
            if nsk is not None:
                linked_rikishi_cnt += 1
            aw = rec["awards"]
            ef = rec["extra_fields"]
            el = rec["extra_links"]
            sp = rec["special_pages"]
            yt = rec["youtube_videos"]
            conn.execute(
                """
                INSERT INTO rekidai_yokozuna_ozeki (
                    profile_id, role_type, list_order, generation, generation_label, era_group, official_url,
                    shikona, shikona_search, shikona_kana, ruby_html, real_name, shikona_history,
                    heya_name, linked_heya_id, tenure_raw, tenure_list_raw,
                    birth_date_raw, birth_date, shusshin, height_cm, weight_kg, tokuiwaza,
                    thumb_url, thumb_local_path, photo_url, photo_local_path,
                    list_yusho_count,
                    yusho_makuuchi, yusho_juryo, yusho_makushita, yusho_sandanme, yusho_jonidan, yusho_jonokuchi,
                    shukun_count, kanto_count, gino_count, kinboshi_count,
                    career_record_raw, career_wins, career_losses, career_absences, career_basho_count,
                    makuuchi_record_raw, makuuchi_wins, makuuchi_losses, makuuchi_absences, makuuchi_basho_count,
                    rank_record_label, rank_record_raw, osaka_makuuchi_record_raw,
                    debut_raw, debut_basho, shin_juryo_raw, shin_juryo_basho,
                    shin_nyumaku_raw, shin_nyumaku_basho, shin_sanyaku_raw, shin_sanyaku_basho,
                    ozeki_promo_raw, ozeki_promo_basho, re_ozeki_promo_raw, re_ozeki_promo_basho,
                    yokozuna_promo_raw, yokozuna_promo_basho,
                    intai_raw, intai_basho,
                    prev_profile_id, prev_profile_url, prev_label,
                    next_profile_id, next_profile_url, next_label,
                    back_list_url, special_pages_json, youtube_videos_json, linked_rikishi_nsk_id,
                    extra_fields_json, extra_links_json, updated_at
                ) VALUES (
                    ?, ?, ?, ?, ?, ?, ?,
                    ?, ?, ?, ?, ?, ?,
                    ?, ?, ?, ?,
                    ?, ?, ?, ?, ?, ?,
                    ?, ?, ?, ?,
                    ?,
                    ?, ?, ?, ?, ?, ?,
                    ?, ?, ?, ?,
                    ?, ?, ?, ?, ?,
                    ?, ?, ?, ?, ?,
                    ?, ?, ?,
                    ?, ?, ?, ?,
                    ?, ?, ?, ?,
                    ?, ?, ?, ?,
                    ?, ?,
                    ?, ?,
                    ?, ?, ?,
                    ?, ?, ?,
                    ?, ?, ?, ?,
                    ?, ?, ?
                )
                ON CONFLICT(profile_id) DO UPDATE SET
                    role_type=excluded.role_type,
                    list_order=excluded.list_order,
                    generation=excluded.generation,
                    generation_label=excluded.generation_label,
                    era_group=excluded.era_group,
                    official_url=excluded.official_url,
                    shikona=excluded.shikona,
                    shikona_search=excluded.shikona_search,
                    shikona_kana=excluded.shikona_kana,
                    ruby_html=excluded.ruby_html,
                    real_name=excluded.real_name,
                    shikona_history=excluded.shikona_history,
                    heya_name=excluded.heya_name,
                    linked_heya_id=excluded.linked_heya_id,
                    tenure_raw=excluded.tenure_raw,
                    tenure_list_raw=excluded.tenure_list_raw,
                    birth_date_raw=excluded.birth_date_raw,
                    birth_date=excluded.birth_date,
                    shusshin=excluded.shusshin,
                    height_cm=excluded.height_cm,
                    weight_kg=excluded.weight_kg,
                    tokuiwaza=excluded.tokuiwaza,
                    thumb_url=excluded.thumb_url,
                    thumb_local_path=COALESCE(excluded.thumb_local_path, rekidai_yokozuna_ozeki.thumb_local_path),
                    photo_url=excluded.photo_url,
                    photo_local_path=COALESCE(excluded.photo_local_path, rekidai_yokozuna_ozeki.photo_local_path),
                    list_yusho_count=excluded.list_yusho_count,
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
                    rank_record_label=excluded.rank_record_label,
                    rank_record_raw=excluded.rank_record_raw,
                    osaka_makuuchi_record_raw=excluded.osaka_makuuchi_record_raw,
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
                    re_ozeki_promo_raw=excluded.re_ozeki_promo_raw,
                    re_ozeki_promo_basho=excluded.re_ozeki_promo_basho,
                    yokozuna_promo_raw=excluded.yokozuna_promo_raw,
                    yokozuna_promo_basho=excluded.yokozuna_promo_basho,
                    intai_raw=excluded.intai_raw,
                    intai_basho=excluded.intai_basho,
                    prev_profile_id=excluded.prev_profile_id,
                    prev_profile_url=excluded.prev_profile_url,
                    prev_label=excluded.prev_label,
                    next_profile_id=excluded.next_profile_id,
                    next_profile_url=excluded.next_profile_url,
                    next_label=excluded.next_label,
                    back_list_url=excluded.back_list_url,
                    special_pages_json=excluded.special_pages_json,
                    youtube_videos_json=excluded.youtube_videos_json,
                    linked_rikishi_nsk_id=excluded.linked_rikishi_nsk_id,
                    extra_fields_json=excluded.extra_fields_json,
                    extra_links_json=excluded.extra_links_json,
                    updated_at=excluded.updated_at
                """,
                (
                    rec["profile_id"], rec["role_type"], rec["list_order"],
                    rec["generation"], rec["generation_label"], rec["era_group"], rec["official_url"],
                    rec["shikona"], rec["shikona_search"], rec["shikona_kana"], rec["ruby_html"],
                    rec["real_name"], rec["shikona_history"],
                    rec["heya_name"], hid, rec["tenure_raw"], rec["tenure_list_raw"],
                    rec["birth_date_raw"], rec["birth_date"], rec["shusshin"],
                    rec["height_cm"], rec["weight_kg"], rec["tokuiwaza"],
                    rec["thumb_url"], img_map.get(rec["thumb_url"] or ""),
                    rec["photo_url"], img_map.get(rec["photo_url"] or ""),
                    rec["list_yusho_count"],
                    aw["yusho_makuuchi"], aw["yusho_juryo"], aw["yusho_makushita"],
                    aw["yusho_sandanme"], aw["yusho_jonidan"], aw["yusho_jonokuchi"],
                    aw["shukun_count"], aw["kanto_count"], aw["gino_count"], aw["kinboshi_count"],
                    rec["career_record_raw"], rec["career_wins"], rec["career_losses"],
                    rec["career_absences"], rec["career_basho_count"],
                    rec["makuuchi_record_raw"], rec["makuuchi_wins"], rec["makuuchi_losses"],
                    rec["makuuchi_absences"], rec["makuuchi_basho_count"],
                    rec["rank_record_label"], rec["rank_record_raw"], rec["osaka_makuuchi_record_raw"],
                    rec["debut_raw"], rec["debut_basho"],
                    rec["shin_juryo_raw"], rec["shin_juryo_basho"],
                    rec["shin_nyumaku_raw"], rec["shin_nyumaku_basho"],
                    rec["shin_sanyaku_raw"], rec["shin_sanyaku_basho"],
                    rec["ozeki_promo_raw"], rec["ozeki_promo_basho"],
                    rec["re_ozeki_promo_raw"], rec["re_ozeki_promo_basho"],
                    rec["yokozuna_promo_raw"], rec["yokozuna_promo_basho"],
                    rec["intai_raw"], rec["intai_basho"],
                    rec["prev_profile_id"], rec["prev_profile_url"], rec["prev_label"],
                    rec["next_profile_id"], rec["next_profile_url"], rec["next_label"],
                    rec["back_list_url"],
                    json.dumps(sp, ensure_ascii=False) if sp else None,
                    json.dumps(yt, ensure_ascii=False) if yt else None,
                    nsk,
                    json.dumps(ef, ensure_ascii=False) if ef else None,
                    json.dumps(el, ensure_ascii=False) if el else None,
                    ts,
                ),
            )

        set_meta(conn, "phase4_yokozuna_ozeki_completed_at", ts)
        set_meta(conn, "phase4_yokozuna_count", str(len(yoko_items)))
        set_meta(conn, "phase4_ozeki_count", str(len(ozeki_items)))

    conn.close()
    print(
        f"Done! Yokozuna={len(yoko_items)}, Ozeki={len(ozeki_items)}, "
        f"linked_heya={linked_heya_cnt}/{len(merged)}, linked_rikishi={linked_rikishi_cnt}/{len(merged)}, "
        f"client_stats={client.stats}"
    )


if __name__ == "__main__":
    main()
