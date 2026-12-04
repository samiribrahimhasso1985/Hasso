from __future__ import annotations

import os
from contextlib import asynccontextmanager

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import JSONResponse
from pydantic import ValidationError

from . import __version__
from .config import get_settings
from .db import init_db
from .i18n import SSBNError, localize
from .routers import admin, citizen, credentialing, directory, fhir, patients, records, safety_center


@asynccontextmanager
async def lifespan(_: FastAPI):
    init_db()
    yield


app = FastAPI(
    title="SSBN Core Platform",
    version=__version__,
    description="National identity & registration, electronic health record, professional portals, access control and audit.",
    lifespan=lifespan,
)


# The desktop and mobile apps call the API from their own origins (file://,
# http://localhost). Tokens travel in headers, not cookies.
_origins = [o.strip() for o in os.getenv("SSBN_CORS_ORIGINS", "*").split(",") if o.strip()]
app.add_middleware(CORSMiddleware, allow_origins=_origins, allow_methods=["*"],
                   allow_headers=["*"], allow_credentials=False)


@app.exception_handler(SSBNError)
async def _ssbn_error(request: Request, exc: SSBNError):
    return JSONResponse(status_code=exc.status_code, content={"error": localize(request, exc.detail)})


@app.exception_handler(ValidationError)
@app.exception_handler(RequestValidationError)
async def _validation_error(request: Request, exc):
    detail = localize(request, {"code": "invalid_input"})
    detail["fields"] = [{"loc": list(e.get("loc", [])), "msg": e.get("msg")} for e in exc.errors()]
    return JSONResponse(status_code=422, content={"error": detail})


@app.get("/health", tags=["system"])
def health():
    s = get_settings()
    return {"status": "ok", "version": __version__, "env": s.env,
            "synthetic_data_only": not s.is_production}


app.include_router(admin.router)
app.include_router(patients.router)
app.include_router(records.router)
app.include_router(citizen.router)
app.include_router(safety_center.router)
app.include_router(credentialing.router)
app.include_router(directory.router)
app.include_router(fhir.router)
