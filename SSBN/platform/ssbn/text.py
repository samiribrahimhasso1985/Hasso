"""Name normalisation for matching and duplicate detection.

The same name is written many ways in Arabic (أحمد / احمد, فاطمة / فاطمه,
علي / على, with or without diacritics). Matching on the raw string would let
the same person be registered twice, so searches and duplicate checks use a
normalised key. The displayed name is always stored unchanged.
"""
from __future__ import annotations

import re
import unicodedata

_DIACRITICS = re.compile(r"[ً-ْٰـ]")  # harakat, superscript alef, tatweel
_MAP = str.maketrans({
    "أ": "ا", "إ": "ا", "آ": "ا", "ٱ": "ا",
    "ى": "ي", "ی": "ي", "ئ": "ي",
    "ة": "ه", "ۀ": "ه", "ە": "ه",
    "ؤ": "و",
    "ک": "ك",
})


def normalize_name(name: str) -> str:
    s = unicodedata.normalize("NFKC", name or "")
    s = _DIACRITICS.sub("", s)
    s = s.translate(_MAP)
    s = s.lower()
    s = re.sub(r"[^\w\s]", " ", s)
    return re.sub(r"\s+", " ", s).strip()
