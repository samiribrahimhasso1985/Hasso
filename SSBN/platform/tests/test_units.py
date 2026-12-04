import random

import pytest

from ssbn import health_id
from ssbn.i18n import pick_language
from ssbn.text import normalize_name


def test_luhn_known_value():
    # 7992739871 -> check digit 3 is the textbook Luhn example.
    assert health_id.luhn_check_digit("7992739871") == "3"


def test_generated_ids_are_valid_and_marked():
    for _ in range(200):
        s = health_id.generate(synthetic=True)
        assert health_id.is_valid(s) and health_id.is_synthetic(s)
        real = health_id.generate(synthetic=False)
        assert health_id.is_valid(real) and not health_id.is_synthetic(real)


def test_single_typo_is_detected():
    hid = health_id.normalize(health_id.generate(synthetic=True))
    for pos in range(12):
        d = int(hid[pos])
        typo = hid[:pos] + str((d + 1) % 10) + hid[pos + 1:]
        assert not health_id.is_valid(typo)


def test_seeded_generation_is_reproducible():
    a = [health_id.generate(True, random.Random(1)) for _ in range(3)]
    b = [health_id.generate(True, random.Random(1)) for _ in range(3)]
    assert a == b


@pytest.mark.parametrize("bad", ["", "1234", "1234-5678-90ab", "123456789012345"])
def test_malformed_ids_rejected(bad):
    assert not health_id.is_valid(bad)


@pytest.mark.parametrize("a,b", [
    ("أحمد علي", "احمد على"),
    ("فاطمة", "فاطمه"),
    ("مُحَمَّد", "محمد"),
    ("  زينب   حسين ", "زينب حسين"),
])
def test_arabic_name_variants_match(a, b):
    assert normalize_name(a) == normalize_name(b)


def test_language_negotiation():
    assert pick_language(None) == "ar"
    assert pick_language("en-US,en;q=0.9") == "en"
    assert pick_language("ku") == "ckb"
    assert pick_language("fr") == "ar"
