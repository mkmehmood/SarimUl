import 'package:sarim_pdf/sarim_pdf.dart';
import 'package:test/test.dart';

void main() {
  test('sarim_pdf workspace is wired', () {
    expect(sarim_pdfWorkspaceVersion, isNotEmpty);
  });
}
