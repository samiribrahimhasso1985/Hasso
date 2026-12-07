import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:nbss_tablet/screens/settings_screen.dart';
import 'package:nbss_tablet/controller.dart';
import 'package:nbss_tablet/theme.dart';

void main() {
  testWidgets('connection screen: manual address appears only on request', (tester) async {
    await tester.pumpWidget(MaterialApp(
      theme: buildTheme(),
      home: Directionality(
        textDirection: TextDirection.rtl,
        child: SettingsScreen(controller: StudioController(), firstRun: true, autoSearch: false),
      ),
    ));
    expect(find.text('الاتصال بحاسوب الاستوديو'), findsOneWidget);
    expect(find.text('ابحث مرة أخرى'), findsOneWidget);
    await tester.tap(find.text('إدخال العنوان يدوياً'));
    await tester.pump();
    expect(find.text('عنوان الحاسوب (IPv4)'), findsOneWidget);
  });
}
