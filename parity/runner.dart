import 'dart:convert';
import 'dart:io';

import 'package:sarim_parity/compare.dart';
import 'package:sarim_parity/registry.dart';

/// Replays golden fixtures: `dart run runner.dart [--suite pattern] [--dir fixtures] [--require-cases]`.
/// Exit code 0 only if every selected case passes. A case without a registered handler counts as a failure
/// (zero skipped cases is a gate rule).
Future<void> main(List<String> args) async {
  var suite = '*';
  var dir = 'fixtures';
  var requireCases = false;
  for (var i = 0; i < args.length; i++) {
    switch (args[i]) {
      case '--suite':
        suite = args[++i];
      case '--dir':
        dir = args[++i];
      case '--require-cases':
        requireCases = true;
      case '--wp':
        i++; // informational: the work package that owns the suites
    }
  }
  final matcher = RegExp('^${RegExp.escape(suite).replaceAll(r'\*', '.*')}\$');
  final root = Directory(dir);
  final files = root.existsSync()
      ? (root.listSync(recursive: true).whereType<File>().where((f) => f.path.endsWith('.json')).toList()
        ..sort((a, b) => a.path.compareTo(b.path)))
      : <File>[];
  var passed = 0, failed = 0;
  final perSuite = <String, List<int>>{};
  for (final f in files) {
    final fx = jsonDecode(await f.readAsString()) as Map<String, dynamic>;
    final name = fx['suite'] as String;
    if (name.startsWith('_') || !matcher.hasMatch(name)) continue;
    final counts = perSuite.putIfAbsent(name, () => [0, 0]);
    final handler = parityHandlers[name];
    if (handler == null) {
      failed++;
      counts[1]++;
      stdout.writeln('FAIL ${fx['case']} [$name]: no handler registered');
      continue;
    }
    final cmp = (fx['compare'] as Map<String, dynamic>?) ?? const {};
    try {
      final actual = jsonDecode(jsonEncode(handler(fx['input'])));
      final diffs = compareJson(
        fx['expected'],
        actual,
        tolerance: ((cmp['tolerance'] ?? 0) as num).toDouble(),
        unorderedPaths: {...?(cmp['unordered_paths'] as List?)?.cast<String>()},
      );
      if (diffs.isEmpty) {
        passed++;
        counts[0]++;
      } else {
        failed++;
        counts[1]++;
        stdout.writeln('FAIL ${fx['case']} [$name]: ${diffs.first}');
      }
    } catch (e) {
      failed++;
      counts[1]++;
      stdout.writeln('FAIL ${fx['case']} [$name]: threw $e');
    }
  }
  for (final e in perSuite.entries) {
    stdout.writeln('${e.key.padRight(44)} pass=${e.value[0]} fail=${e.value[1]}');
  }
  stdout.writeln('parity: $passed passed, $failed failed, ${passed + failed} cases');
  if (failed > 0 || (requireCases && passed + failed == 0)) exit(1);
}
