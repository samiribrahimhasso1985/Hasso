# NBSS — next engineering phase (after 0.4.0)

Done in 0.4.0: token auth, secret masking, persisted config, OBS control (preview/take/cut/fade,
stream, record, live thumbnails), VISCA serial + UVC PTZ drivers, Arabic tablet app, 25 tests.

1. Field test on the real studio: `flutter run` on the tablet, OBS scenes, `ptz_probe.py` per camera.
   Report every error back; fix before adding features.
2. Camera settings screen in the tablet app (name, OBS scene, PTZ driver, COM port) so /docs is no longer needed.
3. Tally lights: send program/preview state to camera tally LEDs where the model supports it (VISCA tally command).
4. Audio: show OBS audio levels (InputVolumeMeters event) and mute buttons per microphone.
5. Graphics: lower-third titles (name/role) as OBS text sources toggled from the tablet.
6. Stream health: subscribe to OBS stream events, show bitrate/dropped frames, alert on disconnect.
7. AI Director (assist mode first): suggest the next camera from audio level per microphone; operator confirms with TAKE.
8. Consent-aware remote guest workflow (from the 0.3.0 plan): queue, producer preview, accept/reject, mute/hold, recording consent.
9. Windows installer and auto-start service; signed release APK.
