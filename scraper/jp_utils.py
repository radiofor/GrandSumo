"""Japanese era date, basho name, and text normalization utilities."""
from __future__ import annotations

import html
import re
import unicodedata
from typing import Optional, Tuple

ERA_OFFSETS = {
    # Edo period eras (relevant for historical Yokozuna 1..15)
    "慶長": 1595, "元和": 1614, "寛永": 1623, "正保": 1643, "慶安": 1647,
    "承応": 1651, "明暦": 1654, "万治": 1657, "寛文": 1660, "延宝": 1672,
    "天和": 1680, "貞享": 1683, "元禄": 1687, "宝永": 1703, "正徳": 1710,
    "享保": 1715, "元文": 1735, "寛保": 1740, "延享": 1743, "寛延": 1747,
    "宝暦": 1750, "明和": 1763, "安永": 1771, "天明": 1780, "寛政": 1788,
    "享和": 1800, "文化": 1803, "文政": 1817, "天保": 1829, "弘化": 1843,
    "嘉永": 1847, "安政": 1853, "万延": 1859, "文久": 1860, "元治": 1863,
    "慶応": 1864,
    # Modern eras
    "明治": 1867,
    "大正": 1911,
    "昭和": 1925,
    "平成": 1988,
    "令和": 2018,
}

_ERA_PATTERN = "|".join(ERA_OFFSETS.keys())

KANJI_DIGITS = {
    "〇": 0, "零": 0,
    "一": 1, "二": 2, "三": 3, "四": 4,
    "五": 5, "六": 6, "七": 7, "八": 8, "九": 9,
}


def clean_text(raw: str) -> str:
    """Decode HTML entities, NFC-normalize (fixes NFD dakuten), and collapse whitespace."""
    if not raw:
        return ""
    s = html.unescape(raw)
    s = unicodedata.normalize("NFC", s)
    s = s.replace("\u3000", " ").replace("\xa0", " ").replace("\u2003", " ")
    s = re.sub(r"\s+", " ", s).strip()
    return s


def strip_tags(html_frag: str) -> str:
    if not html_frag:
        return ""
    s = re.sub(r"<br\s*/?>", "\n", html_frag, flags=re.I)
    s = re.sub(r"<[^>]+>", " ", s)
    return clean_text(s)


def kanji_to_int(text: str) -> Optional[int]:
    """Convert Japanese kanji or Arabic/full-width numeral (1..99) to int. Handles '元' -> 1."""
    s = clean_text(text).translate(str.maketrans("０１２３４５６７８９", "0123456789"))
    if not s:
        return None
    if s == "元":
        return 1
    if s.isdigit():
        return int(s)
    # Handle kanji 1..99 (e.g., 二十三, 十, 十一, 六十三)
    total = 0
    if "十" in s:
        parts = s.split("十", 1)
        tens = KANJI_DIGITS.get(parts[0], 1) if parts[0] else 1
        ones = KANJI_DIGITS.get(parts[1], 0) if parts[1] else 0
        total = tens * 10 + ones
        return total
    if len(s) == 1 and s in KANJI_DIGITS:
        return KANJI_DIGITS[s]
    # Positional kanji digits (e.g. 二〇二六)
    if all(ch in KANJI_DIGITS for ch in s):
        val = 0
        for ch in s:
            val = val * 10 + KANJI_DIGITS[ch]
        return val
    return None


def parse_jp_date(raw: str) -> Optional[str]:
    """Parse Japanese era date like '平成3年11月29日（35歳）' -> '1991-11-29'."""
    s = clean_text(raw)
    if not s:
        return None
    # Strip trailing parenthetical age or '生'
    m = re.search(rf"({_ERA_PATTERN})\s*([元0-9〇零一二三四五六七八九十]+)\s*年\s*([0-9〇零一二三四五六七八九十]+)\s*月\s*([0-9〇零一二三四五六七八九十]+)\s*日", s)
    if m:
        era, yr_s, mo_s, dy_s = m.groups()
        yr = kanji_to_int(yr_s)
        mo = kanji_to_int(mo_s)
        dy = kanji_to_int(dy_s)
        if yr and mo and dy:
            return f"{ERA_OFFSETS[era] + yr:04d}-{mo:02d}-{dy:02d}"
    # Western YYYY年M月D日 fallback
    m2 = re.search(r"(\d{4})\s*年\s*(\d{1,2})\s*月\s*(\d{1,2})\s*日", s)
    if m2:
        return f"{int(m2.group(1)):04d}-{int(m2.group(2)):02d}-{int(m2.group(3)):02d}"
    # Partial Edo/historical dates: era + year + month -> YYYY-MM
    m3 = re.search(rf"({_ERA_PATTERN})\s*([元0-9〇零一二三四五六七八九十]+)\s*年\s*([0-9〇零一二三四五六七八九十]+)\s*月", s)
    if m3:
        era, yr_s, mo_s = m3.groups()
        yr, mo = kanji_to_int(yr_s), kanji_to_int(mo_s)
        if yr and mo:
            return f"{ERA_OFFSETS[era] + yr:04d}-{mo:02d}"
    # Partial Edo/historical dates: era + year only -> YYYY
    m4 = re.search(rf"({_ERA_PATTERN})\s*([元0-9〇零一二三四五六七八九十]+)\s*年", s)
    if m4:
        era, yr_s = m4.groups()
        yr = kanji_to_int(yr_s)
        if yr:
            return f"{ERA_OFFSETS[era] + yr:04d}"
    return None


def parse_jp_year_month(raw: str) -> Optional[str]:
    """Parse '平成27年4月' or '令和９年１月場所' -> '2015-04' / '2027-01'."""
    s = clean_text(raw).translate(str.maketrans("０１２３４５６７８９", "0123456789"))
    if not s:
        return None
    m = re.search(rf"({_ERA_PATTERN})\s*([元0-9〇零一二三四五六七八九十]+)\s*年\s*([0-9〇零一二三四五六七八九十]+)\s*月", s)
    if m:
        era, yr_s, mo_s = m.groups()
        yr = kanji_to_int(yr_s)
        mo = kanji_to_int(mo_s)
        if yr and mo:
            return f"{ERA_OFFSETS[era] + yr:04d}-{mo:02d}"
    m2 = re.search(r"(\d{4})\s*年\s*(\d{1,2})\s*月", s)
    if m2:
        return f"{int(m2.group(1)):04d}-{int(m2.group(2)):02d}"
    return None


def parse_jp_basho(raw: str) -> Optional[str]:
    """Parse '平成二十三年五月技量審査場所' or '令和七年一月場所' -> '201105' / '202501'."""
    ym = parse_jp_year_month(raw)
    if ym:
        return ym.replace("-", "")
    return None


def parse_career_record(raw: str) -> Tuple[Optional[int], Optional[int], Optional[int], Optional[int]]:
    """Parse '523勝275敗231休（82場所）' or '678勝720敗' -> (wins, losses, absences, basho_count)."""
    s = clean_text(raw)
    if not s:
        return None, None, None, None
    w = re.search(r"(\d+)\s*勝", s)
    l = re.search(r"(\d+)\s*敗", s)
    a = re.search(r"(\d+)\s*休", s)
    b = re.search(r"(\d+)\s*場所", s)
    wins = int(w.group(1)) if w else None
    losses = int(l.group(1)) if l else None
    absences = int(a.group(1)) if a else (0 if (w or l) else None)
    basho = int(b.group(1)) if b else None
    return wins, losses, absences, basho


def parse_float_measure(raw: str) -> Optional[float]:
    """Parse '192.0cm' or '176.0kg' -> 192.0."""
    m = re.search(r"(\d+(?:\.\d+)?)", clean_text(raw))
    return float(m.group(1)) if m else None


def split_name_and_kana(raw: str) -> Tuple[str, str]:
    """Split '伊勢ヶ濱 春雄（いせがはま）' or '照ノ富士 春雄 (てるのふじ はるお)' -> (name, kana)."""
    s = clean_text(raw)
    m = re.match(r"^(.*?)\s*[（(]([^）)]+)[）)]\s*$", s)
    if m:
        return clean_text(m.group(1)), clean_text(m.group(2))
    return s, ""


# Common Japanese kanji variant normalization for search indexing
VARIANT_MAP = str.maketrans({
    "髙": "高",
    "﨑": "崎",
    "濱": "浜",
    "邊": "辺",
    "邉": "辺",
    "櫻": "桜",
    "龍": "竜",
    "鵬": "鵬",
    "澤": "沢",
    "齋": "斎",
    "齊": "斉",
    "廣": "広",
    "國": "国",
    "嶋": "島",
    "嶌": "島",
    "萬": "万",
    "冨": "富",
    "惠": "恵",
    "眞": "真",
    "德": "徳",
    "榮": "栄",
    "劍": "剣",
    "壽": "寿",
    "藝": "芸",
    "關": "関",
    "鐵": "鉄",
    "彌": "弥",
    "祐": "祐",
    "凜": "凛",
    "ヶ": "ケ",
})


def normalize_search_text(text: str) -> str:
    """Create a normalized variant-free, space-stripped search key for kanji lookup."""
    s = clean_text(text)
    if not s:
        return ""
    return re.sub(r"\s+", "", s).translate(VARIANT_MAP)

