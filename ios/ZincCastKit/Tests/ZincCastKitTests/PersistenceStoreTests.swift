import Foundation
import XCTest
@testable import ZincCastKit

final class PersistenceStoreTests: XCTestCase {
    private var directory: URL!

    override func setUpWithError() throws {
        directory = FileManager.default.temporaryDirectory
            .appendingPathComponent("zck-\(UUID().uuidString)", isDirectory: true)
    }

    override func tearDownWithError() throws {
        if let directory, FileManager.default.fileExists(atPath: directory.path) {
            try FileManager.default.removeItem(at: directory)
        }
    }

    func testStoreKeyValidation() {
        XCTAssertNotNil(StoreKey("queues"))
        XCTAssertNotNil(StoreKey("a-b_9"))
        for bad in ["", "../etc", "a/b", "Upper", "dot.json", "spa ce", String(repeating: "a", count: 65), "é"] {
            XCTAssertNil(StoreKey(bad), bad)
        }
    }

    func testFileStoreRoundTripAndRemove() throws {
        let store = JSONFileStore(directory: directory)
        let key = try XCTUnwrap(StoreKey("test-key"))
        XCTAssertNil(try store.load(QueueSet.self, key: key), "missing key is nil, not an error")
        var queues = QueueSet()
        var music = queues[.music]
        music.append([MediaItem(id: "m", kind: .music, title: "M", source: .remote(url: URL(string: "https://e.example/m.mp3")!))])
        queues[.music] = music
        try store.save(queues, key: key)
        XCTAssertEqual(try store.load(QueueSet.self, key: key), queues)
        let files = try FileManager.default.contentsOfDirectory(atPath: directory.path)
        XCTAssertEqual(files, ["test-key.json"])
        try store.remove(key: key)
        try store.remove(key: key)
        XCTAssertNil(try store.load(QueueSet.self, key: key))
    }

    func testCorruptFileIsReportedNotCrashed() throws {
        let store = JSONFileStore(directory: directory)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try Data("{not json".utf8).write(to: directory.appendingPathComponent("queues.json"))
        XCTAssertThrowsError(try store.load(QueueSet.self, key: .queues)) {
            XCTAssertEqual($0 as? StoreError, .corrupt(key: "queues"))
        }
    }

    func testOversizedFileIsRefused() throws {
        let store = JSONFileStore(directory: directory)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try Data(count: JSONFileStore.maxBytes + 1).write(to: directory.appendingPathComponent("queues.json"))
        XCTAssertThrowsError(try store.load(QueueSet.self, key: .queues)) {
            XCTAssertEqual($0 as? StoreError, .tooLarge)
        }
    }

    func testInMemoryStore() throws {
        let store = InMemoryStore()
        try store.save(PhotoCastOptions(intervalSeconds: 10), key: .photoCastOptions)
        XCTAssertEqual(try store.load(PhotoCastOptions.self, key: .photoCastOptions)?.intervalSeconds, 10)
        XCTAssertThrowsError(try store.load([Int].self, key: .photoCastOptions)) {
            XCTAssertEqual($0 as? StoreError, .corrupt(key: "photo-cast-options"))
        }
        try store.remove(key: .photoCastOptions)
        XCTAssertNil(try store.load(PhotoCastOptions.self, key: .photoCastOptions))
    }

    func testInMemoryStoreConcurrentAccess() async throws {
        let store = InMemoryStore()
        try await withThrowingTaskGroup(of: Void.self) { group in
            for i in 0..<50 {
                group.addTask {
                    let key = try XCTUnwrap(StoreKey("k\(i % 5)"))
                    try store.save(i, key: key)
                    _ = try store.load(Int.self, key: key)
                }
            }
            try await group.waitForAll()
        }
        XCTAssertNotNil(try store.load(Int.self, key: XCTUnwrap(StoreKey("k0"))))
    }

    // MARK: ResumeHistory

    private func point(_ id: String, _ pos: Int64, at t: TimeInterval, duration: Int64? = 100_000) -> ResumePoint {
        ResumePoint(itemID: id, positionMs: pos, durationMs: duration, updatedAt: Date(timeIntervalSince1970: t))
    }

    func testHistoryOrderAndResume() {
        var h = ResumeHistory()
        h.record(point("a", 20_000, at: 1))
        h.record(point("b", 30_000, at: 2))
        h.record(point("a", 40_000, at: 3))
        XCTAssertEqual(h.recentItemIDs(limit: 10), ["a", "b"])
        XCTAssertEqual(h.resumePositionMs(for: "a"), 40_000)
        h.record(point("b", 99_000, at: 4))
        XCTAssertNil(h.resumePositionMs(for: "b"), "finished: no resume")
        XCTAssertEqual(h.recentItemIDs(limit: 10), ["b", "a"], "still recent")
        XCTAssertEqual(h.continueWatching(limit: 10).map(\.itemID), ["a"])
        XCTAssertEqual(h.continueWatching(limit: 0), [])
        h.forget(itemID: "a")
        XCTAssertEqual(h.recentItemIDs(limit: 10), ["b"])
        h.clear()
        XCTAssertTrue(h.entries.isEmpty)
    }

    func testHistoryCapacity() {
        var h = ResumeHistory()
        for i in 0..<(ResumeHistory.capacity + 25) {
            h.record(point("i\(i)", 20_000, at: TimeInterval(i)))
        }
        XCTAssertEqual(h.entries.count, ResumeHistory.capacity)
        XCTAssertEqual(h.entries.first?.itemID, "i\(ResumeHistory.capacity + 24)")
        XCTAssertNil(h.resumePositionMs(for: "i0"), "oldest evicted")
    }

    func testHistoryOutOfOrderRecordKeepsNewestFirst() {
        var h = ResumeHistory()
        h.record(point("new", 20_000, at: 10))
        h.record(point("old", 20_000, at: 5))
        XCTAssertEqual(h.recentItemIDs(limit: 2), ["new", "old"])
    }

    func testHistoryDecodingRepairsDuplicatesAndOrder() throws {
        let raw = [point("a", 20_000, at: 1), point("a", 30_000, at: 9), point("b", 20_000, at: 5)]
        struct Wrapper: Encodable { let entries: [ResumePoint] }
        let data = try JSONEncoder().encode(Wrapper(entries: raw))
        let h = try JSONDecoder().decode(ResumeHistory.self, from: data)
        XCTAssertEqual(h.recentItemIDs(limit: 5), ["a", "b"])
        XCTAssertEqual(h.resumePositionMs(for: "a"), 30_000, "newest duplicate wins")
        XCTAssertEqual(try JSONDecoder().decode(ResumeHistory.self, from: JSONEncoder().encode(h)), h)
    }
}
