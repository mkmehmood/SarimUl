import 'package:flutter_test/flutter_test.dart';
import 'package:sarim_app/app.dart';
import 'package:sarim_app/firebase_options.dart';

void main() {
  testWidgets('shows the Firebase config the build was made with', (tester) async {
    await tester.pumpWidget(const SarimApp());
    expect(find.text('Sarim (Flutter debug)'), findsOneWidget);
    expect(find.text(SarimFirebaseOptions.projectId), findsOneWidget);
    expect(find.text(SarimFirebaseOptions.androidPackage), findsOneWidget);
  });
}
