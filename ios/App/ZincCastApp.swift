import SwiftUI
import ZincCore
import ZincCastKit

@main
struct ZincCastApp: App {
    var body: some Scene {
        WindowGroup { FirstProof() }
    }
}

/// Only for the first proof: the core starts, finds the made-up TV and plays a file on it.
struct FirstProof: View {
    @State private var lines: [String] = []

    var body: some View {
        VStack(alignment: .leading) {
            Text("Zinc Cast core \(coreVersion())").font(.headline)
            ForEach(lines, id: \.self) { Text($0).font(.footnote.monospaced()) }
        }
        .task { await run() }
    }

    private func say(_ s: String) { lines.append(s); NSLog("PROOF %@", s) }

    private func run() async {
        do {
            let engine = try ZincEngine()
            say("engine started")
            await TVFinder.search(first: []) { location in
                do { _ = try await engine.addRenderer(location: location) } catch { NSLog("PROOF refused %@", "\(error)") }
            }
            for r in engine.renderers() { say("TV \(r.name)") }
            guard let tv = engine.renderers().first, let path = ProcessInfo.processInfo.environment["ZINC_FILE"] else { return say("nothing to do") }
            _ = try await engine.selectRenderer(id: tv.id)
            let file = try FileHandle(forReadingFrom: URL(fileURLWithPath: path))
            let owned = try OwnedFile.adopt(fd: dup(file.fileDescriptor))
            let url = try await engine.shareFile(file: owned, mime: "video/mp4", fileName: "Film.mp4")
            try await engine.cast(url: url, title: "Film")
            say("cast")
            for _ in 0..<20 {
                try await Task.sleep(for: .seconds(1))
                let s = try await engine.refreshStatus()
                if s.state == .playing, s.positionMs >= 3000 { say("playing at \(s.positionMs / 1000) s"); return }
            }
            say("not playing")
        } catch { say("failed: \(error)") }
    }
}
