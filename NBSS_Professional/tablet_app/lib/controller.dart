import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:flutter/foundation.dart';
import 'package:http/http.dart' as http;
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
  String host = '';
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

  bool get configured => token.isNotEmpty && host.isNotEmpty;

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

  /// Finds the studio PC on the local network by itself: asks every address
  /// in the tablet's own network (x.x.x.1–254) for NBSS's public health check.
  /// The last known address is tried first, so a normal start is instant.
  static Future<String?> discover({int port = 8765, String? lastKnown}) async {
    Future<bool> isNbss(String ip, Duration timeout) async {
      final client = http.Client();
      try {
        final res = await client.get(Uri(scheme: 'http', host: ip, port: port, path: '/api/health')).timeout(timeout);
        if (res.statusCode != 200) return false;
        final data = jsonDecode(utf8.decode(res.bodyBytes));
        return data is Map && data['product'] == 'NBSS';
      } catch (_) {
        return false;
      } finally {
        client.close();
      }
    }

    if (lastKnown != null && lastKnown.isNotEmpty && await isNbss(lastKnown, const Duration(seconds: 2))) {
      return lastKnown;
    }
    final prefixes = <String>{};
    try {
      for (final ni in await NetworkInterface.list(type: InternetAddressType.IPv4)) {
        for (final a in ni.addresses) {
          final p = a.address.split('.');
          final private = p[0] == '10' ||
              (p[0] == '192' && p[1] == '168') ||
              (p[0] == '172' && (int.tryParse(p[1]) ?? 0) >= 16 && (int.tryParse(p[1]) ?? 0) <= 31);
          if (!a.isLoopback && private) prefixes.add('${p[0]}.${p[1]}.${p[2]}');
        }
      }
    } catch (_) {}
    for (final prefix in prefixes) {
      const batch = 32;
      for (var start = 1; start <= 254; start += batch) {
        final ips = [for (var i = start; i < start + batch && i <= 254; i++) '$prefix.$i'];
        final hits = await Future.wait(ips.map((ip) async => await isNbss(ip, const Duration(milliseconds: 700)) ? ip : null));
        final found = hits.whereType<String>();
        if (found.isNotEmpty) return found.first;
      }
    }
    return null;
  }

  int _failures = 0;
  bool _rediscovering = false;

  /// After several failed refreshes (e.g. the PC got a new address from the
  /// router), search the network again and switch over silently.
  Future<void> _maybeRediscover() async {
    if (_rediscovering || _failures < 5) return;
    _rediscovering = true;
    try {
      final found = await discover(port: port, lastKnown: host);
      if (found != null && found != host) {
        final p = await SharedPreferences.getInstance();
        host = found;
        await p.setString('host', host);
        _rebuildApi();
        toast = 'تم العثور على حاسوب الاستوديو من جديد';
      }
    } finally {
      _failures = 0;
      _rediscovering = false;
    }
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
      _failures = 0;
    } on ApiException catch (e) {
      connected = false;
      error = e.message;
      if (e.status == null) {
        _failures++;
        unawaited(_maybeRediscover());
      }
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
