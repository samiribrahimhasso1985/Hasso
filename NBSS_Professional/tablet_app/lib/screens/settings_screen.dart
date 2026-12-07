import 'package:flutter/material.dart';

import '../controller.dart';
import '../theme.dart';

/// Connection screen. The studio PC is found automatically on the local
/// network; the operator only enters the secret token. Typing an address is a
/// fallback that appears only if the automatic search finds nothing.
class SettingsScreen extends StatefulWidget {
  const SettingsScreen({super.key, required this.controller, this.firstRun = false, this.autoSearch = true});
  final StudioController controller;
  final bool firstRun;

  /// Tests switch the network search off.
  final bool autoSearch;

  @override
  State<SettingsScreen> createState() => _SettingsScreenState();
}

enum _Search { searching, found, notFound }

class _SettingsScreenState extends State<SettingsScreen> {
  late final TextEditingController _token = TextEditingController(text: widget.controller.token);
  late final TextEditingController _manualHost = TextEditingController(text: widget.controller.host);
  _Search _search = _Search.searching;
  String? _host;
  bool _manual = false;
  bool _showToken = false;
  bool _saving = false;
  String? _error;

  @override
  void initState() {
    super.initState();
    if (widget.autoSearch) {
      _find();
    } else {
      _search = _Search.notFound;
    }
  }

  Future<void> _find() async {
    setState(() {
      _search = _Search.searching;
      _error = null;
    });
    final found = await StudioController.discover(port: widget.controller.port, lastKnown: widget.controller.host);
    if (!mounted) return;
    setState(() {
      _host = found;
      _search = found == null ? _Search.notFound : _Search.found;
    });
  }

  Future<void> _save() async {
    final host = _manual ? _manualHost.text.trim() : _host;
    final token = _token.text.trim();
    if (host == null || host.isEmpty) {
      setState(() => _error = 'لم يُعثر على حاسوب الاستوديو بعد');
      return;
    }
    if (token.isEmpty) {
      setState(() => _error = 'أدخل الرمز السري أولاً');
      return;
    }
    setState(() {
      _saving = true;
      _error = null;
    });
    final result = await StudioController.testConnection(host, widget.controller.port, token);
    if (!mounted) return;
    if (result != 'تم الاتصال بنجاح') {
      setState(() {
        _saving = false;
        _error = result;
      });
      return;
    }
    await widget.controller.saveSettings(host, widget.controller.port, token);
    if (mounted && !widget.firstRun) Navigator.of(context).pop();
  }

  @override
  void dispose() {
    _token.dispose();
    _manualHost.dispose();
    super.dispose();
  }

  Widget _searchStatus() {
    switch (_search) {
      case _Search.searching:
        return const _StatusRow(
          leading: SizedBox(width: 22, height: 22, child: CircularProgressIndicator(strokeWidth: 2.5)),
          text: 'جارٍ البحث عن حاسوب الاستوديو في الشبكة…',
        );
      case _Search.found:
        return const _StatusRow(
          leading: Icon(Icons.check_circle, color: NbssColors.preview),
          text: 'تم العثور على حاسوب الاستوديو',
        );
      case _Search.notFound:
        return Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
          const _StatusRow(
            leading: Icon(Icons.error, color: NbssColors.warning),
            text: 'لم يُعثر على الحاسوب. تأكد أن NBSS يعمل عليه، وأن التابلت على شبكة الـWi-Fi نفسها.',
          ),
          const SizedBox(height: NbssSpace.sm),
          Row(children: [
            Expanded(
              child: OutlinedButton.icon(onPressed: _find, icon: const Icon(Icons.refresh), label: const Text('ابحث مرة أخرى')),
            ),
            const SizedBox(width: NbssSpace.sm),
            TextButton(
              onPressed: () => setState(() => _manual = !_manual),
              child: Text(_manual ? 'إخفاء الإدخال اليدوي' : 'إدخال العنوان يدوياً'),
            ),
          ]),
          if (_manual) ...[
            const SizedBox(height: NbssSpace.sm),
            TextField(
              controller: _manualHost,
              onChanged: (_) => setState(() => _error = null),
              keyboardType: TextInputType.url,
              textDirection: TextDirection.ltr,
              decoration: const InputDecoration(
                labelText: 'عنوان الحاسوب (IPv4)',
                helperText: 'من أمر ipconfig على الحاسوب، مثل 192.168.1.100',
              ),
            ),
          ],
        ]);
    }
  }

  @override
  Widget build(BuildContext context) {
    final canSave = !_saving && (_search == _Search.found || (_manual && _manualHost.text.trim().isNotEmpty));
    return Scaffold(
      appBar: AppBar(
        title: const Text('الاتصال بحاسوب الاستوديو'),
        automaticallyImplyLeading: !widget.firstRun,
        backgroundColor: NbssColors.background,
      ),
      body: Center(
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 560),
          child: ListView(
            padding: const EdgeInsets.all(NbssSpace.xl),
            children: [
              _searchStatus(),
              const SizedBox(height: NbssSpace.xl),
              TextField(
                controller: _token,
                obscureText: !_showToken,
                textDirection: TextDirection.ltr,
                onChanged: (_) => setState(() => _error = null),
                decoration: InputDecoration(
                  labelText: 'الرمز السري (API token)',
                  helperText: 'يظهر في نافذة NBSS على الحاسوب، ومحفوظ في data\\config.json',
                  errorText: _error,
                  suffixIcon: IconButton(
                    tooltip: _showToken ? 'إخفاء الرمز' : 'إظهار الرمز',
                    icon: Icon(_showToken ? Icons.visibility_off : Icons.visibility),
                    onPressed: () => setState(() => _showToken = !_showToken),
                  ),
                ),
              ),
              const SizedBox(height: NbssSpace.xl),
              SizedBox(
                height: 52,
                child: FilledButton.icon(
                  onPressed: canSave ? _save : null,
                  icon: _saving
                      ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2))
                      : const Icon(Icons.link),
                  label: const Text('اتصال'),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class _StatusRow extends StatelessWidget {
  const _StatusRow({required this.leading, required this.text});
  final Widget leading;
  final String text;

  @override
  Widget build(BuildContext context) => Row(children: [
        leading,
        const SizedBox(width: NbssSpace.md),
        Expanded(child: Text(text, style: const TextStyle(fontSize: 16))),
      ]);
}
