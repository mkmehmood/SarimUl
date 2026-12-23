import 'package:sarim_core/sarim_core.dart';
import 'package:test/test.dart';

void main() {
  test('sarim_core workspace is wired', () {
    expect(sarimCoreWorkspaceVersion, isNotEmpty);
  });
}
