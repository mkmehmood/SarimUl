import BackgroundTasks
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
    BGTaskScheduler.shared.register(forTaskWithIdentifier: iOSApp.refreshTaskId, using: nil) { task in
      iOSApp.handleRefresh(task as! BGAppRefreshTask)
    }
  }

  // Periodic background wake-up (iOS decides the exact time, roughly every 15+ minutes): sync, pull, buyer-insight alerts.
  static let refreshTaskId = "com.gullzubair.sarim.refresh"

  static func scheduleRefresh() {
    let request = BGAppRefreshTaskRequest(identifier: refreshTaskId)
    request.earliestBeginDate = Date(timeIntervalSinceNow: 15 * 60)
    try? BGTaskScheduler.shared.submit(request)
  }

  static func handleRefresh(_ task: BGAppRefreshTask) {
    scheduleRefresh()
    var finished = false
    let finish: (Bool) -> Void = { ok in
      DispatchQueue.main.async {
        if !finished { finished = true; task.setTaskCompleted(success: ok) }
      }
    }
    task.expirationHandler = { finish(false) }
    let config = loadFirebaseConfig()
    MainViewControllerKt.runIosBackgroundRefresh(
      firebaseApiKey: config.apiKey,
      firebaseProjectId: config.projectId,
      completion: { finish(true) }
    )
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
            iOSApp.scheduleRefresh()
          default:
            break
          }
        }
    }
  }
}
