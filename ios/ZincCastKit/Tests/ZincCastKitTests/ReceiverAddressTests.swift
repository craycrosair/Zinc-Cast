import XCTest
@testable import ZincCastKit

final class ReceiverAddressTests: XCTestCase {
    private func parse(_ s: String) -> Result<ManualReceiverInput, ManualReceiverError> {
        ManualReceiverAddress.parse(s)
    }

    func testFullDescriptionURL() {
        XCTAssertEqual(parse(" http://192.168.1.20:9197/dmr \n"), .success(.descriptionURL("http://192.168.1.20:9197/dmr")))
        XCTAssertEqual(parse("HTTP://10.0.0.5/desc.xml?x=1"), .success(.descriptionURL("http://10.0.0.5/desc.xml?x=1")))
        XCTAssertEqual(parse("https://172.20.3.4:443/d"), .success(.descriptionURL("https://172.20.3.4:443/d")))
        XCTAssertEqual(parse("http://169.254.10.10:49152/description.xml"),
                       .success(.descriptionURL("http://169.254.10.10:49152/description.xml")))
    }

    func testAddressOnly() {
        XCTAssertEqual(parse("192.168.1.20"), .success(.address(ip: "192.168.1.20", port: nil)))
        XCTAssertEqual(parse("192.168.1.20:9197"), .success(.address(ip: "192.168.1.20", port: 9197)))
        XCTAssertEqual(parse("http://192.168.1.20:8080/"), .success(.address(ip: "192.168.1.20", port: 8080)))
        XCTAssertEqual(parse("http://192.168.1.20"), .success(.address(ip: "192.168.1.20", port: nil)))
    }

    func testRefusesNonLocalAndSpecialAddresses() {
        for bad in ["8.8.8.8", "127.0.0.1", "0.0.0.0", "255.255.255.255", "224.0.0.251", "172.32.0.1",
                    "192.0.2.1", "100.64.0.1", "http://1.1.1.1/x"] {
            XCTAssertEqual(parse(bad), .failure(.notLocalNetwork), bad)
        }
    }

    func testRefusesHostNamesIPv6AndCredentials() {
        XCTAssertEqual(parse("tv.local"), .failure(.hostNameNotAllowed))
        XCTAssertEqual(parse("http://tv.local:9197/dmr"), .failure(.hostNameNotAllowed))
        XCTAssertEqual(parse("http://[fe80::1]:9197/dmr"), .failure(.ipv6NotSupported))
        XCTAssertEqual(parse("fe80::1"), .failure(.ipv6NotSupported))
        XCTAssertEqual(parse("http://user:pw@192.168.1.2/d"), .failure(.credentialsNotAllowed))
        XCTAssertEqual(parse("user@192.168.1.2"), .failure(.credentialsNotAllowed))
    }

    func testRefusesSchemesPortsAndMalformedInput() {
        XCTAssertEqual(parse(""), .failure(.empty))
        XCTAssertEqual(parse("   "), .failure(.empty))
        XCTAssertEqual(parse("ftp://192.168.1.2/d"), .failure(.unsupportedScheme))
        XCTAssertEqual(parse("file:///etc/passwd"), .failure(.unsupportedScheme))
        XCTAssertEqual(parse("http://192.168.1.2:22/d"), .failure(.portNotAllowed))
        XCTAssertEqual(parse("192.168.1.2:1023"), .failure(.portNotAllowed))
        XCTAssertEqual(parse("192.168.1.2:80"), .success(.address(ip: "192.168.1.2", port: 80)))
        XCTAssertEqual(parse("192.168.1.2:99999"), .failure(.malformed))
        XCTAssertEqual(parse("192.168.1.2:"), .failure(.malformed))
        XCTAssertEqual(parse("192.168.1"), .failure(.malformed))
        XCTAssertEqual(parse("192.168.1.300"), .failure(.malformed))
        XCTAssertEqual(parse("192.168.01.2"), .failure(.malformed), "leading zeros are ambiguous (octal)")
        XCTAssertEqual(parse("192.168.1.2/dmr"), .failure(.malformed))
    }

    func testOctetHelpers() {
        XCTAssertEqual(ManualReceiverAddress.ipv4Octets("10.0.0.1"), [10, 0, 0, 1])
        XCTAssertNil(ManualReceiverAddress.ipv4Octets("10.0.0.1.5"))
        XCTAssertNil(ManualReceiverAddress.ipv4Octets("10.0.0.-1"))
        XCTAssertTrue(ManualReceiverAddress.isLocalUnicast([172, 31, 255, 255]))
        XCTAssertFalse(ManualReceiverAddress.isLocalUnicast([172, 15, 0, 1]))
    }
}
