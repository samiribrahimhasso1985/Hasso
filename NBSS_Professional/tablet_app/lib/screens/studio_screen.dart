import 'package:flutter/material.dart';

import '../controller.dart';
import '../theme.dart';
import 'settings_screen.dart';

class StudioScreen extends StatefulWidget {
  const StudioScreen({super.key, required this.controller});
  final StudioController controller;

  @override
  State<StudioScreen> createState() => _StudioScreenState();
}

class _StudioScreenState extends State<StudioScreen> {
  StudioController get c => widget.controller;

  @override
  void initState() {
    super.initState();
    c.addListener(_showToast);
  }

  @override
  void dispose() {
    c.removeListener(_showToast);
    super.dispose();
  }

  void _showToast() {
    final t = c.takeToast();
    if (t != null && mounted) {
      ScaffoldMessenger.of(context)
        ..hideCurrentSnackBar()
        ..showSnackBar(SnackBar(content: Text(t), duration: const Duration(seconds: 3)));
    }
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      body: SafeArea(
        child: Column(
          children: [
            _StatusBar(controller: c),
            if (c.error != null) _Banner(text: c.error!, color: NbssColors.program),
            if (c.connected && !c.obsEnabled)
              const _Banner(text: 'وضع التدريب: التحكم في OBS متوقف، الأزرار لا تؤثر على الصورة.', color: NbssColors.warning),
            if (c.connected && c.obsEnabled && !c.obsConnected)
              const _Banner(
                  text: 'OBS غير متصل. شغّل OBS وفعّل WebSocket Server من Tools، ثم ضع كلمة سره في إعدادات NBSS.',
                  color: NbssColors.warning),
            Expanded(
              child: Padding(
                padding: const EdgeInsets.all(NbssSpace.md),
                child: Row(
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.stretch,
                        children: [
                          Expanded(child: _CameraGrid(controller: c)),
                          const SizedBox(height: NbssSpace.md),
                          _TransitionBar(controller: c),
                        ],
                      ),
                    ),
                    const SizedBox(width: NbssSpace.md),
                    SizedBox(width: 340, child: _SidePanel(controller: c)),
                  ],
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

// ---------------------------------------------------------------- status bar
class _StatusBar extends StatelessWidget {
  const _StatusBar({required this.controller});
  final StudioController controller;

  @override
  Widget build(BuildContext context) {
    final c = controller;
    return Container(
      height: 56,
      padding: const EdgeInsets.symmetric(horizontal: NbssSpace.md),
      decoration: const BoxDecoration(border: Border(bottom: BorderSide(color: NbssColors.border))),
      child: Row(
        children: [
          const Text('NBSS', style: TextStyle(fontSize: 20, fontWeight: FontWeight.w800, letterSpacing: 1)),
          const SizedBox(width: NbssSpace.lg),
          _Pill(
            icon: c.connected ? Icons.lan : Icons.portable_wifi_off,
            label: c.connected ? 'الحاسوب متصل' : 'غير متصل',
            color: c.connected ? NbssColors.preview : NbssColors.program,
          ),
          const SizedBox(width: NbssSpace.sm),
          _Pill(
            icon: Icons.videocam,
            label: !c.obsEnabled ? 'OBS: تدريب' : (c.obsConnected ? 'OBS متصل' : 'OBS غير متصل'),
            color: c.obsConnected ? NbssColors.preview : NbssColors.warning,
          ),
          const Spacer(),
          if (c.streaming) const _Pill(icon: Icons.sensors, label: 'على الهواء', color: NbssColors.program, filled: true),
          if (c.recording) ...[
            const SizedBox(width: NbssSpace.sm),
            const _Pill(icon: Icons.fiber_manual_record, label: 'تسجيل', color: NbssColors.program, filled: true),
          ],
          const SizedBox(width: NbssSpace.sm),
          IconButton(
            tooltip: 'إعدادات الاتصال',
            iconSize: 26,
            icon: const Icon(Icons.settings),
            onPressed: () => Navigator.of(context)
                .push(MaterialPageRoute(builder: (_) => SettingsScreen(controller: controller))),
          ),
        ],
      ),
    );
  }
}

class _Pill extends StatelessWidget {
  const _Pill({required this.icon, required this.label, required this.color, this.filled = false});
  final IconData icon;
  final String label;
  final Color color;
  final bool filled;

  @override
  Widget build(BuildContext context) {
    final fg = filled ? Colors.white : color;
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: NbssSpace.md, vertical: 6),
      decoration: BoxDecoration(
        color: filled ? color : color.withAlpha(31),
        borderRadius: BorderRadius.circular(999),
        border: Border.all(color: color),
      ),
      child: Row(mainAxisSize: MainAxisSize.min, children: [
        Icon(icon, size: 16, color: fg),
        const SizedBox(width: 6),
        Text(label, style: TextStyle(color: fg, fontWeight: FontWeight.w600, fontSize: 14)),
      ]),
    );
  }
}

class _Banner extends StatelessWidget {
  const _Banner({required this.text, required this.color});
  final String text;
  final Color color;

  @override
  Widget build(BuildContext context) => Container(
        width: double.infinity,
        color: color.withAlpha(38),
        padding: const EdgeInsets.symmetric(horizontal: NbssSpace.lg, vertical: NbssSpace.sm),
        child: Row(children: [
          Icon(Icons.info_outline, color: color, size: 20),
          const SizedBox(width: NbssSpace.sm),
          Expanded(child: Text(text)),
        ]),
      );
}

// ---------------------------------------------------------------- cameras
class _CameraGrid extends StatelessWidget {
  const _CameraGrid({required this.controller});
  final StudioController controller;

  @override
  Widget build(BuildContext context) {
    final cams = controller.cameras;
    if (cams.isEmpty) {
      return Center(
        child: controller.connected
            ? const Text('لا توجد كاميرات')
            : const Column(mainAxisSize: MainAxisSize.min, children: [
                CircularProgressIndicator(),
                SizedBox(height: NbssSpace.md),
                Text('جارٍ الاتصال بحاسوب الاستوديو…'),
              ]),
      );
    }
    return LayoutBuilder(builder: (context, box) {
      const gap = NbssSpace.md;
      final w = (box.maxWidth - gap) / 2;
      final h = (box.maxHeight - gap) / 2;
      return Wrap(
        spacing: gap,
        runSpacing: gap,
        children: [
          for (final cam in cams.take(4))
            SizedBox(width: w, height: h, child: _CameraTile(controller: controller, cam: cam)),
        ],
      );
    });
  }
}

class _CameraTile extends StatelessWidget {
  const _CameraTile({required this.controller, required this.cam});
  final StudioController controller;
  final CameraInfo cam;

  @override
  Widget build(BuildContext context) {
    final onAir = controller.program == cam.id;
    final next = controller.preview == cam.id;
    final tally = onAir ? NbssColors.program : (next ? NbssColors.preview : NbssColors.border);
    final img = controller.thumbnails[cam.id];
    final index = cam.id.replaceAll('cam', '');

    return Semantics(
      button: true,
      label: '${cam.name}${onAir ? '، على الهواء' : ''}${next ? '، في المعاينة' : ''}. اضغط لوضعها في المعاينة',
      child: Material(
        color: NbssColors.card,
        shape: RoundedRectangleBorder(
          borderRadius: BorderRadius.circular(NbssSpace.radius),
          side: BorderSide(color: tally, width: onAir || next ? 4 : 1),
        ),
        clipBehavior: Clip.antiAlias,
        child: InkWell(
          onTap: controller.busy ? null : () => controller.setPreview(cam.id),
          child: Stack(fit: StackFit.expand, children: [
            if (img != null)
              Image.memory(img, fit: BoxFit.cover, gaplessPlayback: true, excludeFromSemantics: true)
            else
              const Center(
                child: Column(mainAxisSize: MainAxisSize.min, children: [
                  Icon(Icons.videocam_off, size: 36, color: NbssColors.mutedForeground),
                  SizedBox(height: NbssSpace.xs),
                  Text('لا توجد صورة', style: TextStyle(color: NbssColors.mutedForeground)),
                ]),
              ),
            Positioned(
              top: NbssSpace.sm,
              right: NbssSpace.sm,
              child: _Label(text: '$index  ${cam.name}', color: Colors.black.withAlpha(166)),
            ),
            if (onAir || next)
              Positioned(
                top: NbssSpace.sm,
                left: NbssSpace.sm,
                child: _Label(text: onAir ? 'على الهواء  PGM' : 'معاينة  PVW', color: tally),
              ),
            if (cam.hasPtz)
              const Positioned(
                bottom: NbssSpace.sm,
                left: NbssSpace.sm,
                child: _Label(text: 'PTZ', color: NbssColors.muted),
              ),
          ]),
        ),
      ),
    );
  }
}

class _Label extends StatelessWidget {
  const _Label({required this.text, required this.color});
  final String text;
  final Color color;

  @override
  Widget build(BuildContext context) => Container(
        padding: const EdgeInsets.symmetric(horizontal: NbssSpace.sm, vertical: NbssSpace.xs),
        decoration: BoxDecoration(color: color, borderRadius: BorderRadius.circular(6)),
        child: Text(text, style: const TextStyle(fontWeight: FontWeight.w700, fontSize: 14, color: Colors.white)),
      );
}

// ---------------------------------------------------------------- take
class _TransitionBar extends StatelessWidget {
  const _TransitionBar({required this.controller});
  final StudioController controller;

  @override
  Widget build(BuildContext context) {
    final disabled = controller.busy || !controller.connected;
    return SizedBox(
      height: 72,
      child: Row(children: [
        Expanded(
          child: FilledButton.icon(
            style: FilledButton.styleFrom(backgroundColor: NbssColors.program, foregroundColor: Colors.white),
            onPressed: disabled ? null : () => controller.take('cut'),
            icon: const Icon(Icons.content_cut),
            label: const Text('قطع  CUT', style: TextStyle(fontSize: 20, fontWeight: FontWeight.w800)),
          ),
        ),
        const SizedBox(width: NbssSpace.md),
        Expanded(
          child: FilledButton.icon(
            onPressed: disabled ? null : () => controller.take('fade'),
            icon: const Icon(Icons.gradient),
            label: const Text('تلاشٍ  FADE', style: TextStyle(fontSize: 20, fontWeight: FontWeight.w800)),
          ),
        ),
      ]),
    );
  }
}

// ---------------------------------------------------------------- side panel
class _SidePanel extends StatelessWidget {
  const _SidePanel({required this.controller});
  final StudioController controller;

  @override
  Widget build(BuildContext context) {
    final c = controller;
    return Container(
      decoration: BoxDecoration(
        color: NbssColors.card,
        borderRadius: BorderRadius.circular(NbssSpace.radius),
        border: Border.all(color: NbssColors.border),
      ),
      child: ListView(
        padding: const EdgeInsets.all(NbssSpace.lg),
        children: [
          Text('تحريك الكاميرا', style: Theme.of(context).textTheme.titleMedium),
          const SizedBox(height: NbssSpace.sm),
          Wrap(spacing: NbssSpace.sm, children: [
            for (final cam in c.cameras)
              ChoiceChip(
                label: Text(cam.id.replaceAll('cam', 'كاميرا ')),
                selected: c.selectedPtzCam == cam.id,
                onSelected: (_) => c.selectPtzCam(cam.id),
              ),
          ]),
          const SizedBox(height: NbssSpace.md),
          PtzPad(controller: c),
          const SizedBox(height: NbssSpace.sm),
          Row(children: [
            const Text('السرعة'),
            Expanded(
              child: Slider(
                value: c.ptzSpeed.toDouble(),
                min: 1,
                max: 100,
                divisions: 99,
                label: '${c.ptzSpeed}',
                onChanged: (v) => c.setSpeed(v.round()),
              ),
            ),
            SizedBox(width: 32, child: Text('${c.ptzSpeed}', textAlign: TextAlign.center)),
          ]),
          const SizedBox(height: NbssSpace.sm),
          Text('المواضع المحفوظة', style: Theme.of(context).textTheme.titleMedium),
          const Text('اضغط للانتقال، واضغط مطولاً للحفظ', style: TextStyle(fontSize: 13, color: NbssColors.mutedForeground)),
          const SizedBox(height: NbssSpace.sm),
          GridView.count(
            crossAxisCount: 3,
            shrinkWrap: true,
            physics: const NeverScrollableScrollPhysics(),
            mainAxisSpacing: NbssSpace.sm,
            crossAxisSpacing: NbssSpace.sm,
            childAspectRatio: 1.8,
            children: [
              for (var n = 1; n <= 6; n++)
                OutlinedButton(
                  onPressed: () => c.presetRecall(n),
                  onLongPress: () => _confirm(context,
                      title: 'حفظ الموضع $n؟',
                      body: 'سيُحفظ الموضع الحالي للكاميرا ${c.selectedPtzCam.replaceAll('cam', '')} مكان الموضع $n.',
                      action: 'حفظ',
                      onYes: () => c.presetSave(n)),
                  child: Text('$n', style: const TextStyle(fontSize: 18, fontWeight: FontWeight.w700)),
                ),
            ],
          ),
          const Divider(height: NbssSpace.xl * 1.5),
          Text('البث والتسجيل', style: Theme.of(context).textTheme.titleMedium),
          const SizedBox(height: NbssSpace.sm),
          _OutputButton(
            active: c.streaming,
            onLabel: 'إيقاف البث',
            offLabel: 'بدء البث المباشر',
            icon: Icons.sensors,
            onPressed: () => _confirm(context,
                title: c.streaming ? 'إيقاف البث؟' : 'بدء البث المباشر؟',
                body: c.streaming
                    ? 'سينقطع البث عن المشاهدين فوراً.'
                    : 'سيبدأ البث إلى الوجهة المضبوطة في OBS (يوتيوب أو غيره).',
                action: c.streaming ? 'إيقاف' : 'ابدأ البث',
                danger: c.streaming,
                onYes: () => c.setOutput('stream', !c.streaming)),
          ),
          const SizedBox(height: NbssSpace.sm),
          _OutputButton(
            active: c.recording,
            onLabel: 'إيقاف التسجيل',
            offLabel: 'بدء التسجيل',
            icon: Icons.fiber_manual_record,
            onPressed: c.recording
                ? () => _confirm(context,
                    title: 'إيقاف التسجيل؟',
                    body: 'سيُغلق الملف ويُحفظ في مجلد التسجيلات في OBS.',
                    action: 'إيقاف',
                    danger: true,
                    onYes: () => c.setOutput('record', false))
                : () => c.setOutput('record', true),
          ),
          const Divider(height: NbssSpace.xl * 1.5),
          Text('المخرج الذكي', style: Theme.of(context).textTheme.titleMedium),
          const SizedBox(height: NbssSpace.sm),
          SegmentedButton<String>(
            segments: const [
              ButtonSegment(value: 'manual', label: Text('يدوي')),
              ButtonSegment(value: 'assist', label: Text('مساعد')),
              ButtonSegment(value: 'automatic', label: Text('تلقائي')),
            ],
            selected: {c.directorMode},
            onSelectionChanged: (s) => c.setDirector(s.first),
          ),
          const SizedBox(height: NbssSpace.xs),
          const Text('التبديل التلقائي بين الكاميرات لم يُبنَ بعد؛ الوضع يُحفظ فقط.',
              style: TextStyle(fontSize: 13, color: NbssColors.mutedForeground)),
        ],
      ),
    );
  }
}

class _OutputButton extends StatelessWidget {
  const _OutputButton(
      {required this.active, required this.onLabel, required this.offLabel, required this.icon, required this.onPressed});
  final bool active;
  final String onLabel;
  final String offLabel;
  final IconData icon;
  final VoidCallback onPressed;

  @override
  Widget build(BuildContext context) => SizedBox(
        height: 56,
        child: active
            ? FilledButton.icon(
                style: FilledButton.styleFrom(backgroundColor: NbssColors.program, foregroundColor: Colors.white),
                onPressed: onPressed,
                icon: const Icon(Icons.stop),
                label: Text(onLabel))
            : OutlinedButton.icon(onPressed: onPressed, icon: Icon(icon), label: Text(offLabel)),
      );
}

Future<void> _confirm(BuildContext context,
    {required String title,
    required String body,
    required String action,
    required VoidCallback onYes,
    bool danger = false}) async {
  final ok = await showDialog<bool>(
    context: context,
    builder: (ctx) => AlertDialog(
      title: Text(title),
      content: Text(body),
      actions: [
        TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('إلغاء')),
        FilledButton(
          style: danger ? FilledButton.styleFrom(backgroundColor: NbssColors.program, foregroundColor: Colors.white) : null,
          onPressed: () => Navigator.pop(ctx, true),
          child: Text(action),
        ),
      ],
    ),
  );
  if (ok == true) onYes();
}

// ---------------------------------------------------------------- PTZ pad
/// Hold to move, release to stop. Always laid out left-to-right because the
/// arrows mean the camera's physical left/right, not reading direction.
class PtzPad extends StatelessWidget {
  const PtzPad({super.key, required this.controller});
  final StudioController controller;

  Widget _hold(String action, IconData icon, String label) => Semantics(
        button: true,
        label: label,
        child: Listener(
          onPointerDown: (_) => controller.ptzStart(action),
          onPointerUp: (_) => controller.ptzStop(),
          onPointerCancel: (_) => controller.ptzStop(),
          child: Container(
            width: 64,
            height: 64,
            decoration: BoxDecoration(
              color: NbssColors.muted,
              borderRadius: BorderRadius.circular(NbssSpace.radius),
              border: Border.all(color: NbssColors.border),
            ),
            child: Icon(icon, size: 30),
          ),
        ),
      );

  @override
  Widget build(BuildContext context) {
    return Directionality(
      textDirection: TextDirection.ltr,
      child: Row(
        mainAxisAlignment: MainAxisAlignment.spaceBetween,
        children: [
          Column(mainAxisSize: MainAxisSize.min, children: [
            _hold('up', Icons.keyboard_arrow_up, 'تحريك للأعلى'),
            const SizedBox(height: NbssSpace.xs),
            Row(mainAxisSize: MainAxisSize.min, children: [
              _hold('left', Icons.keyboard_arrow_left, 'تحريك لليسار'),
              const SizedBox(width: NbssSpace.xs),
              Semantics(
                button: true,
                label: 'إعادة الكاميرا للوسط',
                child: InkWell(
                  borderRadius: BorderRadius.circular(NbssSpace.radius),
                  onTap: () => controller.ptz('home'),
                  child: Container(
                    width: 64,
                    height: 64,
                    decoration: BoxDecoration(
                      borderRadius: BorderRadius.circular(NbssSpace.radius),
                      border: Border.all(color: NbssColors.border),
                    ),
                    child: const Icon(Icons.home_outlined, size: 26),
                  ),
                ),
              ),
              const SizedBox(width: NbssSpace.xs),
              _hold('right', Icons.keyboard_arrow_right, 'تحريك لليمين'),
            ]),
            const SizedBox(height: NbssSpace.xs),
            _hold('down', Icons.keyboard_arrow_down, 'تحريك للأسفل'),
          ]),
          Column(mainAxisSize: MainAxisSize.min, children: [
            _hold('zoom_in', Icons.zoom_in, 'تقريب'),
            const SizedBox(height: NbssSpace.sm),
            _hold('zoom_out', Icons.zoom_out, 'تبعيد'),
          ]),
        ],
      ),
    );
  }
}
