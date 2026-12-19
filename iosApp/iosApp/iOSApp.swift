import Network
import SwiftUI
import SarimShared

@main
struct iOSApp: App {
  private let pathMonitor = NWPathMonitor()
  private let monitorQueue = DispatchQueue(label: "com.example.sarim.network")

  init() {
    IosCryptoRegistry.shared.bridge = AppleCryptoBridge()
    pathMonitor.pathUpdateHandler = { path in
      let online = path.status == .satisfied
      DispatchQueue.main.async {
        IosNetworkBridge.shared.updateReachable(online: online)
      }
    }
    pathMonitor.start(queue: monitorQueue)
  }

  var body: some Scene {
    WindowGroup {
      ContentView()
    }
  }
}
