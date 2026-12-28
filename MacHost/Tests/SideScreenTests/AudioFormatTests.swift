import XCTest
@testable import SideScreen

final class AudioFormatTests: XCTestCase {
    func testInterleavesAndClips() {
        let left: [Float] = [0, 1, 2]
        let right: [Float] = [-1, .nan, 0]
        let data = left.withUnsafeBufferPointer { l in
            right.withUnsafeBufferPointer { r in AudioFormat.pcm16(left: l, right: r) }
        }
        let samples = data.withUnsafeBytes { Array($0.bindMemory(to: Int16.self)) }
        XCTAssertEqual(samples, [0, -32_767, 32_767, 0, 32_767, 0])
    }
}
