import 'dart:async';
import 'dart:convert';
import 'dart:typed_data';

import 'package:flutter/foundation.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'api.dart';

class CameraInfo {
  CameraInfo(this.id, this.name, this.ptzDriver);
  final String id;
  final String name;
  final String ptzDriver;
  bool get hasPtz => ptzDriver != 'none';
}

/// Single source of truth for the control surface. Polls the studio every
/// second and refreshes camera thumbnails in sequence (never in parallel, so a
/// slow Wi-Fi link is not flooded).
class StudioController extends ChangeNotifier {
  String host = '192.168.1.100';
  int port = 8765;
  String token = '';
  NbssApi? _api;

  bool connected = false;
  bool obsConnected = false;
  bool obsEnabled = true;
  String? error;
  String program = 'cam1';
  String preview = 'cam2';
  bool streaming = false;
  bool recording = false;
  String directorMode = 'manual';
  List<CameraInfo> cameras = [];
  final Map<String, Uint8List> thumbnails = {};
  String selectedPtzCam = 'cam1';
  int ptzSpeed = 30;
  bool busy = false;
  String? toast;

  Timer? _statusTimer;
  Timer? _thumbTimer;
  bool _thumbRunning = false;

  bool get configured => token.isNotEmpty;

  Future<void> load() async {
    final p = await SharedPreferences.getInstance();
    host = p.getString('host') ?? host;
    port = p.getInt('port') ?? port;
    token = p.getString('token') ?? '';
    _rebuildApi();
    notifyListeners();
    if (configured) start();
  }

  Future<void> saveSettings(String newHost, int newPort, String newToken) async {
    final p = await SharedPreferences.getInstance();
    host = newHost.trim();
    port = newPort;
    token = newToken.trim();
    await p.setString('host', host);
    await p.setInt('port', port);
    await p.setString('token', token);
    _rebuildApi();
    thumbnails.clear();
    start();
  }

  void _rebuildApi() {
    _api?.close();
    _api = NbssApi(host: host, port: port, token: token);
  }

  /// Checks reachability and token without changing saved settings.
  static Future<String> testConnection(String host, int port, String token) async {
    final api = NbssApi(host: host.trim(), port: port, token: token.trim());
    try {
      await api.health();
      await api.studio();
      return 'تم الاتصال بنجاح';
    } on ApiException catch (e) {
      return e.message;
    } finally {
      api.close();
    }
  }

  void start() {
    stop();
    refresh();
    _statusTimer = Timer.periodic(const Duration(seconds: 1), (_) => refresh());
    _thumbTimer = Timer.periodic(const Duration(milliseconds: 1500), (_) => _refreshThumbnails());
  }

  void stop() {
    _statusTimer?.cancel();
    _thumbTimer?.cancel();
  }

  Future<void> refresh() async {
    final api = _api;
    if (api == null || !configured) return;
    try {
      final s = await api.studio();
      program = s['program'] as String? ?? program;
      preview = s['preview'] as String? ?? preview;
      streaming = s['streaming'] == true;
      recording = s['recording'] == true;
      obsConnected = s['obs_connected'] == true;
      obsEnabled = s['obs_enabled'] != false;
      directorMode = s['director_mode'] as String? ?? directorMode;
      cameras = [
        for (final c in (s['cameras'] as List? ?? []))
          CameraInfo(c['id'] as String, c['name'] as String, (c['ptz']?['driver'] as String?) ?? 'none'),
      ];
      connected = true;
      error = null;
    } on ApiException catch (e) {
      connected = false;
      error = e.message;
    }
    notifyListeners();
  }

  Future<void> _refreshThumbnails() async {
    final api = _api;
    if (_thumbRunning || api == null || !connected || !obsConnected) return;
    _thumbRunning = true;
    try {
      for (final cam in cameras) {
        try {
          final img = await api.snapshot(cam.id);
          if (img != null) {
            thumbnails[cam.id] = base64Decode(img.split(',').last);
          }
        } catch (_) {
          // A missing OBS scene only blanks that tile; the status bar reports OBS problems.
        }
      }
      notifyListeners();
    } finally {
      _thumbRunning = false;
    }
  }

  Future<bool> _run(Future<void> Function(NbssApi api) action, {String? success}) async {
    final api = _api;
    if (api == null) return false;
    busy = true;
    notifyListeners();
    try {
      await action(api);
      if (success != null) toast = success;
      return true;
    } on ApiException catch (e) {
      toast = e.message;
      return false;
    } finally {
      busy = false;
      await refresh();
    }
  }

  Future<void> setPreview(String camId) async {
    selectedPtzCam = camId;
    await _run((api) => api.preview(camId));
  }

  Future<void> take(String transition) => _run((api) => api.take(transition));

  // PTZ commands go through one ordered queue: a "stop" must never overtake the
  // "move" before it, or the camera would keep turning.
  Future<void> _ptzChain = Future.value();
  Timer? _ptzRepeat;

  void ptz(String action) {
    final camId = selectedPtzCam;
    final speed = ptzSpeed;
    _ptzChain = _ptzChain.then((_) async {
      final api = _api;
      if (api == null) return;
      try {
        final r = await api.ptz(camId, action, speed);
        if (r['accepted'] != true && action != 'stop') {
          toast = 'لا يوجد تحكم بالحركة لهذه الكاميرا. اضبطه من حاسوب الاستوديو.';
          notifyListeners();
        }
      } on ApiException catch (e) {
        toast = e.message;
        notifyListeners();
      }
    });
  }

  String _driverOf(String camId) =>
      cameras.firstWhere((c) => c.id == camId, orElse: () => CameraInfo(camId, '', 'none')).ptzDriver;

  /// Finger down on a direction. USB (UVC) cameras move in steps, so the step
  /// is repeated while the finger stays down; VISCA cameras move continuously.
  void ptzStart(String action) {
    _ptzRepeat?.cancel();
    ptz(action);
    if (_driverOf(selectedPtzCam) == 'uvc') {
      _ptzRepeat = Timer.periodic(const Duration(milliseconds: 300), (_) => ptz(action));
    }
  }

  void ptzStop() {
    _ptzRepeat?.cancel();
    _ptzRepeat = null;
    ptz('stop');
  }

  void selectPtzCam(String camId) {
    selectedPtzCam = camId;
    notifyListeners();
  }

  Future<void> presetRecall(int n) => _run((api) => api.presetRecall(selectedPtzCam, n));

  Future<void> presetSave(int n) =>
      _run((api) => api.presetSave(selectedPtzCam, n), success: 'حُفظ الموضع $n');

  Future<void> setOutput(String kind, bool start) => _run((api) => api.output(kind, start),
      success: kind == 'stream'
          ? (start ? 'بدأ البث' : 'توقف البث')
          : (start ? 'بدأ التسجيل' : 'توقف التسجيل وحُفظ الملف في OBS'));

  Future<void> setDirector(String mode) => _run((api) => api.directorMode(mode));

  void setSpeed(int v) {
    ptzSpeed = v;
    notifyListeners();
  }

  String? takeToast() {
    final t = toast;
    toast = null;
    return t;
  }

  @override
  void dispose() {
    stop();
    _api?.close();
    super.dispose();
  }
}
