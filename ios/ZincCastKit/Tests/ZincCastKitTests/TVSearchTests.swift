import XCTest
@testable import ZincCastKit

final class TVSearchTests: XCTestCase {
    private func ip(_ a: UInt32, _ b: UInt32, _ c: UInt32, _ d: UInt32) -> UInt32 { a << 24 | b << 16 | c << 8 | d }

    func testAnswerGivesTheLocationOfItsSender() {
        let answer = Data("HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nLocation: http://192.168.1.20:1780/desc.xml\r\nST: x\r\n\r\n".utf8)
        XCTAssertEqual(TVSearch.location(in: answer, from: "192.168.1.20"), "http://192.168.1.20:1780/desc.xml")
        XCTAssertNil(TVSearch.location(in: answer, from: "192.168.1.21"), "another device's address")
        XCTAssertNil(TVSearch.location(in: Data("NOTIFY * HTTP/1.1\r\nLOCATION: http://192.168.1.20/\r\n\r\n".utf8), from: "192.168.1.20"))
        XCTAssertNil(TVSearch.location(in: Data([0xFF, 0xFE, 0x00]), from: "192.168.1.20"))
    }

    func testQuestionNamesTheAddressAsked() {
        let q = String(decoding: TVSearch.question(to: "192.168.1.20"), as: UTF8.self)
        XCTAssertTrue(q.hasPrefix("M-SEARCH * HTTP/1.1\r\nHOST: 192.168.1.20:1900\r\n"))
        XCTAssertTrue(q.hasSuffix("\r\n\r\n"))
    }

    func testNeighboursOfAHomeNetwork() {
        let all = TVSearch.neighbours(of: ip(192, 168, 1, 7), mask: 0xFFFF_FF00)
        XCTAssertEqual(all.count, 253)
        XCTAssertEqual(all.prefix(4).map(TVSearch.text), ["192.168.1.8", "192.168.1.6", "192.168.1.9", "192.168.1.5"])
        XCTAssertFalse(all.contains(ip(192, 168, 1, 7)))
        XCTAssertFalse(all.contains(ip(192, 168, 1, 255)))
        XCTAssertFalse(all.contains(ip(192, 168, 1, 0)))
    }

    func testLargeAndOddNetworks() {
        XCTAssertEqual(TVSearch.neighbours(of: ip(10, 0, 5, 9), mask: 0xFF00_0000).count, 253)
        XCTAssertEqual(TVSearch.neighbours(of: ip(192, 168, 2, 9), mask: 0xFFFF_FC00).count, 1021)
        XCTAssertEqual(TVSearch.neighbours(of: ip(8, 8, 8, 8), mask: 0xFFFF_FF00), [])
        XCTAssertEqual(TVSearch.neighbours(of: ip(192, 168, 1, 7), mask: 0xFFFF_FFFF), [])
        XCTAssertEqual(TVSearch.neighbours(of: ip(192, 168, 1, 6), mask: 0xFFFF_FFFC).map(TVSearch.text), ["192.168.1.5"])
    }
}
