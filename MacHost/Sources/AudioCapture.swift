import CoreAudio
import CoreMedia
import Foundation
@preconcurrency import ScreenCaptureKit

/// Sound format on the wire (type 42): 16-bit little-endian PCM, interleaved.
/// Uncompressed is 1.5 Mbps, nothing next to the video, and adds no codec delay.
/// Mirrors AudioPlayer.kt.
enum AudioFormat {
    static let sampleRate = 48_000
    static let channels = 2

    /// Interleave two channels of float samples; louder than full scale is clipped.
    static func pcm16(left: UnsafeBufferPointer<Float>, right: UnsafeBufferPointer<Float>) -> Data {
        let frames = min(left.count, right.count)
        var samples = [Int16](repeating: 0, count: frames * channels)
        for frame in 0..<frames {
            samples[2 * frame] = int16(left[frame])
            samples[2 * frame + 1] = int16(right[frame])
        }
        return samples.withUnsafeBytes { Data($0) }
    }

    /// Already interleaved stereo.
    static func pcm16(interleaved: UnsafeBufferPointer<Float>) -> Data {
        let samples = interleaved.map(int16)
        return samples.withUnsafeBytes { Data($0) }
    }

    private static func int16(_ value: Float) -> Int16 {
        // NaN fails both comparisons and would trap in the conversion.
        guard value.isFinite else { return 0 }
        return Int16(max(-1, min(1, value)) * 32_767).littleEndian
    }
}

/// Captures everything the Mac plays, in a stream of its own: the video one is
/// torn down and rebuilt on resolution changes, wake and fallback, and the
/// sound should not drop out with it. Call it on the main thread.
final class AudioCapture {
    /// Called on a background queue with a chunk in AudioFormat.
    var onAudio: ((Data) -> Void)? {
        didSet { output.onAudio = onAudio }
    }

    private let output = AudioOutput()
    private let queue = DispatchQueue(label: "audioCapture", qos: .userInteractive)
    private var stream: SCStream?
    private var isActive = false
    /// Bumped on every change, so a start that was overtaken gives up.
    private var generation = 0

    init() {
        output.onStopped = { [weak self] in
            // Display sleep ends the capture; try again until it is switched off.
            DispatchQueue.main.asyncAfter(deadline: .now() + 3) {
                guard let self, self.isActive else { return }
                self.restart()
            }
        }
    }

    func setActive(_ active: Bool) {
        guard active != isActive else { return }
        isActive = active
        restart()
    }

    private func restart() {
        generation += 1
        let current = generation
        let previous = stream
        stream = nil
        Task { @MainActor in
            if let previous {
                try? await previous.stopCapture()
            }
            guard self.isActive, current == self.generation else { return }
            do {
                let started = try await self.startStream()
                if self.isActive, current == self.generation {
                    self.stream = started
                    debugLog("Audio capture started")
                } else {
                    try? await started.stopCapture()
                }
            } catch {
                debugLog("Audio capture failed: \(error)")
                self.output.onStopped?()
            }
        }
    }

    private func startStream() async throws -> SCStream {
        let content = try await SCShareableContent.excludingDesktopWindows(false, onScreenWindowsOnly: false)
        guard let display = content.displays.first else {
            throw NSError(domain: "AudioCapture", code: 1,
                          userInfo: [NSLocalizedDescriptionKey: "No display to capture sound from"])
        }
        let filter = SCContentFilter(display: display, excludingApplications: [], exceptingWindows: [])

        let config = SCStreamConfiguration()
        config.capturesAudio = true
        config.excludesCurrentProcessAudio = true
        config.sampleRate = AudioFormat.sampleRate
        config.channelCount = AudioFormat.channels
        // A stream always has a picture: make it tiny and slow, nobody reads it.
        config.width = 16
        config.height = 16
        config.minimumFrameInterval = CMTime(value: 1, timescale: 1)

        let stream = SCStream(filter: filter, configuration: config, delegate: output)
        try stream.addStreamOutput(output, type: .audio, sampleHandlerQueue: queue)
        try await stream.startCapture()
        return stream
    }
}

private final class AudioOutput: NSObject, SCStreamOutput, SCStreamDelegate {
    var onAudio: ((Data) -> Void)?
    var onStopped: (() -> Void)?

    func stream(_ stream: SCStream, didStopWithError error: Error) {
        debugLog("Audio capture stopped: \(error.localizedDescription)")
        onStopped?()
    }

    func stream(_ stream: SCStream, didOutputSampleBuffer sampleBuffer: CMSampleBuffer, of type: SCStreamOutputType) {
        guard type == .audio, sampleBuffer.isValid, let onAudio else { return }
        let chunk = try? sampleBuffer.withAudioBufferList { buffers, _ -> Data? in
            guard let first = buffers.first else { return nil }
            let left = Self.samples(first)
            if buffers.count >= 2 {
                return AudioFormat.pcm16(left: left, right: Self.samples(buffers[1]))
            }
            return first.mNumberChannels == 2
                ? AudioFormat.pcm16(interleaved: left)
                : AudioFormat.pcm16(left: left, right: left)
        }
        // Silence is not worth the traffic: the tablet just waits.
        if let data = chunk, data.contains(where: { $0 != 0 }) {
            onAudio(data)
        }
    }

    private static func samples(_ buffer: AudioBuffer) -> UnsafeBufferPointer<Float> {
        UnsafeBufferPointer(
            start: buffer.mData.map { UnsafePointer($0.assumingMemoryBound(to: Float.self)) },
            count: buffer.mData == nil ? 0 : Int(buffer.mDataByteSize) / MemoryLayout<Float>.size
        )
    }
}
