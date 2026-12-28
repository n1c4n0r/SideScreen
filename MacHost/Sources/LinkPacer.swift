import Foundation
import os

/// Keeps the stream from running ahead of the network. The tablet confirms
/// every frame it receives; when the oldest unconfirmed one gets late, new
/// frames are skipped before they are encoded, so no delay piles up. Away from
/// home (through a VPN) it also caps the frame rate and picks a bitrate the
/// connection can carry. Thread safe; times are uptime nanoseconds.
final class LinkPacer {
    static let startKbps = 3_000
    static let minKbps = 800
    static let maxKbps = 8_000
    static let remoteFrameIntervalNs: UInt64 = 1_000_000_000 / 30

    /// New bitrate limit. Called on whatever thread noticed the change.
    var onLimitChanged: ((Int) -> Void)?

    private static let rateWindowNs: UInt64 = 1_000_000_000
    private static let latencyWindowNs: UInt64 = 10_000_000_000

    private struct State {
        var connection: ObjectIdentifier?
        var isRemote = false
        /// Send times of the frames the tablet has not confirmed, oldest first.
        var unconfirmed: [UInt64] = []
        /// Older tablet apps never confirm: they are not held back.
        var clientConfirms = false
        var lastAdmitted: UInt64 = 0
        var limitKbps = LinkPacer.startKbps

        /// Fastest delivery seen lately: what the network takes when idle.
        var bestLatency: UInt64?
        var previousBestLatency: UInt64?
        var latencyWindowStart: UInt64 = 0

        var rateWindowStart: UInt64 = 0
        var bytesInWindow = 0
        var lateInWindow = false

        func isLate(_ now: UInt64) -> Bool {
            guard clientConfirms, let oldest = unconfirmed.first, now > oldest else { return false }
            let base = min(bestLatency ?? .max, previousBestLatency ?? .max)
            let slack: UInt64 = isRemote ? 200_000_000 : 120_000_000
            return now - oldest > (base == .max ? 0 : base) + slack
        }
    }

    private let state = OSAllocatedUnfairLock(initialState: State())

    /// Bitrate limit, or nil on the local network, where the user's setting rules.
    var limitKbps: Int? {
        state.withLock { $0.isRemote ? $0.limitKbps : nil }
    }

    func reset(connection: ObjectIdentifier, isRemote: Bool) {
        state.withLock {
            $0 = State()
            $0.connection = connection
            $0.isRemote = isRemote
        }
    }

    /// Whether to encode a frame now.
    func admit(now: UInt64) -> Bool {
        state.withLock { state in
            if state.isLate(now) {
                state.lateInWindow = true
                return false
            }
            if state.isRemote, now < state.lastAdmitted + Self.remoteFrameIntervalNs { return false }
            state.lastAdmitted = now
            return true
        }
    }

    func isLate(now: UInt64) -> Bool {
        state.withLock { $0.isLate(now) }
    }

    /// `connection` tells apart a frame still on its way to a previous client.
    func frameSent(connection: ObjectIdentifier, bytes: Int, now: UInt64) {
        state.withLock { state in
            guard state.connection == connection else { return }
            state.bytesInWindow += bytes
            state.unconfirmed.append(now)
            // Without confirmations the list would grow forever.
            if !state.clientConfirms, state.unconfirmed.count > 600 { state.unconfirmed.removeFirst(300) }
        }
    }

    func frameConfirmed(now: UInt64) {
        let newLimit = state.withLock { state -> Int? in
            state.clientConfirms = true
            guard !state.unconfirmed.isEmpty else { return nil }
            let sent = state.unconfirmed.removeFirst()
            let latency = now > sent ? now - sent : 0
            if now - state.latencyWindowStart > Self.latencyWindowNs {
                state.previousBestLatency = state.bestLatency
                state.bestLatency = nil
                state.latencyWindowStart = now
            }
            state.bestLatency = min(state.bestLatency ?? .max, latency)
            return Self.adjustRate(&state, now: now)
        }
        if let newLimit { onLimitChanged?(newLimit) }
    }

    /// Once a second: down when frames arrived late, up while the limit is
    /// really being used. A still screen says nothing about the network.
    private static func adjustRate(_ state: inout State, now: UInt64) -> Int? {
        if state.rateWindowStart == 0 { state.rateWindowStart = now }
        let elapsed = now - state.rateWindowStart
        guard state.isRemote, elapsed >= rateWindowNs else { return nil }

        let usedKbps = Int(UInt64(state.bytesInWindow) * 8 * 1_000_000 / elapsed)
        var limit = state.limitKbps
        if state.lateInWindow {
            limit = max(minKbps, limit * 7 / 10)
        } else if usedKbps > limit * 6 / 10 {
            limit = min(maxKbps, limit * 11 / 10)
        }
        state.rateWindowStart = now
        state.bytesInWindow = 0
        state.lateInWindow = false
        guard limit != state.limitKbps else { return nil }
        state.limitKbps = limit
        return limit
    }
}
