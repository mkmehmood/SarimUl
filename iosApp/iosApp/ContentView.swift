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
    let config = loadFirebaseConfig()
    return MainViewControllerKt.MainViewController(
      firebaseApiKey: config.apiKey,
      firebaseProjectId: config.projectId
    )
  }

  func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

private func loadFirebaseConfig() -> (apiKey: String, projectId: String) {
  if let url = Bundle.main.url(forResource: "GoogleService-Info", withExtension: "plist"),
     let data = try? Data(contentsOf: url),
     let plist = try? PropertyListSerialization.propertyList(from: data, format: nil) as? [String: Any] {
    let key = (plist["API_KEY"] as? String) ?? ""
    let proj = (plist["PROJECT_ID"] as? String) ?? ""
    if !key.isEmpty && !proj.isEmpty {
      return (key, proj)
    }
  }
  let info = Bundle.main.infoDictionary
  let key = (info?["SARIM_FIREBASE_API_KEY"] as? String) ?? ""
  let proj = (info?["SARIM_FIREBASE_PROJECT_ID"] as? String) ?? ""
  return (key, proj)
}
