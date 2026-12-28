import CoreGraphics
import Foundation

/// Keyboard input from the tablet (wire type 40):
/// [kind][modifiers][count][count × 3 bytes], each unit being 16 bits split in
/// 2 + 7 + 7. Every byte has the high bit set. Mirrors KeyboardWire.kt.
enum KeyboardWire {
    enum Kind: UInt8 {
        case text = 1
        case key = 2
    }

    struct Message: Equatable {
        let kind: Kind
        let modifiers: UInt8
        /// UTF-16 text, or a single macOS virtual key code.
        let units: [UInt16]
    }

    static let headerLength = 3
    static let maxUnits = 64

    /// Header plus units, or nil when the count byte makes no sense.
    static func payloadLength(countByte: UInt8) -> Int? {
        let count = Int(countByte & 0x7F)
        guard countByte & 0x80 != 0, count >= 1, count <= maxUnits else { return nil }
        return headerLength + 3 * count
    }

    static func decode(_ payload: [UInt8]) -> Message? {
        guard payload.count >= headerLength,
              payloadLength(countByte: payload[2]) == payload.count,
              payload.allSatisfy({ $0 & 0x80 != 0 }),
              let kind = Kind(rawValue: payload[0] & 0x7F) else { return nil }

        var units: [UInt16] = []
        for offset in stride(from: headerLength, to: payload.count, by: 3) {
            let high = UInt16(payload[offset] & 0x03) << 14
            let middle = UInt16(payload[offset + 1] & 0x7F) << 7
            let low = UInt16(payload[offset + 2] & 0x7F)
            units.append(high | middle | low)
        }
        return Message(kind: kind, modifiers: payload[1] & 0x0F, units: units)
    }
}

/// Types what the tablet sends into the frontmost app.
enum KeyboardInjector {
    static func inject(_ message: KeyboardWire.Message, source: CGEventSource?) {
        let flags = eventFlags(message.modifiers)
        switch message.kind {
        case .key:
            guard let code = message.units.first else { return }
            post(keyCode: CGKeyCode(code), flags: flags.union(implicitFlags(code)), text: nil, source: source)

        case .text:
            for character in String(decoding: message.units, as: UTF16.self) {
                let key = character.lowercased().first.flatMap { keyCodes[$0] }
                if flags.isEmpty {
                    // Text goes in as Unicode, so the Mac's keyboard layout does not matter.
                    post(keyCode: key ?? 0, flags: [], text: Array(String(character).utf16), source: source)
                } else if let key {
                    // Shortcuts need the real key. Characters without a known one are
                    // skipped: key 0 is "A", and ⌘A would be a nasty surprise.
                    let shift: CGEventFlags = character.isUppercase ? .maskShift : []
                    post(keyCode: key, flags: flags.union(shift), text: nil, source: source)
                }
            }
        }
    }

    static func eventFlags(_ modifiers: UInt8) -> CGEventFlags {
        var flags: CGEventFlags = []
        if modifiers & 1 != 0 { flags.insert(.maskCommand) }
        if modifiers & 2 != 0 { flags.insert(.maskAlternate) }
        if modifiers & 4 != 0 { flags.insert(.maskControl) }
        if modifiers & 8 != 0 { flags.insert(.maskShift) }
        return flags
    }

    /// Real arrow keys carry these flags; system shortcuts such as ⌃→ check them.
    private static func implicitFlags(_ code: UInt16) -> CGEventFlags {
        (123...126).contains(code) ? [.maskNumericPad, .maskSecondaryFn] : []
    }

    private static func post(keyCode: CGKeyCode, flags: CGEventFlags, text: [UniChar]?, source: CGEventSource?) {
        for isDown in [true, false] {
            guard let event = CGEvent(keyboardEventSource: source, virtualKey: keyCode, keyDown: isDown) else { continue }
            event.flags = flags
            if let text {
                event.keyboardSetUnicodeString(stringLength: text.count, unicodeString: text)
            }
            event.post(tap: .cghidEventTap)
        }
    }

    /// Keys in the same place on the US and Spanish QWERTY layouts.
    static let keyCodes: [Character: CGKeyCode] = [
        "a": 0, "s": 1, "d": 2, "f": 3, "h": 4, "g": 5, "z": 6, "x": 7, "c": 8, "v": 9,
        "b": 11, "q": 12, "w": 13, "e": 14, "r": 15, "y": 16, "t": 17,
        "1": 18, "2": 19, "3": 20, "4": 21, "6": 22, "5": 23, "9": 25, "7": 26, "8": 28, "0": 29,
        "o": 31, "u": 32, "i": 34, "p": 35, "l": 37, "j": 38, "k": 40,
        ",": 43, "n": 45, "m": 46, ".": 47, " ": 49
    ]
}
