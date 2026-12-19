import SwiftUI
import UIKit
import SarimShared

struct ContentView: View {
  var body: some View {
    ComposeView()
      .ignoresSafeArea(.all)
  }
}

private struct ComposeView: UIViewControllerRepresentable {
  func makeUIViewController(context: Context) -> UIViewController {
    MainViewControllerKt.MainViewController(viewModel: nil, onLogout: {})
  }

  func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}
