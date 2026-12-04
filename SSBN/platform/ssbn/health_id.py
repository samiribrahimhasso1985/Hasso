"""National Health Number (NHN).

Format: 12 digits, displayed as XXXX-XXXX-XXXX. The last digit is a Luhn check
digit, so typing errors at reception are caught before a lookup.

The leading digit 9 is reserved for synthetic and test identities. A real
identity is never issued with it, so test data cannot be mistaken for, or
collide with, a real citizen's record.

The relation between the NHN and the national unified ID card is a governance
decision still open (see blueprint review); the NHN is deliberately an
independent number that can later be linked to it.
"""
from __future__ import annotations

import re
import secrets

SYNTHETIC_PREFIX = "9"
_FORMAT = re.compile(r"^\d{4}-?\d{4}-?\d{4}$")


def luhn_check_digit(digits: str) -> str:
    total = 0
    for i, ch in enumerate(reversed(digits)):
        d = int(ch)
        if i % 2 == 0:  # positions that get doubled once the check digit is appended
            d *= 2
            if d > 9:
                d -= 9
        total += d
    return str((10 - total % 10) % 10)


def normalize(value: str) -> str:
    return value.replace("-", "").replace(" ", "")


def format_nhn(digits: str) -> str:
    return f"{digits[0:4]}-{digits[4:8]}-{digits[8:12]}"


def is_valid(value: str) -> bool:
    if not _FORMAT.match(value.strip()):
        return False
    d = normalize(value.strip())
    return luhn_check_digit(d[:-1]) == d[-1]


def is_synthetic(value: str) -> bool:
    return normalize(value).startswith(SYNTHETIC_PREFIX)


def generate(synthetic: bool, rng=None) -> str:
    """rng: optional random.Random for reproducible synthetic data. Real
    numbers always use the cryptographic generator, so they are not guessable."""
    below = rng.randrange if (rng is not None and synthetic) else secrets.randbelow
    first = SYNTHETIC_PREFIX if synthetic else str(1 + below(8))
    body = first + "".join(str(below(10)) for _ in range(10))
    return format_nhn(body + luhn_check_digit(body))
