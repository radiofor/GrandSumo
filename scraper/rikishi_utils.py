"""Shared utilities for 3-source rikishi identity resolution, rank value computation,
and SumoDB parsing helpers.
"""
from __future__ import annotations

import re
import sqlite3
from typing import Dict, Optional, Tuple

from jp_utils import clean_text, kanji_to_int, normalize_search_text, parse_jp_date

DIVISION_NAME_TO_CODE = {
    "幕内": 1,
    "十両": 2,
    "幕下": 3,
    "三段目": 4,
    "序二段": 5,
    "序ノ口": 6,
    "前相撲": 7,
    "番付外": 8,
}
DIVISION_CODE_TO_NAME = {v: k for k, v in DIVISION_NAME_TO_CODE.items()}

HOSHI_GIF_MAP = {
    "hoshi_shiro.gif": "○",
    "hoshi_kuro.gif": "●",
    "hoshi_fusensho.gif": "□",
    "hoshi_fusenpai.gif": "■",
    "hoshi_yasumi.gif": "休",
    "hoshi_hikiwake.gif": "△",
    "hoshi_azukari.gif": "預",
    "hoshi_mu.gif": "無",
    "hoshi_itamiwake.gif": "痛",
    "hoshi_hansokugachi.gif": "反○",
    "hoshi_hansokumake.gif": "反●",
}


def decode_hoshi_html(td_html: str) -> str:
    """Decode SumoDB <td class='hoshi'> containing img/hoshi_*.gif into compact string."""
    imgs = re.findall(r"img/(hoshi_[^\"' >]+\.gif)", td_html, re.I)
    if not imgs:
        return ""
    out = []
    for im in imgs:
        key = im.lower()
        out.append(HOSHI_GIF_MAP.get(key, "?"))
    return "".join(out)


def parse_height_weight_jp(text: str) -> Tuple[Optional[float], Optional[float]]:
    """Parse '192センチ 191キロ' or '185.3センチ 158キロ' -> (192.0, 191.0)."""
    s = clean_text(text)
    if not s:
        return None, None
    hm = re.search(r"(\d+(?:\.\d+)?)\s*(?:センチ|cm)", s)
    wm = re.search(r"(\d+(?:\.\d+)?)\s*(?:キロ|kg)", s)
    return (float(hm.group(1)) if hm else None), (float(wm.group(1)) if wm else None)


def parse_sumodb_tooltip(title: str) -> Dict[str, Optional[str]]:
    """Parse SumoDB <a title='kana、heya、shusshin、bd、debut、intai、hw、highest'>."""
    res: Dict[str, Optional[str]] = {
        "kana": None,
        "heya": None,
        "shusshin": None,
        "birth_date_raw": None,
        "birth_date": None,
        "debut_basho": None,
        "intai_basho": None,
        "height_cm": None,
        "weight_kg": None,
        "highest_rank": None,
    }
    if not title:
        return res
    parts = [clean_text(p) for p in title.split("、")]
    if len(parts) >= 1 and parts[0]:
        res["kana"] = parts[0]
    if len(parts) >= 2 and parts[1]:
        res["heya"] = parts[1]
    if len(parts) >= 3 and parts[2]:
        res["shusshin"] = parts[2]
    if len(parts) >= 4 and parts[3]:
        res["birth_date_raw"] = parts[3]
        res["birth_date"] = parse_jp_date(parts[3])
    if len(parts) >= 5 and parts[4]:
        m = re.match(r"(\d{4})\.(\d{2})", parts[4])
        if m:
            res["debut_basho"] = f"{m.group(1)}{m.group(2)}"
    if len(parts) >= 6 and parts[5]:
        m = re.match(r"(\d{4})\.(\d{2})", parts[5])
        if m:
            res["intai_basho"] = f"{m.group(1)}{m.group(2)}"
    if len(parts) == 8:
        h, w = parse_height_weight_jp(parts[6])
        res["height_cm"] = h  # type: ignore
        res["weight_kg"] = w  # type: ignore
        if parts[7]:
            res["highest_rank"] = parts[7]
    elif len(parts) == 7:
        if "センチ" in parts[6] or "キロ" in parts[6]:
            h, w = parse_height_weight_jp(parts[6])
            res["height_cm"] = h  # type: ignore
            res["weight_kg"] = w  # type: ignore
        elif parts[6]:
            res["highest_rank"] = parts[6]
    elif len(parts) > 8:
        # Rare case where shusshin itself contains 、
        h, w = parse_height_weight_jp(parts[-2])
        res["height_cm"] = h  # type: ignore
        res["weight_kg"] = w  # type: ignore
        res["highest_rank"] = parts[-1] or None
    return res


def compute_rank_value(division_code: int, rank_text: str, fallback_num: int = 1) -> int:
    """Quantify a rank into sortable integer matching sumo-api convention:
    100+n=Yokozuna, 200+n=Ozeki, 300+n=Sekiwake, 400+n=Komusubi, 500+n=Maegashira,
    600+n=Juryo, 700+n=Makushita, 800+n=Sandanme, 900+n=Jonidan, 1000+n=Jonokuchi,
    1100=Maezumo, 1200=Banzukegai.
    """
    s = clean_text(rank_text)
    if division_code == 7 or "前相" in s:
        return 1100
    if division_code == 8 or s == "外" or "番付外" in s:
        return 1200

    # Extract number (Arabic or Kanji, 筆頭=1)
    num = None
    if "筆頭" in s:
        num = 1
    else:
        m_num = re.search(r"(\d+)", s)
        if m_num:
            num = int(m_num.group(1))
        else:
            m_k = re.search(r"([一二三四五六七八九十百]+)枚目", s)
            if m_k:
                num = kanji_to_int(m_k.group(1))
    if num is None or num <= 0:
        num = max(1, fallback_num)

    if "横綱" in s or "横" in s:
        return 100 + min(num, 99)
    if "大関" in s or "大" in s and division_code == 1:
        return 200 + min(num, 99)
    if "関脇" in s or ("関" in s and division_code == 1):
        return 300 + min(num, 99)
    if "小結" in s or ("小" in s and division_code == 1):
        return 400 + min(num, 99)
    if division_code == 1 or "前" in s:
        return 500 + min(num, 99)
    if division_code == 2 or "十" in s:
        return 600 + min(num, 99)
    if division_code == 3 or "下" in s:
        return 700 + min(num, 299)
    if division_code == 4 or "三" in s:
        return 800 + min(num, 299)
    if division_code == 5 or "二" in s:
        return 900 + min(num, 299)
    if division_code == 6 or "口" in s:
        return 1000 + min(num, 299)
    return 1200


def expand_sumodb_rank_name(rank_short: str, side: str, division_code: int) -> Tuple[str, str]:
    """Convert SumoDB short rank ('横綱', '前1', '十14', '下60', '前相', '外') -> (rank_name, full_rank_name)."""
    s = clean_text(rank_short)
    side_jp = "東" if side == "east" else ("西" if side == "west" else "")
    if division_code == 7 or "前相" in s:
        return "前相撲", "前相撲"
    if division_code == 8 or s == "外" or "番付外" in s:
        return "番付外", "番付外"

    # Strip leading 東/西 if present
    if s.startswith("東") or s.startswith("西"):
        s = s[1:]

    m_maeg = re.match(r"^前(\d+)(.*)$", s)
    if m_maeg:
        n = int(m_maeg.group(1))
        suf = m_maeg.group(2)
        rn = ("前頭筆頭" if n == 1 else f"前頭{n}枚目") + suf
        return rn, f"{side_jp}{rn}"
    m_div = re.match(r"^(十|下|三|二|口)(\d+)(.*)$", s)
    if m_div:
        prefix_map = {"十": "十両", "下": "幕下", "三": "三段目", "二": "序二段", "口": "序ノ口"}
        p = prefix_map[m_div.group(1)]
        n = int(m_div.group(2))
        suf = m_div.group(3)
        rn = (f"{p}筆頭" if n == 1 else f"{p}{n}枚目") + suf
        return rn, f"{side_jp}{rn}"

    # Sanyaku / Yokozuna / Ozeki (possibly with trailing digits like 横綱2)
    rn = re.sub(r"1$", "", s)
    return rn, f"{side_jp}{rn}"


def merge_rikishi_rows(conn: sqlite3.Connection, keep_id: int, drop_id: int) -> None:
    """Losslessly merge drop_id into keep_id, repointing all FK tables and deleting drop_id."""
    if keep_id == drop_id:
        return
    keep = conn.execute("SELECT * FROM rikishi WHERE id = ?", (keep_id,)).fetchone()
    drop = conn.execute("SELECT * FROM rikishi WHERE id = ?", (drop_id,)).fetchone()
    if not keep or not drop:
        return

    # 1. Clear unique IDs on drop_id first so keep_id can inherit them without UNIQUE conflict
    drop_nsk = drop["nsk_id"]
    drop_api = drop["sumo_api_id"]
    drop_sdb = drop["sumodb_id"]
    conn.execute(
        "UPDATE rikishi SET nsk_id = NULL, sumo_api_id = NULL, sumodb_id = NULL WHERE id = ?",
        (drop_id,),
    )

    # 2. Fill any NULL columns on keep_id from drop_id (never overwriting official non-null data)
    merge_cols = [
        "nsk_id", "sumo_api_id", "sumodb_id", "official_profile_url",
        "shikona_kana", "shikona_en", "current_rank", "current_rank_en",
        "real_name", "real_name_sumodb", "shikona_history", "shikona_history_sumodb",
        "toshiyori_history", "university", "heya_id", "heya_name", "heya_url", "heya_en",
        "birth_date_raw", "birth_date", "shusshin", "shusshin_en",
        "height_cm", "weight_kg", "tokuiwaza",
        "debut_raw", "debut_basho", "shin_juryo_raw", "shin_juryo_basho",
        "shin_nyumaku_raw", "shin_nyumaku_basho", "shin_sanyaku_raw", "shin_sanyaku_basho",
        "ozeki_promo_raw", "ozeki_promo_basho", "yokozuna_promo_raw", "yokozuna_promo_basho",
        "highest_rank", "highest_rank_sumodb", "highest_rank_basho",
        "intai_raw", "intai_basho",
        "photo_url", "photo_local_path", "thumb_url", "thumb_local_path",
        "sumodb_photo_url", "sumodb_photo_local_path", "tegata_url", "tegata_local_path",
        "career_record_raw", "career_wins", "career_losses", "career_absences", "career_basho_count",
        "makuuchi_record_raw", "makuuchi_wins", "makuuchi_losses", "makuuchi_absences", "makuuchi_basho_count",
        "yusho_makuuchi", "yusho_juryo", "yusho_makushita", "yusho_sandanme", "yusho_jonidan", "yusho_jonokuchi",
        "jun_yusho_makuuchi", "shukun_count", "kanto_count", "gino_count", "kinboshi_count",
        "sumodb_career_breakdown_json", "sumodb_extra_fields_json",
    ]
    updates = {}
    for col in merge_cols:
        val_drop = drop_nsk if col == "nsk_id" else (drop_api if col == "sumo_api_id" else (drop_sdb if col == "sumodb_id" else drop[col]))
        if keep[col] is None and val_drop is not None:
            updates[col] = val_drop
    if keep["data_source"] != "merged_all":
        updates["data_source"] = "merged_all"
    if updates:
        set_clause = ", ".join(f"{k} = ?" for k in updates.keys())
        conn.execute(f"UPDATE rikishi SET {set_clause} WHERE id = ?", (*updates.values(), keep_id))

    # 3. Repoint child tables (resolving PK collisions cleanly)
    conn.execute(
        """
        INSERT OR IGNORE INTO rikishi_measurements (rikishi_id, basho_id, height_cm, weight_kg, data_source)
        SELECT ?, basho_id, height_cm, weight_kg, data_source FROM rikishi_measurements WHERE rikishi_id = ?
        """,
        (keep_id, drop_id),
    )
    conn.execute("DELETE FROM rikishi_measurements WHERE rikishi_id = ?", (drop_id,))

    conn.execute(
        """
        INSERT OR IGNORE INTO rikishi_shikona_history (
            rikishi_id, basho_id, shikona_jp, shikona_kana, shikona_en, old_shikona_jp, data_source
        )
        SELECT ?, basho_id, shikona_jp, shikona_kana, shikona_en, old_shikona_jp, data_source
        FROM rikishi_shikona_history WHERE rikishi_id = ?
        """,
        (keep_id, drop_id),
    )
    conn.execute("DELETE FROM rikishi_shikona_history WHERE rikishi_id = ?", (drop_id,))

    # Banzuke: move non-colliding bashos, drop collisions (keep_id already has official row)
    conn.execute(
        """
        UPDATE OR IGNORE banzuke SET rikishi_id = ? WHERE rikishi_id = ?
        """,
        (keep_id, drop_id),
    )
    conn.execute("DELETE FROM banzuke WHERE rikishi_id = ?", (drop_id,))

    # Torikumi & other reference tables
    conn.execute("UPDATE torikumi SET east_rikishi_id = ? WHERE east_rikishi_id = ?", (keep_id, drop_id))
    conn.execute("UPDATE torikumi SET west_rikishi_id = ? WHERE west_rikishi_id = ?", (keep_id, drop_id))
    conn.execute("UPDATE torikumi SET winner_rikishi_id = ? WHERE winner_rikishi_id = ?", (keep_id, drop_id))
    conn.execute("UPDATE basho_kaimei SET rikishi_id = ? WHERE rikishi_id = ?", (keep_id, drop_id))
    conn.execute("UPDATE basho_shindeshi SET rikishi_id = ? WHERE rikishi_id = ?", (keep_id, drop_id))
    conn.execute("UPDATE basho_intai SET rikishi_id = ? WHERE rikishi_id = ?", (keep_id, drop_id))
    conn.execute("UPDATE all_time_yusho SET rikishi_id = ? WHERE rikishi_id = ?", (keep_id, drop_id))
    conn.execute("UPDATE all_time_sansho SET rikishi_id = ? WHERE rikishi_id = ?", (keep_id, drop_id))
    conn.execute("UPDATE rekidai_yokozuna_ozeki SET linked_rikishi_id = ? WHERE linked_rikishi_id = ?", (keep_id, drop_id))

    # 4. Delete drop_id
    conn.execute("DELETE FROM rikishi WHERE id = ?", (drop_id,))
