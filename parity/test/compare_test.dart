import 'package:sarim_parity/canonicalize.dart';
import 'package:sarim_parity/compare.dart';
import 'package:test/test.dart';

void main() {
  group('compareJson', () {
    test('equal structures have no mismatches', () {
      expect(compareJson({'a': [1, 2.5, 'x', null]}, {'a': [1, 2.5, 'x', null]}), isEmpty);
    });
    test('exact numbers by default, tolerance when declared', () {
      expect(compareJson(0.1 + 0.2, 0.3), isNotEmpty);
      expect(compareJson(0.1 + 0.2, 0.3, tolerance: 1e-9), isEmpty);
    });
    test('int and double with the same value are equal', () {
      expect(compareJson(5, 5.0), isEmpty);
    });
    test('missing and unexpected keys are reported, null is not absent', () {
      expect(compareJson({'a': 1}, {}).single.reason, 'missing key');
      expect(compareJson({}, {'a': 1}).single.reason, 'unexpected key');
      expect(compareJson({'a': null}, {}), isNotEmpty);
    });
    test('list order matters unless the path is unordered', () {
      expect(compareJson([1, 2], [2, 1]), isNotEmpty);
      expect(compareJson({'x': [1, 2]}, {'x': [2, 1]}, unorderedPaths: {r'$.x'}), isEmpty);
    });
    test('type differences are reported', () {
      expect(compareJson('1', 1).single.reason, 'type differs');
    });
  });

  group('canonicalize', () {
    test('equal ids get equal placeholders by first appearance', () {
      final out = canonicalize({
        'sale': {'id': '123e4567-e89b-12d3-a456-426614174000', 'ledgerId': 'abc'},
        'ledger': {'id': 'abc', 'saleId': '123e4567-e89b-12d3-a456-426614174000'},
      }, mintedIds: {'abc'});
      expect(out, {
        'sale': {'id': 'id#1', 'ledgerId': 'id#2'},
        'ledger': {'id': 'id#2', 'saleId': 'id#1'},
      });
    });
    test('timestamp keys are masked unless kept', () {
      expect(canonicalize({'updatedAt': 5, 'dateEpoch': 7}), {'updatedAt': 'ts#', 'dateEpoch': 7});
      expect(canonicalize({'updatedAt': 5}, keepKeys: {'updatedAt'}), {'updatedAt': 5});
    });
  });
}
