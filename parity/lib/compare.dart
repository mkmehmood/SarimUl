import 'dart:convert';

/// One difference between an expected and an actual JSON value.
class Mismatch {
  Mismatch(this.path, this.expected, this.actual, this.reason);
  final String path;
  final Object? expected;
  final Object? actual;
  final String reason;

  @override
  String toString() =>
      '$path: $reason (expected ${jsonEncode(expected)}, actual ${jsonEncode(actual)})';
}

/// Deep comparison used by the parity runner (docs/flutter/PARITY.md section 2).
///
/// Numbers compare with `==` unless [tolerance] > 0 (then `|a-b| <= tolerance`). Lists keep order except at the
/// paths in [unorderedPaths], which compare as multisets. Map key sets must be equal (absent is not null).
List<Mismatch> compareJson(
  Object? expected,
  Object? actual, {
  double tolerance = 0.0,
  Set<String> unorderedPaths = const {},
  String path = r'$',
}) {
  final out = <Mismatch>[];
  void walk(Object? e, Object? a, String p) {
    if (e is Map && a is Map) {
      for (final k in e.keys) {
        if (!a.containsKey(k)) {
          out.add(Mismatch('$p.$k', e[k], null, 'missing key'));
        } else {
          walk(e[k], a[k], '$p.$k');
        }
      }
      for (final k in a.keys) {
        if (!e.containsKey(k)) out.add(Mismatch('$p.$k', null, a[k], 'unexpected key'));
      }
    } else if (e is List && a is List) {
      if (e.length != a.length) {
        out.add(Mismatch(p, e.length, a.length, 'list length differs'));
        return;
      }
      if (unorderedPaths.contains(p)) {
        final expSorted = e.map(jsonEncode).toList()..sort();
        final actSorted = a.map(jsonEncode).toList()..sort();
        for (var i = 0; i < expSorted.length; i++) {
          if (expSorted[i] != actSorted[i]) {
            out.add(Mismatch(p, jsonDecode(expSorted[i]), jsonDecode(actSorted[i]), 'multiset differs'));
            break;
          }
        }
      } else {
        for (var i = 0; i < e.length; i++) {
          walk(e[i], a[i], '$p[$i]');
        }
      }
    } else if (e is num && a is num) {
      final same = tolerance > 0 ? (e - a).abs() <= tolerance : e == a;
      if (!same) out.add(Mismatch(p, e, a, 'number differs'));
    } else if (e != a) {
      out.add(Mismatch(p, e, a, e.runtimeType == a.runtimeType ? 'value differs' : 'type differs'));
    }
  }

  walk(expected, actual, path);
  return out;
}
