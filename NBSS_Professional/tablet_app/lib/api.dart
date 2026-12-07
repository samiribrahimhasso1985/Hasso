import 'dart:convert';

import 'package:http/http.dart' as http;

/// Error with a message that is safe to show to the operator.
class ApiException implements Exception {
  ApiException(this.message, {this.status});
  final String message;
  final int? status;
  @override
  String toString() => message;
}

/// Thin client for the NBSS Studio Engine (backend v0.4.0).
class NbssApi {
  NbssApi({required this.host, required this.port, required this.token});

  final String host;
  final int port;
  final String token;
  final http.Client _http = http.Client();

  Uri _uri(String path, [Map<String, String>? query]) =>
      Uri(scheme: 'http', host: host, port: port, path: path, queryParameters: query);

  Map<String, String> get _headers => {
        'Authorization': 'Bearer $token',
        'Content-Type': 'application/json',
      };

  Future<dynamic> _send(String method, String path,
      {Object? body, Map<String, String>? query, Duration timeout = const Duration(seconds: 4)}) async {
    final uri = _uri(path, query);
    http.Response res;
    try {
      final req = http.Request(method, uri)..headers.addAll(_headers);
      if (body != null) req.body = jsonEncode(body);
      res = await http.Response.fromStream(await _http.send(req).timeout(timeout));
    } catch (_) {
      throw ApiException('لا يوجد اتصال بحاسوب الاستوديو ($host:$port)');
    }
    final text = utf8.decode(res.bodyBytes);
    final data = text.isEmpty ? null : jsonDecode(text);
    if (res.statusCode == 401) {
      throw ApiException('الرمز السري غير صحيح. أدخله من الإعدادات.', status: 401);
    }
    if (res.statusCode >= 400) {
      final detail = data is Map && data['detail'] != null ? data['detail'].toString() : 'خطأ ${res.statusCode}';
      throw ApiException(detail, status: res.statusCode);
    }
    return data;
  }

  Future<Map<String, dynamic>> health() async =>
      Map<String, dynamic>.from(await _send('GET', '/api/health'));

  Future<Map<String, dynamic>> studio() async =>
      Map<String, dynamic>.from(await _send('GET', '/api/studio'));

  Future<String?> snapshot(String camId, {int width = 480}) async {
    final data = await _send('GET', '/api/cameras/$camId/snapshot',
        query: {'width': '$width'}, timeout: const Duration(seconds: 3));
    return data is Map ? data['image'] as String? : null;
  }

  Future<void> preview(String camId) => _send('POST', '/api/mixer/preview/$camId');

  Future<void> take(String transition) =>
      _send('POST', '/api/mixer/take', query: {'transition': transition});

  Future<Map<String, dynamic>> ptz(String camId, String action, int speed) async =>
      Map<String, dynamic>.from(
          await _send('POST', '/api/cameras/$camId/ptz', body: {'action': action, 'speed': speed}));

  Future<void> presetRecall(String camId, int n) => _send('POST', '/api/cameras/$camId/presets/$n/recall');

  Future<void> presetSave(String camId, int n) => _send('POST', '/api/cameras/$camId/presets/$n/save');

  Future<Map<String, dynamic>> output(String kind, bool start) async => Map<String, dynamic>.from(
      await _send('POST', '/api/${kind == 'stream' ? 'stream' : 'recording'}/${start ? 'start' : 'stop'}',
          timeout: const Duration(seconds: 8)));

  Future<void> directorMode(String mode) => _send('POST', '/api/director/mode/$mode');

  void close() => _http.close();
}
