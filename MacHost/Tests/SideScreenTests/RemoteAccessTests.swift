import Network
import XCTest
@testable import SideScreen

final class RemoteAccessTests: XCTestCase {
    private func status(_ json: String) throws -> RemoteAccess.Status? {
        try JSONDecoder().decode(RemoteAccess.Event.self, from: Data(json.utf8)).status
    }

    func testReadsTheHelperEvents() throws {
        XCTAssertEqual(try status(#"{"state":"starting"}"#), .starting)
        XCTAssertEqual(try status(#"{"state":"login","url":"https://login.example/a/1"}"#),
                       .needsLogin(try XCTUnwrap(URL(string: "https://login.example/a/1"))))
        XCTAssertEqual(try status(#"{"state":"running","ip":"100.64.0.1"}"#), .running(ip: "100.64.0.1"))
        XCTAssertNil(try status(#"{"state":"something new"}"#))
    }

    /// Las conexiones del puente llegan desde este mismo Mac, igual que las del
    /// cable, que entran sin contraseña. Estas tienen que pasar por el token.
    func testRelayedConnectionsMustAuthenticate() async throws {
        let server = StreamingServer(port: 0)
        server.expectedAuthToken = Data(repeating: 7, count: 32)
        let ready = expectation(description: "relay listening")
        var relayPort: UInt16 = 0
        server.onRelayReady = { port in
            relayPort = port
            ready.fulfill()
        }
        try await server.start()
        defer { server.stop() }
        await fulfillment(of: [ready], timeout: 5)

        let connection = NWConnection(host: "127.0.0.1", port: try XCTUnwrap(NWEndpoint.Port(rawValue: relayPort)), using: .tcp)
        defer { connection.cancel() }
        let expected = HandshakeCodec.encodeResponse(status: .invalidMagic)
        let rejected = expectation(description: "rejected without a token")
        connection.start(queue: .global())
        connection.send(content: Data(repeating: 0, count: HandshakeCodec.fixedPrefixLen), completion: .contentProcessed { _ in })
        connection.receive(minimumIncompleteLength: expected.count, maximumLength: expected.count) { data, _, _, _ in
            XCTAssertEqual(data, expected)
            rejected.fulfill()
        }
        await fulfillment(of: [rejected], timeout: 5)
    }

    func testRelayOnlyInWirelessMode() async throws {
        let server = StreamingServer(port: 0)
        let ready = expectation(description: "relay listening")
        ready.isInverted = true
        server.onRelayReady = { _ in ready.fulfill() }
        try await server.start()
        defer { server.stop() }
        await fulfillment(of: [ready], timeout: 0.5)
    }
}
