"""Runtime configuration, read from environment variables.

SSBN_ENV controls safety gates:
  - "development" / "test": synthetic data seeding and dev tokens are allowed.
  - "production": both are refused, and a real JWT secret is mandatory.
"""
from __future__ import annotations

import os
from dataclasses import dataclass
from functools import lru_cache

_DEV_SECRET = "dev-only-insecure-secret-change-me"


@dataclass(frozen=True)
class Settings:
    env: str
    database_url: str
    jwt_secret: str
    jwt_issuer: str
    token_ttl_minutes: int

    @property
    def is_production(self) -> bool:
        return self.env == "production"


@lru_cache
def get_settings() -> Settings:
    s = Settings(
        env=os.getenv("SSBN_ENV", "development"),
        database_url=os.getenv("SSBN_DATABASE_URL", "sqlite:///./ssbn_dev.db"),
        jwt_secret=os.getenv("SSBN_JWT_SECRET", _DEV_SECRET),
        jwt_issuer=os.getenv("SSBN_JWT_ISSUER", "ssbn-core"),
        token_ttl_minutes=int(os.getenv("SSBN_TOKEN_TTL_MINUTES", "60")),
    )
    if s.is_production and s.jwt_secret == _DEV_SECRET:
        raise RuntimeError("SSBN_JWT_SECRET must be set in production")
    if s.is_production and s.database_url.startswith("sqlite"):
        raise RuntimeError("SQLite is not permitted in production; use PostgreSQL")
    return s
