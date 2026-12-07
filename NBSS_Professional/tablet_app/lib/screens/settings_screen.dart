import 'package:flutter/material.dart';

import '../controller.dart';
import '../theme.dart';

class SettingsScreen extends StatefulWidget {
  const SettingsScreen({super.key, required this.controller, this.firstRun = false});
  final StudioController controller;
  final bool firstRun;

  @override
  State<SettingsScreen> createState() => _SettingsScreenState();
}

class _SettingsScreenState extends State<SettingsScreen> {
  late final TextEditingController _host = TextEditingController(text: widget.controller.host);
  late final TextEditingController _port = TextEditingController(text: '${widget.controller.port}');
  late final TextEditingController _token = TextEditingController(text: widget.controller.token);
  bool _showToken = false;
  bool _testing = false;
  String? _result;
  String? _portError;

  int? _parsePort() {
    final p = int.tryParse(_port.text.trim());
    setState(() => _portError = (p == null || p < 1 || p > 65535) ? 'رقم منفذ غير صالح' : null);
    return _portError == null ? p : null;
  }

  Future<void> _test() async {
    final port = _parsePort();
    if (port == null) return;
    setState(() {
      _testing = true;
      _result = null;
    });
    final r = await StudioController.testConnection(_host.text, port, _token.text);
    if (mounted) {
      setState(() {
        _testing = false;
        _result = r;
      });
    }
  }

  Future<void> _save() async {
    final port = _parsePort();
    if (port == null || _token.text.trim().isEmpty) {
      setState(() => _result = 'أدخل الرمز السري أولاً');
      return;
    }
    await widget.controller.saveSettings(_host.text, port, _token.text);
    if (mounted && !widget.firstRun) Navigator.of(context).pop();
  }

  @override
  void dispose() {
    _host.dispose();
    _port.dispose();
    _token.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final ok = _result == 'تم الاتصال بنجاح';
    return Scaffold(
      appBar: AppBar(
        title: const Text('إعدادات الاتصال'),
        automaticallyImplyLeading: !widget.firstRun,
        backgroundColor: NbssColors.background,
      ),
      body: Center(
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 560),
          child: ListView(
            padding: const EdgeInsets.all(NbssSpace.xl),
            children: [
              if (widget.firstRun)
                const Padding(
                  padding: EdgeInsets.only(bottom: NbssSpace.lg),
                  child: Text('أدخل عنوان حاسوب الاستوديو والرمز السري الذي يظهر عند تشغيل NBSS على الحاسوب.'),
                ),
              TextField(
                controller: _host,
                keyboardType: TextInputType.url,
                textDirection: TextDirection.ltr,
                decoration: const InputDecoration(
                  labelText: 'عنوان الحاسوب (IPv4)',
                  helperText: 'اكتب ipconfig على الحاسوب وانسخ IPv4 Address، مثل 192.168.1.100',
                ),
              ),
              const SizedBox(height: NbssSpace.lg),
              TextField(
                controller: _port,
                keyboardType: TextInputType.number,
                textDirection: TextDirection.ltr,
                decoration: InputDecoration(labelText: 'المنفذ', errorText: _portError),
              ),
              const SizedBox(height: NbssSpace.lg),
              TextField(
                controller: _token,
                obscureText: !_showToken,
                textDirection: TextDirection.ltr,
                decoration: InputDecoration(
                  labelText: 'الرمز السري (API token)',
                  helperText: 'يظهر في نافذة NBSS على الحاسوب، ومحفوظ في data\\config.json',
                  suffixIcon: IconButton(
                    tooltip: _showToken ? 'إخفاء الرمز' : 'إظهار الرمز',
                    icon: Icon(_showToken ? Icons.visibility_off : Icons.visibility),
                    onPressed: () => setState(() => _showToken = !_showToken),
                  ),
                ),
              ),
              const SizedBox(height: NbssSpace.xl),
              Row(
                children: [
                  Expanded(
                    child: OutlinedButton.icon(
                      onPressed: _testing ? null : _test,
                      icon: _testing
                          ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2))
                          : const Icon(Icons.wifi_find),
                      label: const Text('اختبار الاتصال'),
                    ),
                  ),
                  const SizedBox(width: NbssSpace.md),
                  Expanded(
                    child: FilledButton.icon(onPressed: _save, icon: const Icon(Icons.save), label: const Text('حفظ')),
                  ),
                ],
              ),
              if (_result != null)
                Padding(
                  padding: const EdgeInsets.only(top: NbssSpace.lg),
                  child: Row(
                    children: [
                      Icon(ok ? Icons.check_circle : Icons.error,
                          color: ok ? NbssColors.preview : NbssColors.program),
                      const SizedBox(width: NbssSpace.sm),
                      Expanded(child: Text(_result!)),
                    ],
                  ),
                ),
            ],
          ),
        ),
      ),
    );
  }
}
