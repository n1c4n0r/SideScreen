import XCTest
@testable import SideScreen

final class KeyboardWireTests: XCTestCase {
    /// Same bytes as KeyboardInputTest on Android.
    func testKnownBytes() {
        let message = KeyboardWire.decode([0x81, 0x81, 0x81, 0x80, 0x81, 0xF1])
        XCTAssertEqual(message, KeyboardWire.Message(kind: .text, modifiers: 1, units: Array("ñ".utf16)))
    }

    func testRejectsBadPayloads() {
        XCTAssertNil(KeyboardWire.payloadLength(countByte: 0x80))
        XCTAssertNil(KeyboardWire.payloadLength(countByte: 0x01))
        XCTAssertNil(KeyboardWire.decode([0x81, 0x80, 0x81, 0x80, 0x81]))
        XCTAssertNil(KeyboardWire.decode([0x81, 0x80, 0x81, 0x80, 0x81, 0x71]))
    }
}
