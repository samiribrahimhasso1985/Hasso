"""Interfaces to external national systems.

SSBN does not own the civil registry or the health-insurance authority.
Verification against them needs a technical and legal agreement with the
Iraqi body that runs each one. Until then every integration has:
  * an interface (the Protocol below) that the rest of SSBN calls, and
  * a synthetic implementation for development and testing.
In production, an integration with no agreed implementation refuses to work
instead of pretending to verify anything.
"""
from __future__ import annotations

import re
import secrets
from dataclasses import dataclass
from datetime import date
from typing import Protocol

from .config import get_settings
from .i18n import SSBNError


@dataclass(frozen=True)
class CivilVerification:
    verified: bool
    reference: str | None = None   # registry transaction reference
    reason: str | None = None      # why verification failed


class CivilRegistry(Protocol):
    def verify(self, civil_id: str, name_ar: str, birth_date: date | None) -> CivilVerification: ...


class InsuranceIssuer(Protocol):
    name: str

    def new_card_number(self) -> str: ...


class SyntheticCivilRegistry:
    """Accepts only synthetic civil IDs: 'SYN' followed by 10 digits. A real
    ID number is rejected, so real identities cannot enter a test system by
    accident. 'SYN0000000000' simulates "not found in the registry"."""
    PATTERN = re.compile(r"^SYN\d{10}$")

    def verify(self, civil_id: str, name_ar: str, birth_date: date | None) -> CivilVerification:
        if not self.PATTERN.match(civil_id):
            return CivilVerification(False, reason="synthetic_registry_accepts_SYN_ids_only")
        if civil_id == "SYN0000000000":
            return CivilVerification(False, reason="not_found")
        return CivilVerification(True, reference=f"SYN-CR-{secrets.token_hex(4)}")


class SyntheticInsuranceIssuer:
    name = "SSBN synthetic insurance issuer"

    def new_card_number(self) -> str:
        return "SYN-HI-" + "".join(str(secrets.randbelow(10)) for _ in range(10))


class CredentialRegistry(Protocol):
    """Issuer registries: medical and health syndicates (licences), universities
    and the Ministry of Higher Education (degrees), the Ministry of Health
    (official letters, specialty boards)."""
    def verify(self, kind: str, reference: str, issuer: str) -> CivilVerification: ...


class SyntheticCredentialRegistry:
    """Accepts only synthetic references ("SYN-..."). References containing
    "FAKE" simulate a document the issuer does not recognise."""

    def verify(self, kind: str, reference: str, issuer: str) -> CivilVerification:
        if not reference.startswith("SYN-"):
            return CivilVerification(False, reason="synthetic_registry_accepts_SYN_references_only")
        if "FAKE" in reference:
            return CivilVerification(False, reason="not_found_at_issuer")
        return CivilVerification(True, reference=f"SYN-REG-{secrets.token_hex(4)}")


class _NotConfigured:
    name = "not configured"

    def verify(self, *_a, **_k):
        raise SSBNError(503, "integration_not_available")

    def new_card_number(self):
        raise SSBNError(503, "integration_not_available")


def civil_registry() -> CivilRegistry:
    return _NotConfigured() if get_settings().is_production else SyntheticCivilRegistry()


def insurance_issuer() -> InsuranceIssuer:
    return _NotConfigured() if get_settings().is_production else SyntheticInsuranceIssuer()


def credential_registry() -> CredentialRegistry:
    return _NotConfigured() if get_settings().is_production else SyntheticCredentialRegistry()
