import XCTest
@testable import SideScreen

final class LinkPacerTests: XCTestCase {
    private let ms: UInt64 = 1_000_000
    private let client = NSObject()
    private var id: ObjectIdentifier { ObjectIdentifier(client) }

    private func makePacer(remote: Bool) -> LinkPacer {
        let pacer = LinkPacer()
        pacer.reset(connection: id, isRemote: remote)
        return pacer
    }

    func testHoldsBackWhileAFrameIsLateAndRecovers() {
        let pacer = makePacer(remote: false)
        pacer.frameSent(connection: id, bytes: 1, now: 1_000 * ms)
        pacer.frameConfirmed(now: 1_010 * ms)
        pacer.frameSent(connection: id, bytes: 1, now: 1_020 * ms)
        XCTAssertTrue(pacer.admit(now: 1_100 * ms))
        XCTAssertFalse(pacer.admit(now: 1_200 * ms))
        pacer.frameConfirmed(now: 1_210 * ms)
        XCTAssertTrue(pacer.admit(now: 1_211 * ms))
    }

    func testOlderTabletIsNeverHeldBack() {
        let pacer = makePacer(remote: false)
        for frame in 1...2_000 { pacer.frameSent(connection: id, bytes: 1, now: UInt64(frame) * ms) }
        XCTAssertTrue(pacer.admit(now: 60_000 * ms))
    }

    func testFrameForAPreviousClientDoesNotCount() {
        let pacer = makePacer(remote: false)
        let old = NSObject()
        pacer.frameSent(connection: id, bytes: 1, now: 1_000 * ms)
        pacer.frameConfirmed(now: 1_010 * ms)
        pacer.frameSent(connection: ObjectIdentifier(old), bytes: 1, now: 1_011 * ms)
        XCTAssertTrue(pacer.admit(now: 9_000 * ms))
    }

    func testLimitOnlyAwayFromHome() {
        XCTAssertNil(makePacer(remote: false).limitKbps)
        let pacer = makePacer(remote: true)
        XCTAssertEqual(pacer.limitKbps, LinkPacer.startKbps)
        XCTAssertTrue(pacer.admit(now: 1_000 * ms))
        XCTAssertFalse(pacer.admit(now: 1_010 * ms))
        XCTAssertTrue(pacer.admit(now: 1_040 * ms))
    }

    func testBitrateFollowsTheConnection() throws {
        let pacer = makePacer(remote: true)
        var now = 1_000 * ms
        // Busy and on time: goes up.
        for _ in 0..<90 {
            pacer.frameSent(connection: id, bytes: 15_000, now: now)
            pacer.frameConfirmed(now: now + 50 * ms)
            now += 33 * ms
        }
        let raised = try XCTUnwrap(pacer.limitKbps)
        XCTAssertGreaterThan(raised, LinkPacer.startKbps)
        // Late: goes down.
        for _ in 0..<4 {
            pacer.frameSent(connection: id, bytes: 15_000, now: now)
            XCTAssertFalse(pacer.admit(now: now + 900 * ms))
            now += 1_100 * ms
            pacer.frameConfirmed(now: now)
        }
        XCTAssertLessThan(try XCTUnwrap(pacer.limitKbps), raised)
    }

    func testStillScreenDoesNotRaiseTheBitrate() {
        let pacer = makePacer(remote: true)
        for second in 1...30 {
            let now = UInt64(second) * 1_000 * ms
            pacer.frameSent(connection: id, bytes: 500, now: now)
            pacer.frameConfirmed(now: now + 50 * ms)
        }
        XCTAssertEqual(pacer.limitKbps, LinkPacer.startKbps)
    }
}
