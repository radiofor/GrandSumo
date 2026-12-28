"""Phase 4A: Scrape official 82 Kimarite + 5 Higi + 8 Kinjite + 5 Basic Sumo Terms
from sumo.or.jp (/Kimarite/show/, /Kimarite/detail/{1..87}/, /IrohaKnowledge/sekitorikun82/,
/js/kimarite.js, /js/sekitorikun/CommonKimariteNew.js) and archive all official illustrations.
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
from jp_utils import clean_text, kanji_to_int, normalize_search_text, parse_jp_basho, strip_tags

ROOT = Path(__file__).resolve().parent.parent
DATA_DIR = ROOT / "data"
DB_PATH = DATA_DIR / "sumo.db"
RAW_HTML_DIR = DATA_DIR / "raw_html"
IMAGES_DIR = DATA_DIR / "images"

CATEGORY_MAP = {
    0: ("kimarite", "基本技"),
    1: ("kimarite", "投げ手"),
    2: ("kimarite", "掛け手"),
    3: ("kimarite", "反り手"),
    4: ("kimarite", "捻り手"),
    5: ("kimarite", "特殊技"),
    6: ("higi", "勝負結果"),
    7: ("kinjite", "禁じ手（反則）"),
    8: ("term", "用語解説"),
}

# Known spelling/kana variants between CommonKimariteNew.js and /Kimarite/detail/
KANA_FIXES = {
    9: "こてなげ",  # Official JS typo: YOMI:"げ" for 小手投げ
    22: "ちょんがけ",  # Official JS typo: YOMI:"ちょんがげ" for ちょん掛け
}

NAME_ALIAS_TO_CANONICAL = {
    "つかみ投げ": "掴み投げ",
    "たすき反り": "襷反り",
    "外たすき反り": "外襷反り",
    "ずぶねり": "頭捻り",
    "浴せ倒し": "浴びせ倒し",
    "突き膝": "つきひざ",
    "突き手": "つき手",
}


def canonical_name(name: str) -> str:
    n = clean_text(name)
    return NAME_ALIAS_TO_CANONICAL.get(n, n)


def extract_main_content(html_text: str) -> str:
    m = re.search(r'<div[^>]+id="mainContent"[^>]*>(.*?)</section>', html_text, re.S)
    if m:
        return m.group(1)
    m2 = re.search(r'<div[^>]+id="mainContent"[^>]*>(.*)<dl[^>]+class="local_nav"', html_text, re.S)
    return m2.group(1) if m2 else html_text


def parse_kimarite_js(js_text: str) -> Dict[int, int]:
    """Parse var kimariteConv={2:35,...}; -> {sekitorikun_idx: torikumi_kimarite_id}."""
    m = re.search(r"var\s+kimariteConv\s*=\s*\{([^}]+)\}", js_text)
    if not m:
        raise ValueError("Could not find kimariteConv in /js/kimarite.js")
    idx_to_tid: Dict[int, int] = {}
    for pair in re.findall(r"(\d+)\s*:\s*(\d+)", m.group(1)):
        tid, sidx = int(pair[0]), int(pair[1])
        if sidx == 99:
            continue
        if sidx in idx_to_tid:
            raise ValueError(f"Duplicate kimariteConv mapping for sekitorikun_idx={sidx}: {idx_to_tid[sidx]} vs {tid}")
        idx_to_tid[sidx] = tid
    return idx_to_tid


def parse_common_kimarite_js(js_text: str) -> List[Dict]:
    """Parse KimariteTBL[0..99] from /js/sekitorikun/CommonKimariteNew.js."""
    entries: List[Dict] = []
    pattern = re.compile(
        r'KimariteTBL\[(\d+)\]\s*=\s*\{'
        r'NAME:"([^"]*)",'
        r'YOMI:"([^"]*)",'
        r'RNAME:"([^"]*)",'
        r'KIND:(\d+),'
        r'IMG1:"([^"]*)",'
        r'IMG2:"([^"]*)"\}'
    )
    for m in pattern.finditer(js_text):
        idx = int(m.group(1))
        name = clean_text(m.group(2))
        yomi = KANA_FIXES.get(idx, clean_text(m.group(3)))
        rname = m.group(4)
        kind = int(m.group(5))
        img1 = m.group(6).strip()
        img2 = m.group(7).strip()

        # Official JS puts both kinjite (87..94) and terms (95..99) under KIND:7; split by IMG1 prefix
        if kind == 7 and img1.startswith("kaisetu_"):
            cat_code = 8
        else:
            cat_code = kind
        entry_type, cat_jp = CATEGORY_MAP[cat_code]
        entries.append({
            "sekitorikun_idx": idx,
            "entry_type": entry_type,
            "category_code": cat_code,
            "category_jp": cat_jp,
            "name": name,
            "kana": yomi,
            "ruby_html": rname,
            "illust_text_url": f"/img/sekitorikun/kimarite/new/{img1}" if img1 else None,
            "illust_action_url": f"/img/sekitorikun/kimarite/new/{img2}" if img2 else None,
        })
    if len(entries) != 100:
        raise ValueError(f"Expected 100 entries in CommonKimariteNew.js, got {len(entries)}")
    return entries


def parse_kimarite_show(html_text: str) -> Tuple[Dict[int, Dict], Dict[int, Dict], str]:
    """Parse /Kimarite/show/ -> (list_items_by_detail_id, ranking_by_detail_id, period_raw)."""
    main = extract_main_content(html_text)
    tables = re.findall(r"<table[^>]*>(.*?)</table>", main, re.S)
    list_items: Dict[int, Dict] = {}
    ranking_items: Dict[int, Dict] = {}
    period_raw = ""

    for tbl in tables:
        if "決まり手ランキング" in tbl:
            pm = re.search(r"(期間：[^<]+)", tbl)
            bm = re.search(r"(取組数：[^<]+)", tbl)
            parts = [clean_text(x.group(1)) for x in (pm, bm) if x]
            period_raw = " / ".join(parts)
            for tr in re.findall(r"<tr[^>]*>(.*?)</tr>", tbl, re.S):
                dm = re.search(r'/Kimarite/detail/(\d+)/?', tr)
                if not dm:
                    continue
                did = int(dm.group(1))
                tds = [strip_tags(x) for x in re.findall(r"<td[^>]*>(.*?)</td>", tr, re.S)]
                if len(tds) >= 4:
                    rm = re.search(r"(\d+)", tds[0])
                    cm = re.search(r"([\d,]+)", tds[2])
                    pm2 = re.search(r"(\d+(?:\.\d+)?)", tds[3])
                    ranking_items[did] = {
                        "rank_position": int(rm.group(1)) if rm else None,
                        "official_count": int(cm.group(1).replace(",", "")) if cm else None,
                        "official_ratio_pct": float(pm2.group(1)) if pm2 else None,
                    }
        elif "/Kimarite/detail/" in tbl and "読みがな" in tbl:
            for tr in re.findall(r"<tr[^>]*>(.*?)</tr>", tbl, re.S):
                dm = re.search(r'<a[^>]+href=["\'](/Kimarite/detail/(\d+)/?)["\'][^>]*>(.*?)</a>', tr, re.S)
                if not dm:
                    continue
                url, did_s, name_raw = dm.groups()
                did = int(did_s)
                im = re.search(r'<img[^>]+src=["\']([^"\']+)["\']', tr)
                km = re.search(r"（([^）]+)）", strip_tags(tr))
                tds = [strip_tags(x) for x in re.findall(r"<td[^>]*>(.*?)</td>", tr, re.S)]
                list_items[did] = {
                    "detail_id": did,
                    "official_url": url if url.endswith("/") else url + "/",
                    "name": strip_tags(name_raw),
                    "kana": clean_text(km.group(1)) if km else "",
                    "category_jp": tds[2] if len(tds) >= 3 else "",
                    "thumb_url": im.group(1).strip() if im else None,
                }
    return list_items, ranking_items, period_raw


def parse_bout_day(raw: str) -> Optional[int]:
    s = clean_text(raw)
    if "初日" in s:
        return 1
    if "中日" in s:
        return 8
    if "千秋楽" in s:
        return 15
    m = re.search(r"([0-9〇零一二三四五六七八九十]+)\s*日目", s)
    if m:
        return kanji_to_int(m.group(1))
    return None


def parse_kimarite_detail(detail_id: int, html_text: str) -> Dict:
    """Parse /Kimarite/detail/{id}/ capturing all text, photo, ranking, top/rare rikishi, and safety-net links."""
    main = extract_main_content(html_text)
    h2s = [strip_tags(x) for x in re.findall(r"<h2[^>]*>(.*?)</h2>", main, re.S)]
    title_name = h2s[1] if len(h2s) >= 2 else (h2s[0] if h2s else "")

    # Main photo (/img/kimarite/kimarite_XX.jpg)
    pm = re.search(r'<p[^>]+class="txtC"[^>]*>\s*<img[^>]+src=["\']([^"\']+)["\']', main, re.S)
    photo_url = pm.group(1).strip() if pm else None

    tables = re.findall(r"<table[^>]*>(.*?)</table>", main, re.S)
    description_jp = ""
    rank_info: Dict = {}
    top_rikishi: List[Dict] = []
    rare_winners: List[Dict] = []
    period_raw = ""
    extra_fields: Dict = {}

    for idx, tbl in enumerate(tables):
        if idx == 0:
            # Explanation table: th = category + name, td = description
            td_m = re.search(r"<td[^>]*>(.*?)</td>", tbl, re.S)
            if td_m:
                # Preserve intentional line breaks
                desc_html = re.sub(r"<br\s*/?>", "\n", td_m.group(1), flags=re.I)
                desc_txt = re.sub(r"<[^>]+>", "", desc_html)
                lines = [clean_text(line) for line in desc_txt.splitlines()]
                description_jp = "\n".join(l for l in lines if l)
        elif "決まり手" in tbl and "ランキング" in tbl and "割合" in tbl:
            trs = re.findall(r"<tr[^>]*>(.*?)</tr>", tbl, re.S)
            if len(trs) >= 2:
                tds = [strip_tags(x) for x in re.findall(r"<td[^>]*>(.*?)</td>", trs[1], re.S)]
                if len(tds) >= 4:
                    rm = re.search(r"(\d+)", tds[0])
                    cm = re.search(r"([\d,]+)", tds[2])
                    pm2 = re.search(r"(\d+(?:\.\d+)?)", tds[3])
                    rank_info = {
                        "rank_position": int(rm.group(1)) if rm else None,
                        "official_count": int(cm.group(1).replace(",", "")) if cm else None,
                        "official_ratio_pct": float(pm2.group(1)) if pm2 else None,
                    }
        elif "の多い力士" in tbl:
            p_m = re.search(r"(期間：[^<]+)", tbl)
            b_m = re.search(r"(取組数：[^<]+)", tbl)
            period_raw = " / ".join(clean_text(x.group(1)) for x in (p_m, b_m) if x)
            trs = re.findall(r"<tr[^>]*>(.*?)</tr>", tbl, re.S)
            order = 0
            for tr in trs[2:]:
                td_htmls = re.findall(r"<td[^>]*>(.*?)</td>", tr, re.S)
                if len(td_htmls) < 2:
                    continue
                cnt_s = strip_tags(td_htmls[1]).replace(",", "")
                if not cnt_s.isdigit():
                    continue
                order += 1
                cell = td_htmls[0]
                rank_m = re.search(r'<span[^>]+class="fnt16"[^>]*>(.*?)</span>', cell, re.S)
                name_m = re.search(r'<span[^>]+class="fnt18"[^>]*>(.*?)</span>', cell, re.S)
                rank_label = strip_tags(rank_m.group(1)) if rank_m else ""
                shikona = strip_tags(name_m.group(1)) if name_m else strip_tags(cell)
                # Retirement note after fnt18 span
                intai_note = ""
                if name_m:
                    tail = strip_tags(cell[name_m.end():])
                    if tail:
                        intai_note = tail
                top_rikishi.append({
                    "sort_order": order,
                    "rank_label": rank_label,
                    "shikona": shikona,
                    "intai_note": intai_note or None,
                    "win_count": int(cnt_s),
                })
        elif "で勝った力士" in tbl:
            p_m = re.search(r"(期間：[^<]+)", tbl)
            b_m = re.search(r"(取組数：[^<]+)", tbl)
            period_raw = " / ".join(clean_text(x.group(1)) for x in (p_m, b_m) if x)
            trs = re.findall(r"<tr[^>]*>(.*?)</tr>", tbl, re.S)
            order = 0
            for tr in trs[2:]:
                td_htmls = re.findall(r"<td[^>]*>(.*?)</td>", tr, re.S)
                if len(td_htmls) < 2:
                    continue
                date_raw = strip_tags(td_htmls[0])
                cell = td_htmls[1]
                if not date_raw:
                    continue
                order += 1
                # Split cell around opening '(' span for current shikona
                parts = re.split(r'<span[^>]+class="fnt16"[^>]*>\s*\(\s*</span>', cell, maxsplit=1)
                bout_part = parts[0]
                curr_part = parts[1] if len(parts) > 1 else ""

                r1 = re.search(r'<span[^>]+class="fnt16"[^>]*>(.*?)</span>', bout_part, re.S)
                n1 = re.search(r'<span[^>]+class="fnt18"[^>]*>(.*?)</span>', bout_part, re.S)
                rank_at_bout = strip_tags(r1.group(1)) if r1 else ""
                shikona_at_bout = strip_tags(n1.group(1)) if n1 else strip_tags(bout_part)

                current_rank = ""
                current_shikona = ""
                intai_note = None
                if curr_part:
                    r2 = re.search(r'<span[^>]+class="fnt16"[^>]*>(.*?)</span>', curr_part, re.S)
                    n2 = re.search(r'<span[^>]+class="fnt18"[^>]*>(.*?)</span>', curr_part, re.S)
                    current_rank = strip_tags(r2.group(1)) if r2 else ""
                    current_shikona = strip_tags(n2.group(1)) if n2 else ""
                    close_m = re.search(r'<span[^>]+class="fnt16"[^>]*>\s*\)\s*</span>(.*)', curr_part, re.S)
                    if close_m:
                        tail = strip_tags(close_m.group(1))
                        if tail:
                            intai_note = tail

                rare_winners.append({
                    "sort_order": order,
                    "bout_date_raw": date_raw,
                    "basho_id": parse_jp_basho(date_raw),
                    "day": parse_bout_day(date_raw),
                    "rank_at_bout": rank_at_bout or None,
                    "shikona_at_bout": shikona_at_bout,
                    "current_rank": current_rank or None,
                    "current_shikona": current_shikona or None,
                    "intai_note": intai_note,
                })
        elif "その他の" in tbl:
            # Sibling kimarite list table (already captured via main list)
            continue
        else:
            extra_fields[f"unexpected_table_{idx}"] = strip_tags(tbl)[:300]

    # Safety-net check for unexpected links / iframes inside mainContent
    extra_links: List[Dict] = []
    for href, inner in re.findall(r'<a[^>]+href=["\']([^"\']+)["\'][^>]*>(.*?)</a>', main, re.S):
        if href.startswith("/Kimarite/detail/") or href.startswith("#"):
            continue
        extra_links.append({"href": href, "text": strip_tags(inner)})
    iframes = re.findall(r'<iframe[^>]+src=["\']([^"\']+)["\']', main, re.I)
    if iframes:
        extra_fields["iframes"] = iframes

    return {
        "detail_id": detail_id,
        "title_name": title_name,
        "photo_url": photo_url,
        "description_jp": description_jp,
        "rank_info": rank_info,
        "period_raw": period_raw,
        "top_rikishi": top_rikishi,
        "rare_winners": rare_winners,
        "extra_fields": extra_fields,
        "extra_links": extra_links,
    }


def build_rikishi_matcher(conn: sqlite3.Connection):
    """Build lookup index to accurately match top-rikishi entries to rikishi.nsk_id."""
    rows = conn.execute(
        """
        SELECT nsk_id, shikona, shikona_search, is_retired, intai_basho, current_rank, highest_rank
        FROM rikishi
        WHERE nsk_id IS NOT NULL
        """
    ).fetchall()
    by_short_norm: Dict[str, List[sqlite3.Row]] = {}
    for r in rows:
        # Take surname/main shikona token (before space) as well as full normalized shikona
        short = r["shikona"].split()[0] if r["shikona"] else ""
        for key in {normalize_search_text(short), r["shikona_search"] or ""}:
            if key:
                by_short_norm.setdefault(key, []).append(r)

    # Also check banzuke shikona (in case a wrestler changed shikona after 2013)
    banzuke_rows = conn.execute(
        "SELECT DISTINCT nsk_id, shikona FROM banzuke"
    ).fetchall()
    nsk_to_row = {r["nsk_id"]: r for r in rows}
    for br in banzuke_rows:
        short = br["shikona"].split()[0] if br["shikona"] else ""
        key = normalize_search_text(short)
        if key and br["nsk_id"] in nsk_to_row:
            lst = by_short_norm.setdefault(key, [])
            if all(x["nsk_id"] != br["nsk_id"] for x in lst):
                lst.append(nsk_to_row[br["nsk_id"]])

    def match(shikona: str, rank_label: str, intai_note: Optional[str]) -> Optional[int]:
        key = normalize_search_text(shikona)
        cands = by_short_norm.get(key, [])
        if not cands:
            return None
        if len(cands) == 1:
            return cands[0]["nsk_id"]

        # Disambiguate by retirement basho first
        intai_basho = parse_jp_basho(intai_note or "") if intai_note else None
        if intai_basho:
            exact = [c for c in cands if c["intai_basho"] == intai_basho]
            if len(exact) == 1:
                return exact[0]["nsk_id"]
            if exact:
                cands = exact
        else:
            # Active wrestler (no retirement note)
            active = [c for c in cands if c["is_retired"] == 0]
            if len(active) == 1:
                return active[0]["nsk_id"]
            if active:
                cands = active

        # Disambiguate by current_rank or highest_rank
        if rank_label:
            clean_rk = rank_label.lstrip("元")
            rk_match = [
                c for c in cands
                if (c["current_rank"] and clean_rk in c["current_rank"])
                or (c["highest_rank"] and clean_rk in c["highest_rank"])
            ]
            if len(rk_match) == 1:
                return rk_match[0]["nsk_id"]

        # Fallback: pick wrestler with highest nsk_id (most recent active in 2013-2026)
        cands_sorted = sorted(cands, key=lambda c: c["nsk_id"], reverse=True)
        return cands_sorted[0]["nsk_id"]

    return match


def main() -> None:
    parser = argparse.ArgumentParser(description="Scrape official Kimarite encyclopedia + illustrations")
    parser.add_argument("--workers", type=int, default=4)
    parser.add_argument("--delay", type=float, default=0.35)
    parser.add_argument("--refresh", action="store_true")
    parser.add_argument("--skip-images", action="store_true")
    args = parser.parse_args()

    client = PoliteClient(RAW_HTML_DIR, IMAGES_DIR, delay_seconds=args.delay, refresh=args.refresh)

    print("[1/5] Fetching official Kimarite index, sekitorikun82, and JS master files...")
    _, show_html = client.fetch_html("/Kimarite/show/", "kimarite/show.html")
    _, seki_html = client.fetch_html("/IrohaKnowledge/sekitorikun82/", "kimarite/sekitorikun82.html")
    _, kima_js = client.fetch_html("/js/kimarite.js", "kimarite/kimarite.js")
    _, common_js = client.fetch_html("/js/sekitorikun/CommonKimariteNew.js", "kimarite/CommonKimariteNew.js")

    idx_to_tid = parse_kimarite_js(kima_js)
    master_entries = parse_common_kimarite_js(common_js)
    list_items, ranking_items, show_period = parse_kimarite_show(show_html)
    print(f"  CommonKimariteNew.js: {len(master_entries)} entries; kimariteConv: {len(idx_to_tid)} mappings")
    print(f"  /Kimarite/show/: {len(list_items)} detail links, {len(ranking_items)} ranking rows")

    # Fetch all 87 detail pages concurrently
    detail_ids = sorted(list_items.keys())
    print(f"[2/5] Fetching {len(detail_ids)} /Kimarite/detail/{{id}}/ pages...")
    detail_data: Dict[int, Dict] = {}

    def _fetch_detail(did: int) -> Tuple[int, Dict]:
        _, html_txt = client.fetch_html(f"/Kimarite/detail/{did}/", f"kimarite/detail_{did:02d}.html")
        return did, parse_kimarite_detail(did, html_txt)

    with ThreadPoolExecutor(max_workers=args.workers) as pool:
        futs = [pool.submit(_fetch_detail, did) for did in detail_ids]
        for f in as_completed(futs):
            did, parsed = f.result()
            detail_data[did] = parsed

    # Align 87 detail pages with CommonKimariteNew.js entries [0..86] by canonical name / kana
    print("[3/5] Merging master JS, /Kimarite/show/, /Kimarite/detail/, and kimariteConv...")
    by_canon_name: Dict[str, Dict] = {canonical_name(e["name"]): e for e in master_entries}
    by_kana: Dict[str, Dict] = {e["kana"]: e for e in master_entries}

    matched_detail_ids = set()
    for did in detail_ids:
        li = list_items[did]
        dd = detail_data[did]
        cname = canonical_name(li["name"])
        target = by_canon_name.get(cname) or by_kana.get(li["kana"])
        if not target:
            raise AssertionError(f"Could not match detail_id={did} name={li['name']!r} kana={li['kana']!r} to KimariteTBL!")
        if "detail_id" in target:
            raise AssertionError(f"Duplicate match for {target['name']}: detail {target['detail_id']} vs {did}")

        rk = ranking_items.get(did) or dd["rank_info"] or {}
        target["detail_id"] = did
        target["official_url"] = li["official_url"]
        target["kana"] = li["kana"] or target["kana"]
        target["description_jp"] = dd["description_jp"]
        target["rank_position"] = rk.get("rank_position")
        target["official_count"] = rk.get("official_count")
        target["official_ratio_pct"] = rk.get("official_ratio_pct")
        target["ranking_period_raw"] = dd["period_raw"] or show_period
        target["photo_url"] = dd["photo_url"]
        target["thumb_url"] = li["thumb_url"]
        target["top_rikishi"] = dd["top_rikishi"]
        target["rare_winners"] = dd["rare_winners"]
        target["extra_fields"] = dd["extra_fields"]
        target["extra_links"] = dd["extra_links"]
        matched_detail_ids.add(did)

    # Verify all 0..86 got matched
    for e in master_entries:
        idx = e["sekitorikun_idx"]
        e["torikumi_kimarite_id"] = idx_to_tid.get(idx)
        if idx <= 86 and "detail_id" not in e:
            raise AssertionError(f"KimariteTBL[{idx}] ({e['name']}) was not matched to any /Kimarite/detail/ page!")
        if idx >= 87:
            e["official_url"] = "/IrohaKnowledge/sekitorikun82/"

    # Download all official images (real photos, thumbnails, and 2-step sekitorikun GIFs)
    img_urls: List[str] = []
    for e in master_entries:
        for k in ("photo_url", "thumb_url", "illust_text_url", "illust_action_url"):
            u = e.get(k)
            if u:
                img_urls.append(u)
    # Also archive sekitorikun82 banner/intro images
    img_urls.extend([
        "/img/sekitorikun/common/kimarite.gif",
        "/img/sekitorikun/kimarite/new/index_img.gif",
    ])
    unique_imgs = sorted(set(img_urls))
    img_map: Dict[str, Optional[str]] = {}
    if not args.skip_images:
        print(f"[4/5] Downloading {len(unique_imgs)} official Kimarite images & illustrations...")
        with ThreadPoolExecutor(max_workers=args.workers) as pool:
            futs = {pool.submit(client.download_image, u): u for u in unique_imgs}
            done = 0
            for f in as_completed(futs):
                u = futs[f]
                img_map[u] = f.result()
                done += 1
                if done % 100 == 0 or done == len(unique_imgs):
                    print(f"  images: {done}/{len(unique_imgs)}")
    else:
        print("[4/5] Skipping images (--skip-images).")

    # Write to SQLite
    print("[5/5] Writing to SQLite and auto-linking top rikishi...")
    conn = get_connection(DB_PATH)
    matcher = build_rikishi_matcher(conn)
    ts = now_iso()

    with conn:
        for e in master_entries:
            ef = e.get("extra_fields") or {}
            el = e.get("extra_links") or []
            conn.execute(
                """
                INSERT INTO kimarite (
                    sekitorikun_idx, detail_id, torikumi_kimarite_id,
                    entry_type, category_code, category_jp,
                    name, name_search, kana, ruby_html, description_jp, official_url,
                    rank_position, official_count, official_ratio_pct, ranking_period_raw,
                    photo_url, photo_local_path, thumb_url, thumb_local_path,
                    illust_text_url, illust_text_local_path,
                    illust_action_url, illust_action_local_path,
                    extra_fields_json, extra_links_json, updated_at
                ) VALUES (
                    ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?
                )
                ON CONFLICT(sekitorikun_idx) DO UPDATE SET
                    detail_id=excluded.detail_id,
                    torikumi_kimarite_id=excluded.torikumi_kimarite_id,
                    entry_type=excluded.entry_type,
                    category_code=excluded.category_code,
                    category_jp=excluded.category_jp,
                    name=excluded.name,
                    name_search=excluded.name_search,
                    kana=excluded.kana,
                    ruby_html=excluded.ruby_html,
                    description_jp=excluded.description_jp,
                    official_url=excluded.official_url,
                    rank_position=excluded.rank_position,
                    official_count=excluded.official_count,
                    official_ratio_pct=excluded.official_ratio_pct,
                    ranking_period_raw=excluded.ranking_period_raw,
                    photo_url=excluded.photo_url,
                    photo_local_path=COALESCE(excluded.photo_local_path, kimarite.photo_local_path),
                    thumb_url=excluded.thumb_url,
                    thumb_local_path=COALESCE(excluded.thumb_local_path, kimarite.thumb_local_path),
                    illust_text_url=excluded.illust_text_url,
                    illust_text_local_path=COALESCE(excluded.illust_text_local_path, kimarite.illust_text_local_path),
                    illust_action_url=excluded.illust_action_url,
                    illust_action_local_path=COALESCE(excluded.illust_action_local_path, kimarite.illust_action_local_path),
                    extra_fields_json=excluded.extra_fields_json,
                    extra_links_json=excluded.extra_links_json,
                    updated_at=excluded.updated_at
                """,
                (
                    e["sekitorikun_idx"],
                    e.get("detail_id"),
                    e.get("torikumi_kimarite_id"),
                    e["entry_type"],
                    e["category_code"],
                    e["category_jp"],
                    e["name"],
                    normalize_search_text(e["name"]),
                    e["kana"],
                    e["ruby_html"],
                    e.get("description_jp"),
                    e.get("official_url"),
                    e.get("rank_position"),
                    e.get("official_count"),
                    e.get("official_ratio_pct"),
                    e.get("ranking_period_raw"),
                    e.get("photo_url"),
                    img_map.get(e.get("photo_url") or ""),
                    e.get("thumb_url"),
                    img_map.get(e.get("thumb_url") or ""),
                    e.get("illust_text_url"),
                    img_map.get(e.get("illust_text_url") or ""),
                    e.get("illust_action_url"),
                    img_map.get(e.get("illust_action_url") or ""),
                    json.dumps(ef, ensure_ascii=False) if ef else None,
                    json.dumps(el, ensure_ascii=False) if el else None,
                    ts,
                ),
            )

        # Upsert top rikishi rows (never wipe existing table if nothing was parsed)
        if any(e.get("top_rikishi") for e in master_entries):
            conn.execute("DELETE FROM kimarite_top_rikishi")
        top_total = 0
        top_linked = 0
        for e in master_entries:
            did = e.get("detail_id")
            if not did:
                continue
            for tr in e.get("top_rikishi") or []:
                nsk_id = matcher(tr["shikona"], tr["rank_label"], tr["intai_note"])
                if nsk_id is not None:
                    top_linked += 1
                top_total += 1
                conn.execute(
                    """
                    INSERT INTO kimarite_top_rikishi (
                        detail_id, sort_order, rank_label, shikona, intai_note, win_count, linked_nsk_id
                    ) VALUES (?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        did,
                        tr["sort_order"],
                        tr["rank_label"],
                        tr["shikona"],
                        tr["intai_note"],
                        tr["win_count"],
                        nsk_id,
                    ),
                )

        # Upsert rare winner bout rows (never wipe existing table if nothing was parsed)
        if any(e.get("rare_winners") for e in master_entries):
            conn.execute("DELETE FROM kimarite_rare_winners")
        rare_total = 0
        rare_linked = 0
        for e in master_entries:
            did = e.get("detail_id")
            if not did:
                continue
            for rw in e.get("rare_winners") or []:
                nsk_id = matcher(
                    rw["current_shikona"] or rw["shikona_at_bout"],
                    rw["current_rank"] or rw["rank_at_bout"] or "",
                    rw["intai_note"],
                )
                if nsk_id is None and rw["shikona_at_bout"]:
                    nsk_id = matcher(rw["shikona_at_bout"], rw["rank_at_bout"] or "", rw["intai_note"])
                if nsk_id is not None:
                    rare_linked += 1
                rare_total += 1
                conn.execute(
                    """
                    INSERT INTO kimarite_rare_winners (
                        detail_id, sort_order, bout_date_raw, basho_id, day,
                        rank_at_bout, shikona_at_bout, current_rank, current_shikona,
                        intai_note, linked_nsk_id
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        did,
                        rw["sort_order"],
                        rw["bout_date_raw"],
                        rw["basho_id"],
                        rw["day"],
                        rw["rank_at_bout"],
                        rw["shikona_at_bout"],
                        rw["current_rank"],
                        rw["current_shikona"],
                        rw["intai_note"],
                        nsk_id,
                    ),
                )

        set_meta(conn, "phase4_kimarite_completed_at", ts)
        set_meta(conn, "phase4_kimarite_count", str(len(master_entries)))

    conn.close()
    print(
        f"Done! Kimarite={len(master_entries)}, top_rikishi={top_total} (linked={top_linked}), "
        f"rare_winners={rare_total} (linked={rare_linked}), client_stats={client.stats}"
    )


if __name__ == "__main__":
    main()
