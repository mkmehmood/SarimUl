import 'package:flutter_test/flutter_test.dart';
import 'package:sarim_ui/sarim_ui.dart';

void main() {
  test('sarim_ui workspace is wired', () {
    expect(sarimUiWorkspaceVersion, isNotEmpty);
  });
}
