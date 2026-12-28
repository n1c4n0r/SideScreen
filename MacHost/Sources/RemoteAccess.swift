import Foundation

/// Acceso desde fuera de casa: arranca el puente (carpeta remote) mientras el
/// servidor está en marcha y traduce sus avisos. Se usa en el hilo principal.
final class RemoteAccess {
    enum Status: Equatable {
        case off
        case starting
        case needsLogin(URL)
        case needsApproval
        case running(ip: String)
        case failed(String)
    }

    /// Una línea de la salida del puente (event, en remote/main.go).
    struct Event: Decodable {
        let state: String
        let url: String?
        let ip: String?
        let message: String?

        var status: Status? {
            switch state {
            case "starting": return .starting
            case "login": return url.flatMap(URL.init(string:)).map { .needsLogin($0) }
            case "approval": return .needsApproval
            case "running": return ip.map { .running(ip: $0) }
            case "error": return .failed(message ?? "Unknown error")
            default: return nil
            }
        }
    }

    var onStatus: ((Status) -> Void)?

    private struct Route: Equatable {
        let port: UInt16
        let relayPort: UInt16
    }

    private var route: Route?
    private var process: Process?
    private var status = Status.off

    /// Pasa a `relayPort`, en este Mac, lo que llegue a `port` por la red
    /// privada. Sin `relayPort`, lo apaga.
    func update(port: UInt16, relayPort: UInt16?) {
        let wanted = relayPort.map { Route(port: port, relayPort: $0) }
        guard wanted != route else { return }
        route = wanted
        stop()
        if wanted == nil {
            set(.off)
        } else {
            launch()
        }
    }

    private func set(_ newStatus: Status) {
        status = newStatus
        onStatus?(newStatus)
    }

    private func stop() {
        process?.terminationHandler = nil
        process?.terminate()
        process = nil
    }

    private func launch() {
        guard let route else { return }
        set(.starting)

        let helper = Process()
        helper.executableURL = Bundle.main.bundleURL.appendingPathComponent("Contents/MacOS/sidescreen-remote")
        helper.arguments = [
            "-dir", Self.stateDirectory.path,
            "-hostname", "sidescreen-mac",
            "-serve", String(route.port),
            "-target", "127.0.0.1:\(route.relayPort)"
        ]
        // El puente termina cuando se cierra esta entrada, también si la app se cuelga.
        helper.standardInput = Pipe()
        let output = Pipe()
        helper.standardOutput = output
        helper.standardError = FileHandle.nullDevice

        var pending = Data()
        output.fileHandleForReading.readabilityHandler = { [weak self, weak helper] handle in
            let data = handle.availableData
            if data.isEmpty {
                handle.readabilityHandler = nil
                return
            }
            pending.append(data)
            while let end = pending.firstIndex(of: UInt8(ascii: "\n")) {
                let line = Data(pending[pending.startIndex..<end])
                pending.removeSubrange(pending.startIndex...end)
                guard let event = try? JSONDecoder().decode(Event.self, from: line), let status = event.status else { continue }
                DispatchQueue.main.async {
                    guard let self, let helper, self.process === helper else { return }
                    self.set(status)
                }
            }
        }
        helper.terminationHandler = { [weak self] ended in
            DispatchQueue.main.async {
                guard let self, self.process === ended else { return }
                self.process = nil
                debugLog("Remote access helper ended with code \(ended.terminationStatus)")
                if case .failed = self.status {} else {
                    self.set(.failed("The connection helper stopped"))
                }
                // Lo normal es que sea la red: se vuelve a intentar.
                DispatchQueue.main.asyncAfter(deadline: .now() + 10) {
                    if self.process == nil { self.launch() }
                }
            }
        }

        process = helper
        do {
            try helper.run()
        } catch {
            process = nil
            debugLog("Remote access helper failed to start: \(error)")
            set(.failed("This build does not include remote access"))
        }
    }

    private static var stateDirectory: URL {
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        return support.appendingPathComponent("SideScreen/remote", isDirectory: true)
    }
}
