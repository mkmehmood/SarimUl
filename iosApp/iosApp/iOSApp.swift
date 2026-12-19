import SwiftUI
import SarimShared

@main
struct iOSApp: App {
  init() {
    IosCryptoRegistry.shared.bridge = AppleCryptoBridge()
    IosHttpRegistry.shared.bridge = AppleHttpBridge()
  }

  var body: some Scene {
    WindowGroup {
      ContentView()
    }
  }
}
