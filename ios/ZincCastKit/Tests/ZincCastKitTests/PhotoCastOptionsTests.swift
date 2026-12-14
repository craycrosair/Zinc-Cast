import Foundation
import XCTest
@testable import ZincCastKit

/// Deterministic generator for shuffle tests.
private struct SeededGenerator: RandomNumberGenerator {
    var state: UInt64
    mutating func next() -> UInt64 {
        state = state &* 6364136223846793005 &+ 1442695040888963407
        return state
    }
}

final class PhotoCastOptionsTests: XCTestCase {
    func testDefaults() {
        let o = PhotoCastOptions()
        XCTAssertEqual(o.intervalSeconds, 5)
        XCTAssertFalse(o.repeats)
        XCTAssertFalse(o.shuffle)
    }

    func testIntervalSnapsToChoices() {
        var o = PhotoCastOptions(intervalSeconds: 12)
        XCTAssertEqual(o.intervalSeconds, 10)
        o.setInterval(seconds: 1_000)
        XCTAssertEqual(o.intervalSeconds, 30)
        o.setInterval(seconds: -4)
        XCTAssertEqual(o.intervalSeconds, 3)
    }

    func testCodableRemembersAndRepairs() throws {
        let o = PhotoCastOptions(intervalSeconds: 15, repeats: true, shuffle: true)
        XCTAssertEqual(try JSONDecoder().decode(PhotoCastOptions.self, from: JSONEncoder().encode(o)), o)
        let odd = try JSONDecoder().decode(PhotoCastOptions.self, from: Data(#"{"intervalSeconds":7}"#.utf8))
        XCTAssertEqual(odd, PhotoCastOptions(intervalSeconds: 5))
    }

    func testPlanInOrderWithoutRepeatEnds() {
        var plan = SlideshowPlan(count: 3, options: PhotoCastOptions())
        XCTAssertEqual(plan.order, [0, 1, 2])
        XCTAssertEqual(plan.currentPhotoIndex, 0)
        XCTAssertEqual(plan.advance(), 1)
        XCTAssertEqual(plan.advance(), 2)
        XCTAssertNil(plan.advance())
        XCTAssertEqual(plan.currentPhotoIndex, 2)
    }

    func testPlanRepeatWraps() {
        var plan = SlideshowPlan(count: 2, options: PhotoCastOptions(repeats: true))
        XCTAssertEqual(plan.advance(), 1)
        XCTAssertEqual(plan.advance(), 0)
    }

    func testShuffleIsAPermutationAndDeterministicWithSeed() {
        var g1 = SeededGenerator(state: 7)
        var g2 = SeededGenerator(state: 7)
        let options = PhotoCastOptions(shuffle: true)
        let a = SlideshowPlan(count: 20, options: options, using: &g1)
        let b = SlideshowPlan(count: 20, options: options, using: &g2)
        XCTAssertEqual(a.order, b.order)
        XCTAssertEqual(a.order.sorted(), Array(0..<20))
        XCTAssertNotEqual(a.order, Array(0..<20))
    }

    func testEmptyPlan() {
        var plan = SlideshowPlan(count: 0, options: PhotoCastOptions(repeats: true))
        XCTAssertNil(plan.currentPhotoIndex)
        XCTAssertNil(plan.advance())
        XCTAssertNil(SlideshowPlan(count: -3, options: PhotoCastOptions()).currentPhotoIndex)
    }
}
