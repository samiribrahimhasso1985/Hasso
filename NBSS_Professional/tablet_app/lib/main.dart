import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'controller.dart';
import 'screens/settings_screen.dart';
import 'screens/studio_screen.dart';
import 'theme.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  SystemChrome.setPreferredOrientations([DeviceOrientation.landscapeLeft, DeviceOrientation.landscapeRight]);
  final controller = StudioController();
  controller.load();
  runApp(NbssApp(controller: controller));
}

class NbssApp extends StatelessWidget {
  const NbssApp({super.key, required this.controller});
  final StudioController controller;

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'NBSS',
      debugShowCheckedModeBanner: false,
      theme: buildTheme(),
      // Arabic interface: right-to-left everywhere except the PTZ pad,
      // whose arrows are physical camera directions (see PtzPad).
      builder: (context, child) => Directionality(textDirection: TextDirection.rtl, child: child!),
      home: ListenableBuilder(
        listenable: controller,
        builder: (context, _) => controller.configured
            ? StudioScreen(controller: controller)
            : SettingsScreen(controller: controller, firstRun: true),
      ),
    );
  }
}
