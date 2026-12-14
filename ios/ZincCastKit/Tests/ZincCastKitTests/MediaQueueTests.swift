import Foundation
import XCTest
@testable import ZincCastKit

final class MediaQueueTests: XCTestCase {
    private func item(_ id: String, _ kind: MediaKind = .music) -> MediaItem {
        MediaItem(id: id, kind: kind, title: id, source: .localFile(bookmark: Data(id.utf8), displayName: id))
    }

    private func queue(_ ids: [String], kind: MediaKind = .music) -> MediaQueue {
        var q = MediaQueue(kind: kind)
        q.append(ids.map { item($0, kind) })
        return q
    }

    private func ids(_ q: MediaQueue) -> [String] { q.items.map(\.id) }

    func testEmptyQueueOffersNoActions() {
        let q = MediaQueue(kind: .video)
        XCTAssertTrue(q.isEmpty)
        XCTAssertNil(q.current)
        XCTAssertNil(q.currentIndex)
        XCTAssertEqual(q.availableActions, [])
    }

    func testAvailableActionsGrowWithItems() {
        XCTAssertEqual(queue(["a"]).availableActions, [.play, .clear, .remove, .repeatMode])
        XCTAssertEqual(queue(["a", "b"]).availableActions, [.play, .clear, .remove, .repeatMode, .reorder, .next],
                       "nothing current: next selects the first, previous would do nothing")
    }

    func testNextAndPreviousOnlyWhenTheyMove() {
        // Review finding 6.
        var q = queue(["a", "b", "c"])
        q.select(id: "a")
        XCTAssertTrue(q.availableActions.contains(.next))
        XCTAssertFalse(q.availableActions.contains(.previous), "at the start, repeat off")
        q.select(id: "c")
        XCTAssertFalse(q.availableActions.contains(.next), "at the end, repeat off")
        XCTAssertTrue(q.availableActions.contains(.previous))
        q.setRepeatMode(.one)
        XCTAssertTrue(q.availableActions.contains(.next), "user skip wraps with repeat one")
        q.select(id: "a")
        XCTAssertFalse(q.availableActions.contains(.previous), "goBack stays at the start with repeat one")
        q.setRepeatMode(.all)
        XCTAssertTrue(q.availableActions.contains(.previous))
        // Every offered action really changes something.
        for mode in RepeatMode.allCases {
            for id in ["a", "b", "c"] {
                var probe = queue(["a", "b", "c"])
                probe.setRepeatMode(mode)
                probe.select(id: id)
                var forward = probe
                if probe.availableActions.contains(.next) {
                    XCTAssertNotNil(forward.advance(.userSkip))
                    XCTAssertNotEqual(forward.currentIndex, probe.currentIndex, "next at \(id) \(mode)")
                }
                var back = probe
                if probe.availableActions.contains(.previous) {
                    _ = back.goBack()
                    XCTAssertNotEqual(back.currentIndex, probe.currentIndex, "previous at \(id) \(mode)")
                }
            }
        }
    }

    func testDecodingKeepsTheSameCurrentItem() throws {
        // Review finding 7: a dropped entry before the current one must not shift it.
        func encoded(_ item: MediaItem) throws -> String { String(decoding: try JSONEncoder().encode(item), as: UTF8.self) }
        let a = item("a"), b = item("b"), video = item("x", .video)
        let dup = """
        {"kind":"music","items":[\(try encoded(a)),\(try encoded(a)),\(try encoded(b))],"currentIndex":2}
        """
        XCTAssertEqual(try JSONDecoder().decode(MediaQueue.self, from: Data(dup.utf8)).current?.id, "b")
        let foreign = """
        {"kind":"music","items":[\(try encoded(video)),\(try encoded(a)),\(try encoded(b))],"currentIndex":1}
        """
        XCTAssertEqual(try JSONDecoder().decode(MediaQueue.self, from: Data(foreign.utf8)).current?.id, "a")
        let pointsAtForeign = """
        {"kind":"music","items":[\(try encoded(video)),\(try encoded(a))],"currentIndex":0}
        """
        XCTAssertNil(try JSONDecoder().decode(MediaQueue.self, from: Data(pointsAtForeign.utf8)).currentIndex)
    }

    func testAppendSkipsWrongKindAndDuplicates() {
        var q = queue(["a"])
        let added = q.append([item("a"), item("b"), item("b"), item("v", .video), item("c")])
        XCTAssertEqual(added, 2)
        XCTAssertEqual(ids(q), ["a", "b", "c"])
        XCTAssertNil(q.currentIndex, "append never selects")
    }

    func testInsertNext() {
        var q = queue(["a", "b", "c"])
        XCTAssertTrue(q.insertNext(item("x")))
        XCTAssertEqual(ids(q), ["a", "b", "c", "x"], "no current: appended")
        q.select(id: "a")
        XCTAssertTrue(q.insertNext(item("y")))
        XCTAssertEqual(ids(q), ["a", "y", "b", "c", "x"])
        XCTAssertFalse(q.insertNext(item("y")))
        XCTAssertFalse(q.insertNext(item("p", .photo)))
        XCTAssertEqual(q.current?.id, "a")
    }

    func testRemoveKeepsCurrentConsistent() {
        var q = queue(["a", "b", "c", "d"])
        q.select(id: "c")
        q.remove(id: "a")
        XCTAssertEqual(q.current?.id, "c")
        q.remove(id: "c")
        XCTAssertEqual(q.current?.id, "d", "next item becomes current")
        q.remove(id: "d")
        XCTAssertEqual(q.current?.id, "b", "removing the last current item selects the new last")
        q.remove(id: "missing")
        XCTAssertEqual(ids(q), ["b"])
        q.remove(id: "b")
        XCTAssertNil(q.currentIndex)
        XCTAssertTrue(q.isEmpty)
    }

    func testRemoveWithoutCurrent() {
        var q = queue(["a", "b"])
        q.remove(id: "a")
        XCTAssertNil(q.currentIndex)
        XCTAssertEqual(ids(q), ["b"])
    }

    func testMoveFollowsSwiftUISemanticsAndKeepsCurrent() {
        var q = queue(["a", "b", "c", "d", "e"])
        q.select(id: "c")
        q.move(fromOffsets: IndexSet(integer: 0), toOffset: 3)
        XCTAssertEqual(ids(q), ["b", "c", "a", "d", "e"])
        XCTAssertEqual(q.current?.id, "c")
        q.move(fromOffsets: IndexSet([3, 4]), toOffset: 0)
        XCTAssertEqual(ids(q), ["d", "e", "b", "c", "a"])
        XCTAssertEqual(q.current?.id, "c")
        q.move(fromOffsets: IndexSet(integer: 1), toOffset: 5)
        XCTAssertEqual(ids(q), ["d", "b", "c", "a", "e"])
        q.move(fromOffsets: IndexSet([0, 2]), toOffset: 4)
        XCTAssertEqual(ids(q), ["b", "a", "d", "c", "e"])
        XCTAssertEqual(q.current?.id, "c")
        q.move(fromOffsets: IndexSet(integer: 99), toOffset: 0)
        XCTAssertEqual(ids(q), ["b", "a", "d", "c", "e"], "out-of-range offsets are ignored")
    }

    func testAdvanceRepeatOff() {
        var q = queue(["a", "b"])
        XCTAssertEqual(q.advance()?.id, "a", "nothing current: first")
        XCTAssertEqual(q.advance()?.id, "b")
        XCTAssertNil(q.advance())
        XCTAssertEqual(q.current?.id, "b", "stays on the last item")
        XCTAssertNil(q.advance(.userSkip))
    }

    func testAdvanceRepeatOneAndAll() {
        var q = queue(["a", "b"])
        q.select(id: "b")
        q.setRepeatMode(.one)
        XCTAssertEqual(q.advance()?.id, "b", "ended: replay")
        XCTAssertEqual(q.advance(.userSkip)?.id, "a", "user skip moves on and wraps")
        q.setRepeatMode(.all)
        XCTAssertEqual(q.advance()?.id, "b")
        XCTAssertEqual(q.advance()?.id, "a", "wraps")
    }

    func testGoBack() {
        var q = queue(["a", "b", "c"])
        XCTAssertEqual(q.goBack()?.id, "a", "nothing current: first")
        XCTAssertEqual(q.goBack()?.id, "a", "stays at the start")
        q.setRepeatMode(.all)
        XCTAssertEqual(q.goBack()?.id, "c", "repeat all wraps")
        XCTAssertEqual(q.goBack()?.id, "b")
        var empty = MediaQueue(kind: .music)
        XCTAssertNil(empty.goBack())
        XCTAssertNil(empty.advance())
    }

    func testPhotoQueueHasNoRepeatOne() {
        var q = queue(["p"], kind: .photo)
        q.setRepeatMode(.one)
        XCTAssertEqual(q.repeatMode, .all)
        var m = queue(["m"])
        m.setRepeatMode(.one)
        XCTAssertEqual(m.repeatMode, .one)
    }

    func testClear() {
        var q = queue(["a", "b"])
        q.select(id: "b")
        q.clear()
        XCTAssertTrue(q.isEmpty)
        XCTAssertNil(q.currentIndex)
        XCTAssertEqual(q.availableActions, [])
    }

    func testCodableRoundTrip() throws {
        var q = queue(["a", "b", "c"])
        q.select(id: "b")
        q.setRepeatMode(.all)
        let decoded = try JSONDecoder().decode(MediaQueue.self, from: JSONEncoder().encode(q))
        XCTAssertEqual(decoded, q)
    }

    func testDecodingRepairsBrokenState() throws {
        let music = item("a")
        let video = item("v", .video)
        let json = """
        {"kind":"photo","items":[\(String(decoding: try JSONEncoder().encode(item("p1", .photo)), as: UTF8.self)),
        \(String(decoding: try JSONEncoder().encode(item("p1", .photo)), as: UTF8.self)),
        \(String(decoding: try JSONEncoder().encode(music), as: UTF8.self)),
        \(String(decoding: try JSONEncoder().encode(video), as: UTF8.self))],
        "currentIndex":7,"repeatMode":"one"}
        """
        let q = try JSONDecoder().decode(MediaQueue.self, from: Data(json.utf8))
        XCTAssertEqual(ids(q), ["p1"])
        XCTAssertNil(q.currentIndex, "out-of-range index dropped")
        XCTAssertEqual(q.repeatMode, .all, "photo repeat-one coerced")
    }

    func testQueueSetKeepsKindsIndependent() throws {
        var set = QueueSet()
        var music = set[.music]
        music.append([item("m")])
        set[.music] = music
        set[.video] = music
        XCTAssertEqual(set[.music].count, 1)
        XCTAssertTrue(set[.video].isEmpty, "a queue of another kind is not accepted")
        XCTAssertEqual(set.photos.kind, .photo)
        let decoded = try JSONDecoder().decode(QueueSet.self, from: JSONEncoder().encode(set))
        XCTAssertEqual(decoded, set)
        let swapped = #"{"music":{"kind":"video","items":[]}}"#
        let repaired = try JSONDecoder().decode(QueueSet.self, from: Data(swapped.utf8))
        XCTAssertEqual(repaired.music.kind, .music)
    }
}
