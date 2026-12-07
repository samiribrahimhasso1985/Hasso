"""A tiny obs-websocket v5 server for tests: real handshake + auth, scripted replies."""
from __future__ import annotations

import base64
import json
import threading

from websockets.sync.server import serve

from app.obs_client import make_auth

SALT = "c2FsdA=="
CHALLENGE = "Y2hhbGxlbmdl"


class FakeOBS:
    def __init__(self, password: str = "obs-pass", scenes=("CAM 1", "CAM 2", "CAM 3", "CAM 4")):
        self.password = password
        self.scenes = list(scenes)
        self.program = scenes[0]
        self.preview = scenes[1]
        self.studio_mode = False
        self.transition = "Fade"
        self.streaming = False
        self.recording = False
        self.requests: list[tuple[str, dict]] = []
        self._server = serve(self._handler, "127.0.0.1", 0)
        self.port = self._server.socket.getsockname()[1]
        self._thread = threading.Thread(target=self._server.serve_forever, daemon=True)
        self._thread.start()

    def stop(self):
        self._server.shutdown()

    def _handler(self, ws):
        hello = {"obsWebSocketVersion": "5.5.0", "rpcVersion": 1}
        if self.password:
            hello["authentication"] = {"salt": SALT, "challenge": CHALLENGE}
        ws.send(json.dumps({"op": 0, "d": hello}))
        ident = json.loads(ws.recv())
        if self.password and ident["d"].get("authentication") != make_auth(self.password, SALT, CHALLENGE):
            ws.close(4009, "Authentication failed")
            return
        ws.send(json.dumps({"op": 2, "d": {"negotiatedRpcVersion": 1}}))
        for raw in ws:
            msg = json.loads(raw)
            d = msg["d"]
            ok, data, comment = self._handle(d["requestType"], d.get("requestData", {}))
            ws.send(json.dumps({"op": 7, "d": {
                "requestType": d["requestType"], "requestId": d["requestId"],
                "requestStatus": {"result": ok, "code": 100 if ok else 600, "comment": comment},
                **({"responseData": data} if data else {}),
            }}))

    def _handle(self, rtype, data):
        self.requests.append((rtype, data))
        if rtype == "SetStudioModeEnabled":
            self.studio_mode = data["studioModeEnabled"]
        elif rtype == "SetCurrentPreviewScene":
            if not self.studio_mode:
                return False, None, "Studio mode is not enabled."
            if data["sceneName"] not in self.scenes:
                return False, None, f"No source was found by the name of `{data['sceneName']}`."
            self.preview = data["sceneName"]
        elif rtype == "SetCurrentSceneTransition":
            self.transition = data["transitionName"]
        elif rtype == "TriggerStudioModeTransition":
            self.program, self.preview = self.preview, self.program
        elif rtype == "GetCurrentProgramScene":
            return True, {"currentProgramSceneName": self.program}, None
        elif rtype == "GetCurrentPreviewScene":
            if not self.studio_mode:
                return False, None, "Studio mode is not enabled."
            return True, {"currentPreviewSceneName": self.preview}, None
        elif rtype == "GetStreamStatus":
            return True, {"outputActive": self.streaming}, None
        elif rtype == "GetRecordStatus":
            return True, {"outputActive": self.recording}, None
        elif rtype == "StartStream":
            self.streaming = True
        elif rtype == "StopStream":
            self.streaming = False
        elif rtype == "StartRecord":
            self.recording = True
        elif rtype == "StopRecord":
            self.recording = False
            return True, {"outputPath": "C:/Videos/2026-12-07 10-00-00.mkv"}, None
        elif rtype == "GetSourceScreenshot":
            return True, {"imageData": "data:image/jpg;base64," + base64.b64encode(b"jpg").decode()}, None
        return True, None, None
