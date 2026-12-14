import Foundation
import XCTest
@testable import ZincCastKit

final class SubtitleParserTests: XCTestCase {
    func testParsesSRTWithCRLFAndMarkup() throws {
        let srt = "1\r\n00:00:01,000 --> 00:00:02,500\r\n<i>Hello</i> {\\an8}there\r\n\r\n"
            + "2\r\n00:00:03,000 --> 00:00:04,000 X1:10 X2:20\r\nLine one\r\n<font color=\"red\">Line two</font>\r\n"
        let result = try SubtitleParser.parse(Data(srt.utf8))
        XCTAssertEqual(result.format, .srt)
        XCTAssertEqual(result.cues, [
            SubtitleCue(startMs: 1_000, endMs: 2_500, text: "Hello there"),
            SubtitleCue(startMs: 3_000, endMs: 4_000, text: "Line one\nLine two"),
        ])
    }

    func testParsesWebVTTSkippingHeaderNotesAndStyles() throws {
        let vtt = """
        WEBVTT - Example

        NOTE a comment
        spanning lines

        STYLE
        ::cue { color: yellow }

        intro
        01:02.345 --> 01:04.000 align:start position:10%
        <v Speaker>Hi &amp; welcome</v>

        00:00:00.5 --> 00:00:01.25
        <c.loud>Short</c> fractions
        """
        let result = try SubtitleParser.parse(text: vtt)
        XCTAssertEqual(result.format, .webVTT)
        XCTAssertEqual(result.cues, [
            SubtitleCue(startMs: 500, endMs: 1_250, text: "Short fractions"),
            SubtitleCue(startMs: 62_345, endMs: 64_000, text: "Hi & welcome"),
        ])
    }

    func testBOMAndHoursBeyondTwoDigits() throws {
        let srt = "\u{FEFF}1\n100:00:00,000 --> 100:00:01,000\nLong film\n"
        let cues = try SubtitleParser.parse(Data(srt.utf8)).cues
        XCTAssertEqual(cues.first?.startMs, 360_000_000)
    }

    func testSkipsMalformedBlocksAndKeepsGoodOnes() throws {
        let srt = """
        1
        00:00:05,000 --> 00:00:04,000
        backwards

        2
        00:00:61,000 --> 00:01:02,000
        bad seconds

        3
        nonsense --> 00:00:01,000
        bad start

        4
        00:00:07,000 --> 00:00:08,000

        5
        00:00:09,000 --> 00:00:10,000
        good
        """
        let cues = try SubtitleParser.parse(text: srt).cues
        XCTAssertEqual(cues, [SubtitleCue(startMs: 9_000, endMs: 10_000, text: "good")])
    }

    func testSortsOutOfOrderCues() throws {
        let srt = "2\n00:00:05,000 --> 00:00:06,000\nB\n\n1\n00:00:01,000 --> 00:00:02,000\nA\n"
        XCTAssertEqual(try SubtitleParser.parse(text: srt).cues.map(\.text), ["A", "B"])
    }

    func testUnclosedMarkupIsKeptAsText() throws {
        let srt = "1\n00:00:01,000 --> 00:00:02,000\nif a < b then {x}\n"
        XCTAssertEqual(try SubtitleParser.parse(text: srt).cues.first?.text, "if a < b then {x}")
    }

    func testWindows1252Fallback() throws {
        var data = Data("1\n00:00:01,000 --> 00:00:02,000\nCaf".utf8)
        data.append(0xE9) // é in Windows-1252, invalid as UTF-8
        data.append(contentsOf: Array("\n".utf8))
        XCTAssertEqual(try SubtitleParser.parse(data).cues.first?.text, "Café")
    }

    func testUTF16WithBOM() throws {
        let text = "1\n00:00:01,000 --> 00:00:02,000\nÜber\n"
        let data = try XCTUnwrap(text.data(using: .utf16))
        XCTAssertEqual(try SubtitleParser.parse(data).cues.first?.text, "Über")
    }

    func testErrors() {
        XCTAssertThrowsError(try SubtitleParser.parse(Data(count: SubtitleParser.maxInputBytes + 1))) {
            XCTAssertEqual($0 as? SubtitleParseError, .tooLarge)
        }
        XCTAssertThrowsError(try SubtitleParser.parse(text: "WEBVTT\n\nno cues here\n")) {
            XCTAssertEqual($0 as? SubtitleParseError, .noCues)
        }
        XCTAssertThrowsError(try SubtitleParser.parse(text: "")) {
            XCTAssertEqual($0 as? SubtitleParseError, .noCues)
        }
    }

    func testLimitsCueTextAndCount() throws {
        let long = String(repeating: "x", count: SubtitleParser.maxCueTextLength + 50)
        let one = try SubtitleParser.parse(text: "1\n00:00:01,000 --> 00:00:02,000\n\(long)\n").cues
        XCTAssertEqual(one.first?.text.count, SubtitleParser.maxCueTextLength)

        var many = ""
        for i in 0..<(SubtitleParser.maxCues + 10) {
            many += "00:00:01.000 --> 00:00:02.000\nc\(i)\n\n"
        }
        XCTAssertEqual(try SubtitleParser.parse(text: many).cues.count, SubtitleParser.maxCues)
    }

    func testHostileMarkupIsLinear() throws {
        // 200k unclosed openers on one line: must finish quickly (quadratic scanning would not).
        let hostile = String(repeating: "<{\\", count: 200_000)
        let start = Date()
        let cues = try SubtitleParser.parse(text: "1\n00:00:01,000 --> 00:00:02,000\n\(hostile)\n").cues
        XCTAssertEqual(cues.first?.text.count, SubtitleParser.maxCueTextLength)
        XCTAssertLessThan(Date().timeIntervalSince(start), 5)
    }

    func testTimestampForms() {
        XCTAssertEqual(SubtitleParser.parseTimestamp("00:00:01,5"), 1_500)
        XCTAssertEqual(SubtitleParser.parseTimestamp("00:00:01.05"), 1_050)
        XCTAssertEqual(SubtitleParser.parseTimestamp("12:34.567"), 754_567)
        XCTAssertNil(SubtitleParser.parseTimestamp("1:02.000"), "minutes need two digits")
        XCTAssertNil(SubtitleParser.parseTimestamp("00:60.000"))
        XCTAssertNil(SubtitleParser.parseTimestamp("00:00:01,1234"))
        XCTAssertNil(SubtitleParser.parseTimestamp("00:00:01"))
        XCTAssertNil(SubtitleParser.parseTimestamp("-0:00:01,000"))
    }

    func testHugeInputsStayBounded() throws {
        // Review finding 5: memory must not scale with the number of lines/blocks.
        let newlines = String(repeating: "\n", count: SubtitleParser.maxInputBytes)
        XCTAssertThrowsError(try SubtitleParser.parse(text: newlines)) {
            XCTAssertEqual($0 as? SubtitleParseError, .noCues)
        }
        let tinyBlocks = String(repeating: "a\n\n", count: SubtitleParser.maxInputBytes / 3)
        XCTAssertThrowsError(try SubtitleParser.parse(text: tinyBlocks))
        let hugeLine = "1\n00:00:01,000 --> 00:00:02,000\n" + String(repeating: "y", count: 3_000_000) + "\n"
        XCTAssertEqual(try SubtitleParser.parse(text: hugeLine).cues.first?.text.count, SubtitleParser.maxCueTextLength)
        let manyLines = "1\n00:00:01,000 --> 00:00:02,000\n" + String(repeating: "z\n", count: 1_000_000)
        XCTAssertEqual(try SubtitleParser.parse(text: manyLines).cues.count, 1)
    }

    func testStopsReadingAtTheCueLimit() throws {
        var text = ""
        for i in 0..<(SubtitleParser.maxCues + 5) { text += "00:00:01.000 --> 00:00:02.000\nc\(i)\n\n" }
        var blocks = 0
        SubtitleParser.forEachBlock(in: Substring(text), while: { blocks < 3 }) { _ in blocks += 1 }
        XCTAssertEqual(blocks, 3)
    }
}
