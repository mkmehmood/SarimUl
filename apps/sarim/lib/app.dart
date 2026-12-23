import 'package:flutter/widgets.dart';
import 'package:material_ui/material_ui.dart';

import 'firebase_options.dart';

/// WP-000 shell. Real navigation and screens arrive in P7/P8; this proves the workspace builds and the committed
/// Firebase client config (no secrets, no Gradle plugin) is the one the app was built with.
class SarimApp extends StatelessWidget {
  const SarimApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'Sarim',
      debugShowCheckedModeBanner: false,
      theme: ThemeData(useMaterial3: true, colorSchemeSeed: const Color(0xFF1B5E20)),
      home: const _BuildInfoPage(),
    );
  }
}

class _BuildInfoPage extends StatelessWidget {
  const _BuildInfoPage();

  @override
  Widget build(BuildContext context) {
    const rows = <(String, String)>[
      ('Build', 'Flutter migration - WP-000 bootstrap (debug)'),
      ('Android package', SarimFirebaseOptions.androidPackage),
      ('Firebase project', SarimFirebaseOptions.projectId),
      ('Firebase app id', SarimFirebaseOptions.androidAppId),
    ];
    return Scaffold(
      appBar: AppBar(title: const Text('Sarim (Flutter debug)')),
      body: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          for (final (label, value) in rows)
            ListTile(
              dense: true,
              title: Text(label),
              subtitle: SelectableText(value),
            ),
        ],
      ),
    );
  }
}
