import SwiftUI
import ZincCastKit
import ZincCore

/// The remote: what is on the TV above, the round dial below, within reach of one thumb.
struct RemoteSheet: View {
    private let c = Casting.shared
    @State private var scrub: Int64?
    @State private var preview: UIImage?
    @State private var previews: Previews?
    @State private var more = false
    @State private var picking: Pick?
    @State private var glow = Color.zGlow
    @State private var picture: UIImage?
    @State private var level: Int?
    enum Pick: String, Identifiable { case subtitles, sound, channels; var id: String { rawValue } }
    @Environment(\.dismiss) private var dismiss
    @Environment(\.verticalSizeClass) private var height

    var body: some View {
        TimelineView(.periodic(from: .now, by: 0.5)) { _ in
            if height == .compact { HStack(spacing: 24) { VStack(spacing: 8) { head; art; words; time }; dial }.padding(.horizontal, 24).padding(.vertical, 10) }
            else { VStack(spacing: 10) { head; art; words; notices; time; Spacer(minLength: 0); dial.padding(.bottom, 8) }.padding(.horizontal, 22).padding(.top, 20) }
        }
        .background { LinearGradient(colors: [glow.opacity(0.10), glow.opacity(0.42), glow.opacity(0.28)], startPoint: .top, endPoint: .bottom).ignoresSafeArea().animation(.easeInOut(duration: 0.6), value: glow) }
        .zincSheet([.large])
        .sheet(isPresented: $more) { RemoteMore() }
        .sheet(item: $picking) { p in switch p { case .subtitles: TVSubtitles(); case .sound: TVSound(); case .channels: TVChannelList() } }
        .task(id: c.item?.id) { await load() }
        .onChange(of: c.item == nil) { _, gone in if gone { dismiss() } }
    }

    private func load() async {
        preview = nil; previews = nil; picture = nil
        guard let i = c.item else { return }
        if i.kind == .photo { picture = await Album.picture(String(i.id.dropFirst(8)), side: 700) }
        else if i.kind == .song, let s = Music.shared.song { picture = await Music.shared.cover(s, side: 600) }
        else if i.isLocal {
            picture = await Thumbs.shared.video(i.id)
            if let f = try? await Library.shared.open(i.id) {
                if let film = c.film, film.isMatroska, let b = try? FileBytes(url: f.url), let p = await Task.detached(operation: { FilmPackager(film, b) }).value { previews = Previews(p) } else { previews = Previews(.init(url: f.url)) }
            }
        } else if i.kind == .channel, let l = c.channels.current?.logoURL { picture = await Thumbs.shared.web(l) }
        glow = picture?.mood ?? .zGlow
    }

    private var head: some View {
        HStack(alignment: .top) {
            VStack(alignment: .leading, spacing: 3) {
                Text(c.tvName ?? "TV").font(.z(21, .bold, relativeTo: .title2)).lineLimit(1).accessibilityAddTraits(.isHeader)
                HStack(spacing: 7) { Circle().fill(says.1).frame(width: 8, height: 8); Text(says.0).font(.z(13.5, .semibold, relativeTo: .footnote)).foregroundStyle(says.1) }.accessibilityElement(children: .combine).accessibilityIdentifier("remote.state")
            }
            Spacer()
            Button { dismiss() } label: { Icon("x", 22).foregroundStyle(Color.zInk).frame(width: 44, height: 44) }.accessibilityLabel("Close")
        }
    }

    private var says: (String, Color) {
        if let w = c.changing { return (w + "…", .zInk2) }
        if c.connecting != nil { return ("Connecting…", .zInk2) }
        if c.lost { return ("Connection lost", .zWarn) }
        if c.busy { return ("Buffering…", .zInk2) }
        if c.finished { return ("Finished", .zInk2) }
        if c.plays { return (c.item?.kind == .channel ? "Live" : "Playing", .zHotText) }
        return (c.press.pausedByTV ? "Paused on the TV itself" : "Paused", .zWarn)
    }

    private var art: some View {
        ZStack {
            Color.zTile
            if let i = scrub != nil ? preview ?? picture : picture { Image(uiImage: i).resizable().aspectRatio(contentMode: c.item?.kind == .channel || c.item?.kind == .photo ? .fit : .fill).padding(c.item?.kind == .channel ? 24 : 0) } else { Icon(c.item?.kind == .channel ? "live" : c.item?.kind == .song ? "music" : "tv", 34).foregroundStyle(Color.zInk3) }
        }
        .overlay(alignment: .bottomLeading) { if let scrub { Text(clock(scrub)).font(.z(30, .bold)).monospacedDigit().foregroundStyle(.white).shadow(color: .black, radius: 8).padding(14) } }
        .overlay(alignment: .trailing) { if let level { Level(value: level).padding(12).transition(.opacity) } }
        .frame(maxWidth: .infinity, minHeight: 60, maxHeight: height == .compact ? 130 : 230).clipShape(RoundedRectangle(cornerRadius: 18)).overlay(RoundedRectangle(cornerRadius: 18).strokeBorder(Color.white.opacity(0.1), lineWidth: 0.8))
        .layoutPriority(-1).accessibilityHidden(true)
    }

    private var words: some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text(c.item?.title ?? "").font(.z(18.5, .bold, relativeTo: .title3)).lineLimit(2).fixedSize(horizontal: false, vertical: true)
                Text(line).font(.zSmall).foregroundStyle(Color.zInk2).lineLimit(1)
            }
            Spacer(minLength: 8)
            if let i = c.item, i.kind == .video, let n = Following.after(i), !c.lost { Button { c.begin(n) } label: { Label { Text("Next") } icon: { Icon("next", 18) }.font(.z(15, .semibold)).padding(.horizontal, 16).frame(height: 46).background(Color.zControl, in: Capsule()) }.buttonStyle(Press()).accessibilityLabel("Play next: \(n.title)") }
        }
    }

    private var line: String {
        guard let i = c.item else { return "" }
        switch i.kind {
        case .channel: return c.channels.current.flatMap { Live.shared.now($0)?.title } ?? "Live TV"
        case .song: return Music.shared.song?.artist ?? ""
        case .photo: return Album.shared.show.map { "\($0.index + 1) of \($0.order.count)" } ?? ""
        case .video: return i.isLocal ? "From this iPhone" : URL(string: i.id)?.host ?? ""
        }
    }

    @ViewBuilder private var notices: some View {
        if c.lost { notice("wifioff", "\(c.tvName ?? "The TV") stopped responding. Zinc Cast keeps trying for ten minutes. Is the TV switched on and on this Wi-Fi?", .zWarn); actions("Try now") }
        else if c.stalled { notice("warn", "\(c.tvName ?? "The TV") has been buffering for a while. It may not support this video.", .zWarn); actions("Try again") }
        else if c.finished { actions("Play again") }
        if let n = c.note { notice("info", n, .zInk2) }
    }
    private func notice(_ icon: String, _ text: String, _ colour: Color) -> some View {
        HStack(alignment: .top, spacing: 10) { Icon(icon, 18).foregroundStyle(colour); Text(text).font(.z(14.5)); Spacer(minLength: 0) }.padding(12).background(Color.zRaised.opacity(0.8), in: RoundedRectangle(cornerRadius: 16))
    }
    private func actions(_ first: String) -> some View {
        HStack(spacing: 8) {
            Button(first) { c.again() }.buttonStyle(BigButton())
            if c.item?.kind == .video || c.item?.kind == .channel { Button { toPhone() } label: { Text("On this iPhone") }.buttonStyle(BigButton(kind: .quiet)) }
        }
    }
    private func toPhone() { if let (p, at) = c.toPhone() { dismiss(); Task { try? await Task.sleep(for: .milliseconds(400)); Player.shared.open(p, at: at) } } }

    private var canMove: Bool { c.length != nil && !c.finished && !c.lost && c.item?.kind != .channel && c.item?.kind != .photo }

    @ViewBuilder private var time: some View {
        if canMove, let d = c.length {
            let at = scrub ?? c.position()
            VStack(spacing: 2) {
                Bar(part: Double(at) / Double(d)) { p in move(Int64(p * Double(d))) } done: { take() }
                HStack {
                    Text(clock(at)); Spacer()
                    if !Choices.shared.dialTurned { Text("Turn the circle to move") }
                    Spacer(); Text("−" + clock(d - at))
                }
                .font(.z(13, .medium, relativeTo: .footnote)).monospacedDigit().foregroundStyle(Color.zInk2)
            }
        } else if c.item?.kind == .channel, let ch = c.channels.current, let p = Live.shared.now(ch) {
            VStack(spacing: 6) {
                HowFar(part: Double(nowMs() - p.startMs) / Double(max(1, p.endMs - p.startMs)))
                HStack { Text(Date(timeIntervalSince1970: Double(p.startMs) / 1000), style: .time); Spacer(); if let n = Live.shared.next(ch) { Text("Next: \(n.title)").lineLimit(1) } }.font(.z(13, .medium, relativeTo: .footnote)).foregroundStyle(Color.zInk2)
            }
            .padding(.vertical, 8)
        }
    }

    private func move(_ to: Int64) {
        scrub = min(max(0, to), c.length ?? 0)
        guard let previews, let at = scrub else { return }
        Task { if let i = await previews.picture(at: at), scrub != nil { preview = i } }
    }
    private func take() { if let s = scrub { c.seek(s) }; scrub = nil; preview = nil }

    private var dial: some View {
        let live = c.item?.kind == .channel, photo = c.item?.kind == .photo, volume = c.volume != nil && !c.lost, moves = canMove && c.changing == nil
        var k: [DialGeometry.Key: Dial.Key] = [
            .up: .init(icon: "plus", label: "Volume", says: "Volume up", enabled: volume), .down: .init(icon: "minus", label: nil, says: "Volume down", enabled: volume),
            .bottomLeft: .init(icon: "more", label: "More", says: "More"), .bottomRight: .init(icon: "stop", label: "Stop", says: "Stop casting", danger: true),
        ]
        if live {
            k[.left] = .init(icon: "prev", label: nil, says: "Previous channel", enabled: c.channels.canStep); k[.right] = .init(icon: "next", label: nil, says: "Next channel", enabled: c.channels.canStep)
            k[.topLeft] = .init(icon: "list", label: "Channels", says: "Channels", enabled: c.channels.canStep)
            k[.topRight] = .init(icon: "refresh", label: "Last", says: c.channels.lastChannel.map { "Back to \($0.name)" } ?? "Last channel", enabled: c.channels.lastChannel != nil)
        } else if photo || c.item?.kind == .song {
            k[.left] = .init(icon: "prev", label: nil, says: "Previous"); k[.right] = .init(icon: "next", label: nil, says: "Next")
        } else {
            k[.left] = .init(icon: "back10", label: nil, says: "Back 10 seconds", enabled: moves); k[.right] = .init(icon: "fwd10", label: nil, says: "Forward 10 seconds", enabled: moves)
            let s = TVTracks.subtitle(c), a = TVTracks.sound(c)
            k[.topLeft] = .init(icon: "subtitles", label: s ?? "Subtitles", says: "Subtitles: \(s ?? "off"). Change", on: s != nil, enabled: c.item?.kind == .video)
            k[.topRight] = .init(icon: "music", label: a ?? "Audio", says: "Audio: \(a ?? "as the TV chooses"). Change", enabled: TVTracks.hasSound(c))
        }
        return Dial(keys: k, progress: moves ? c.length.map { Double(scrub ?? c.position()) / Double($0) } : nil, playing: photo ? Album.shared.show?.playing == true : c.plays, busy: c.busy || c.waiting, coreEnabled: !c.lost) { key in
            switch key {
            case .core: photo ? Album.shared.toggle() : c.item?.kind == .song ? Music.shared.set(playing: !c.plays) : c.toggle()
            case .up, .down: c.volume(by: key == .up ? 1 : -1); show(level: c.volume)
            case .left, .right:
                let by = key == .right ? 1 : -1
                if live { c.channel(by) } else if photo { Album.shared.step(by) } else if c.item?.kind == .song { by > 0 ? Music.shared.next() : Music.shared.previous() } else { c.skip(Int64(by) * 10_000) }
            case .topLeft: picking = live ? .channels : .subtitles
            case .topRight: if live { c.channel(0) } else { picking = .sound }
            case .bottomLeft: more = true
            case .bottomRight: if photo { Album.shared.stop() } else if c.item?.kind == .song { Music.shared.stop() } else { c.stop() }
            }
        } turnBegins: {
            guard moves else { return false }
            scrub = c.position(); Choices.shared.dialTurned = true
            return true
        } turned: { by in if let s = scrub, let d = c.length { move(s + DialGeometry.moved(degrees: by, durationMs: d)) } }
        turnEnds: { ok in if ok { take() } else { scrub = nil } }
    }

    private func show(level v: Int?) {
        withAnimation(.easeOut(duration: 0.12)) { level = v }
        Task { try? await Task.sleep(for: .seconds(1.4)); if level == v { withAnimation { level = nil } } }
    }
}

private struct Level: View {
    let value: Int
    var body: some View {
        VStack(spacing: 6) {
            Text("\(value)").font(.z(14, .bold)).monospacedDigit()
            GeometryReader { g in ZStack(alignment: .bottom) { Capsule().fill(.white.opacity(0.2)); Capsule().fill(Color.zHot).frame(height: g.size.height * CGFloat(value) / 100) } }.frame(width: 8)
        }
        .foregroundStyle(.white).padding(8).background(.black.opacity(0.55), in: RoundedRectangle(cornerRadius: 14))
    }
}

/// A time bar that is easy to hold.
struct Bar: View {
    let part: Double
    let moved: (Double) -> Void, done: () -> Void
    @State private var held = false
    var body: some View {
        GeometryReader { g in
            let w = max(1, g.size.width), p = min(1, max(0, part.isFinite ? part : 0))
            ZStack(alignment: .leading) {
                Capsule().fill(Color.white.opacity(0.2)).frame(height: held ? 7 : 4)
                Capsule().fill(Color.zHot).frame(width: w * p, height: held ? 7 : 4)
                Circle().fill(Color.zHot).frame(width: held ? 24 : 16, height: held ? 24 : 16).offset(x: w * p - (held ? 12 : 8))
            }
            .frame(maxHeight: .infinity).contentShape(Rectangle()).animation(.easeOut(duration: 0.12), value: held)
            .gesture(DragGesture(minimumDistance: 0).onChanged { held = true; moved(min(1, max(0, $0.location.x / w))) }.onEnded { _ in held = false; done() })
        }
        .frame(height: 36)
        .accessibilityElement().accessibilityLabel("Playback position").accessibilityValue("\(Int(part * 100)) percent")
        .accessibilityAdjustableAction { d in moved(min(1, max(0, part + (d == .increment ? 0.02 : -0.02)))); done() }
    }
}

extension UIImage {
    /// The colour that a picture lights the page with.
    var mood: Color? {
        guard let small = preparingThumbnail(of: CGSize(width: 12, height: 8))?.cgImage else { return nil }
        var px = [UInt8](repeating: 0, count: 12 * 8 * 4)
        guard let x = CGContext(data: &px, width: 12, height: 8, bitsPerComponent: 8, bytesPerRow: 48, space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return nil }
        x.draw(small, in: CGRect(x: 0, y: 0, width: 12, height: 8))
        var r = 0.0, g = 0.0, b = 0.0, all = 0.0
        for i in stride(from: 0, to: px.count, by: 4) {
            let c = [Double(px[i]), Double(px[i + 1]), Double(px[i + 2])], top = c.max()!, w = 0.05 + (top > 0 ? (top - c.min()!) / top : 0) * top / 255 // the colours, not the dark around them
            r += c[0] * w; g += c[1] * w; b += c[2] * w; all += w
        }
        var h: CGFloat = 0, s: CGFloat = 0, v: CGFloat = 0, a: CGFloat = 0
        UIColor(red: r / all / 255, green: g / all / 255, blue: b / all / 255, alpha: 1).getHue(&h, saturation: &s, brightness: &v, alpha: &a)
        return Color(hue: h, saturation: s, brightness: 0.6)
    }
}

/// The sounds and subtitles of what is on the TV.
@MainActor enum TVTracks {
    static func subtitle(_ c: Casting) -> String? {
        guard let i = c.item, i.kind == .video else { return nil }
        if let f = SubtitleFiles.shared.chosen(i.id) { return f.language.flatMap(Languages.name) ?? f.label }
        return c.film?.subtitle(memory: Shelf.shared.memory[i.id], preferred: Shelf.shared.memory.textLanguage)?.title
    }
    static func sound(_ c: Casting) -> String? {
        guard let i = c.item else { return nil }
        if let f = c.film, f.sounds.count > 1 { return (f.sound(memory: Shelf.shared.memory[i.id], preferred: Shelf.shared.memory.audioLanguages) ?? f.sounds.first)?.title }
        if let l = c.choices?.sounds, l.count > 1 { return (l.first { $0.name == c.wished.sound } ?? l.first(where: \.isDefault) ?? l.first)?.label }
        return nil
    }
    static func hasSound(_ c: Casting) -> Bool { (c.film?.sounds.count ?? 0) > 1 || (c.choices?.sounds.count ?? 0) > 1 || (c.choices?.qualities.count ?? 0) > 1 }
}

extension StreamSound {
    var label: String {
        let l = language.flatMap(Languages.name), n = name.trimmingCharacters(in: .whitespaces)
        guard let l else { return n.isEmpty ? "Unknown language" : n }
        return n.isEmpty || n.lowercased() == l.lowercased() || n.lowercased() == language?.lowercased() ? l : "\(l) · \(n)"
    }
}

private struct TVSubtitles: View {
    private let c = Casting.shared
    @State private var missing = false
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        if let i = c.item {
            let file = SubtitleFiles.shared.chosen(i.id), own = c.film?.subtitle(memory: Shelf.shared.memory[i.id], preferred: Shelf.shared.memory.textLanguage)
            SheetPage(title: "Subtitles") {
                Row(title: "Off", on: file == nil && own == nil) { choose(i.id, .off, nil) }
                ForEach(c.film?.subtitles ?? []) { t in Row(title: t.title, detail: "In the video" + (t.isText ? "" : ", as pictures"), on: file == nil && own?.number == t.number) { choose(i.id, .embedded(language: t.language, label: t.title), t) } }
                ForEach(SubtitleFiles.shared.list(i.id)) { f in Row(title: f.label, detail: "Your file", on: file == f) { choose(i.id, .imported(f.id), nil) } }
                ForEach(i.subtitles, id: \.self) { s in Row(title: s.label, detail: "From the website") { Task { do { try await SubtitleFiles.shared.fetch(s, for: i.id); dismiss(); c.change("Changing the subtitles") {} } catch { c.say((error as? Trouble)?.text ?? "These subtitles can't be loaded.") } } } }
                Row(icon: "info", title: "Missing, or not in time?", detail: "Add a file, search online, move the timing", end: "chevright") { missing = true }.padding(.top, 8)
                Text("Kept for this video, also after you close the app.").font(.zSmall).foregroundStyle(Color.zInk2).padding(14)
            }
            .zincSheet().sheet(isPresented: $missing) { MissingSubtitles(item: i, onTV: true) }
        }
    }
    private func choose(_ id: String, _ s: SubtitleChoice, _ t: Film.Track?) {
        dismiss()
        c.change("Changing the subtitles") {
            Shelf.shared.memory.change(id, now: nowMs()) { $0.subtitle = s; $0.textID = t.map { "\($0.number)" } }
            Shelf.shared.memory.prefer(text: t?.language)
        }
    }
}

private struct TVSound: View {
    private let c = Casting.shared
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        if let i = c.item {
            SheetPage(title: c.film == nil ? "Language and quality" : "Audio") {
                if let f = c.film {
                    let now = f.sound(memory: Shelf.shared.memory[i.id], preferred: Shelf.shared.memory.audioLanguages)
                    ForEach(f.sounds) { t in
                        Row(title: t.title, detail: t.detail + (t.codec?.isSilentOnMostTVs == true ? " · silent on most TVs" : ""), on: now?.number == t.number) {
                            dismiss()
                            c.change("Changing the sound") { Shelf.shared.memory.change(i.id, now: nowMs()) { $0.audioID = "\(t.number)"; $0.audioLanguage = t.language }; if let l = t.language { Shelf.shared.memory.prefer(audio: l) } }
                        }
                    }
                }
                if let l = c.choices {
                    if l.sounds.count > 1 { ForEach(l.sounds, id: \.self) { s in Row(title: s.label, on: c.wished.sound.map { $0 == s.name } ?? s.isDefault) { dismiss(); c.want(sound: s.name.isEmpty ? s.language : s.name) } } }
                    if l.qualities.count > 1 {
                        Heading(text: "Quality").padding(.horizontal, 14).padding(.top, 10)
                        Row(title: "Automatic", on: c.wished.bandwidth == nil) { dismiss(); c.want(bandwidth: nil) }
                        ForEach(l.qualities, id: \.self) { q in Row(title: q.height.map { "\($0)p" } ?? String(format: "%.1f Mbit/s", Double(q.bandwidth) / 1e6), on: c.wished.bandwidth == q.bandwidth) { dismiss(); c.want(bandwidth: q.bandwidth) } }
                    }
                }
            }
            .zincSheet()
        }
    }
}

private struct TVChannelList: View {
    private let c = Casting.shared
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        VStack(spacing: 0) {
            SheetHead(title: "Channels")
            ScrollViewReader { r in
                ScrollView { LazyVStack(spacing: 2) { ForEach(c.channels.list) { ch in Row(title: ch.name, detail: Live.shared.now(ch)?.title ?? ch.group, on: ch.streamURL == c.channels.current?.streamURL) { dismiss(); c.play(ch, from: c.channels.list, favourites: Live.shared.favourites) }.id(ch.id) } }.padding(.horizontal, 10) }
                    .onAppear { r.scrollTo(c.channels.current?.id, anchor: .center) }
            }
        }
        .zincSheet()
    }
}

/// What few people need from the remote.
private struct RemoteMore: View {
    private let c = Casting.shared
    @State private var sleep = false
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        SheetPage(title: "More") {
            if let v = c.volume {
                HStack(spacing: 12) {
                    Button { c.set(muted: !(c.muted ?? false)) } label: { Icon(c.muted == true ? "mute" : "volume", 22).foregroundStyle(c.muted == true ? Color.zHot : .zInk).frame(width: 46, height: 46) }.disabled(c.muted == nil).accessibilityLabel(c.muted == true ? "Unmute the TV" : "Mute the TV")
                    Slider(value: Binding(get: { Double(v) }, set: { c.set(volume: Int($0)) }), in: 0...100, step: 1).accessibilityLabel("TV volume")
                    Text("\(v)").font(.z(15, .semibold)).monospacedDigit().frame(width: 36)
                }
                .padding(.horizontal, 12).padding(.bottom, 8)
            }
            if c.item?.kind == .video || c.item?.kind == .channel { Row(icon: "phone", title: "Watch on this iPhone", detail: "From the same place") { if let (p, at) = c.toPhone() { Stage.shared.sheet = nil; Task { try? await Task.sleep(for: .milliseconds(700)); Player.shared.open(p, at: at) } } } }
            Row(icon: "tv", title: "Another TV") { Stage.shared.open(.tvs) }
            Row(icon: "clock", title: "Sleep timer", detail: c.sleepAt.map { "\(max(1, Int($0.timeIntervalSinceNow / 60))) min left" } ?? (c.sleepAtEnd ? "At the end of this video" : "Off"), end: "chevright") { sleep = true }
            if !Queue.shared.videos.isEmpty { Row(icon: "list", title: "Videos queue", detail: "\(Queue.shared.videos.count) videos") { Stage.shared.open(.queue) } }
        }
        .zincSheet().sheet(isPresented: $sleep) { SleepSheet(now: c.sleepAt, atEnd: c.sleepAtEnd, end: c.item?.kind == .video ? { c.sleepAtTheEnd() } : nil) { c.sleep(minutes: $0) } }
    }
}

struct SleepSheet: View {
    var now: Date?, atEnd = false
    var end: (() -> Void)?
    let choose: (Int?) -> Void
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        SheetPage(title: "Sleep timer", under: now.map { "\(max(1, Int($0.timeIntervalSinceNow / 60))) min left" }) {
            Row(title: "Off", on: now == nil && !atEnd) { choose(nil); dismiss() }
            ForEach([15, 30, 45, 60, 90, 120], id: \.self) { m in Row(title: m < 60 ? "\(m) minutes" : m == 60 ? "1 hour" : m == 90 ? "1½ hours" : "2 hours") { choose(m); dismiss() } }
            if let end { Row(title: "At the end of this video", on: atEnd) { end(); dismiss() } }
        }
        .zincSheet()
    }
}
