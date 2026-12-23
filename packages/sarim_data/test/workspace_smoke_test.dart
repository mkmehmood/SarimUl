import 'package:sarim_data/sarim_data.dart';
import 'package:test/test.dart';

void main() {
  test('sarim_data workspace is wired', () {
    expect(sarim_dataWorkspaceVersion, isNotEmpty);
  });
}
