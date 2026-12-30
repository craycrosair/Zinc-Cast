import SwiftUI

@main
struct ZincCastApp: App {
    init() {
        #if DEBUG
        if let from = ProcessInfo.processInfo.environment["ZINC_SAMPLES"] { // the tests' own videos
            for f in (try? FileManager.default.contentsOfDirectory(at: URL(fileURLWithPath: from), includingPropertiesForKeys: nil)) ?? [] {
                try? FileManager.default.copyItem(at: f, to: URL.documentsDirectory.appending(path: f.lastPathComponent))
            }
        }
        #endif
    }
    var body: some Scene { WindowGroup { Root() } }
}
