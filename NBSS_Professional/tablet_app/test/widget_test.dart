import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:nbss_tablet/screens/settings_screen.dart';
import 'package:nbss_tablet/controller.dart';
import 'package:nbss_tablet/theme.dart';

void main() {
  testWidgets('first-run settings screen renders in RTL', (tester) async {
    await tester.pumpWidget(MaterialApp(
      theme: buildTheme(),
      home: Directionality(
        textDirection: TextDirection.rtl,
        child: SettingsScreen(controller: StudioController(), firstRun: true),
      ),
    ));
    expect(find.text('إعدادات الاتصال'), findsOneWidget);
    expect(find.text('اختبار الاتصال'), findsOneWidget);
  });
}
