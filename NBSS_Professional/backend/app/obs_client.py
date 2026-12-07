"""Minimal, synchronous obs-websocket v5 client (OBS Studio 28+, default port 4455).

Protocol: Hello (op 0) -> Identify (op 1) -> Identified (op 2), then
Request (op 6) / RequestResponse (op 7). Events (op 5) are not subscribed.
Auth: secret = b64(sha256(password + salt)); auth = b64(sha256(secret + challenge)).
"""
from __future__ import annotations

import base64
import hashlib
import json
import threading
import uuid
from typing import Any

from websockets.sync.client import connect

RPC_VERSION = 1


class OBSError(Exception):
    """OBS is unreachable, refused auth, or rejected a request."""


def make_auth(password: str, salt: str, challenge: str) -> str:
    secret = base64.b64encode(hashlib.sha256((password + salt).encode()).digest()).decode()
    return base64.b64encode(hashlib.sha256((secret + challenge).encode()).digest()).decode()


class OBSClient:
    def __init__(self, host: str, port: int, password: str = "", timeout: float = 3.0):
        self.url = f"ws://{host}:{port}"
        self.password = password
        self.timeout = timeout
        self._ws = None
        self._lock = threading.Lock()

    # -- connection -------------------------------------------------------
    def _connect(self) -> None:
        try:
            ws = connect(self.url, open_timeout=self.timeout, subprotocols=["obswebsocket.json"])
        except Exception as exc:  # network errors vary by platform
            raise OBSError(f"Cannot reach OBS at {self.url}: {exc}") from exc
        try:
            hello = json.loads(ws.recv(timeout=self.timeout))
            if hello.get("op") != 0:
                raise OBSError("Unexpected first message from OBS")
            identify: dict[str, Any] = {"rpcVersion": RPC_VERSION, "eventSubscriptions": 0}
            auth = hello.get("d", {}).get("authentication")
            if auth:
                if not self.password:
                    raise OBSError("OBS requires a WebSocket password; set it in NBSS settings")
                identify["authentication"] = make_auth(self.password, auth["salt"], auth["challenge"])
            ws.send(json.dumps({"op": 1, "d": identify}))
            identified = json.loads(ws.recv(timeout=self.timeout))
            if identified.get("op") != 2:
                raise OBSError("OBS did not accept the connection (wrong password?)")
        except OBSError:
            ws.close()
            raise
        except Exception as exc:
            ws.close()
            raise OBSError(f"OBS handshake failed (wrong password?): {exc}") from exc
        self._ws = ws

    def close(self) -> None:
        with self._lock:
            if self._ws is not None:
                try:
                    self._ws.close()
                finally:
                    self._ws = None

    @property
    def connected(self) -> bool:
        return self._ws is not None

    # -- requests ---------------------------------------------------------
    def _send_once(self, request_type: str, data: dict | None) -> dict:
        if self._ws is None:
            self._connect()
        request_id = str(uuid.uuid4())
        msg = {"op": 6, "d": {"requestType": request_type, "requestId": request_id}}
        if data:
            msg["d"]["requestData"] = data
        self._ws.send(json.dumps(msg))
        while True:
            reply = json.loads(self._ws.recv(timeout=self.timeout))
            if reply.get("op") == 7 and reply["d"].get("requestId") == request_id:
                break
        status = reply["d"].get("requestStatus", {})
        if not status.get("result"):
            raise OBSError(
                f"OBS rejected {request_type}: {status.get('comment') or 'code ' + str(status.get('code'))}"
            )
        return reply["d"].get("responseData") or {}

    def request(self, request_type: str, data: dict | None = None) -> dict:
        with self._lock:
            try:
                return self._send_once(request_type, data)
            except OBSError:
                raise
            except Exception:
                # Connection dropped (OBS restarted, Wi-Fi blip): reconnect once.
                self._ws = None
                try:
                    return self._send_once(request_type, data)
                except OBSError:
                    raise
                except Exception as exc:
                    self._ws = None
                    raise OBSError(f"Lost connection to OBS: {exc}") from exc
