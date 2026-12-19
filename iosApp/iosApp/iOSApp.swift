import Network
import SwiftUI
import SarimShared

@main
struct iOSApp: App {
  @Environment(\.scenePhase) private var scenePhase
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
        .onOpenURL { url in
          IosLifecycleBridge.shared.openUrl(url: url.absoluteString)
        }
        .onChange(of: scenePhase) { newPhase in
          switch newPhase {
          case .active:
            IosLifecycleBridge.shared.onSceneActive()
          case .background:
            IosLifecycleBridge.shared.onSceneBackground()
          default:
            break
          }
        }
    }
  }
}
