import SwiftUI

/// Same job as SwiftUI's `@State`. In the macOS 27 SDK `@State` is a macro whose
/// plugin only ships with Xcode, so using it breaks builds that rely on the
/// Command Line Tools. This one is a plain property wrapper.
@propertyWrapper
struct LocalState<Value>: DynamicProperty {
    private final class Box: ObservableObject {
        @Published var value: Value

        init(_ value: Value) {
            self.value = value
        }
    }

    @StateObject private var box: Box

    init(wrappedValue: Value) {
        _box = StateObject(wrappedValue: Box(wrappedValue))
    }

    init() where Value: ExpressibleByNilLiteral {
        self.init(wrappedValue: nil)
    }

    var wrappedValue: Value {
        get { box.value }
        nonmutating set { box.value = newValue }
    }

    var projectedValue: Binding<Value> {
        let box = self.box
        return Binding(get: { box.value }, set: { box.value = $0 })
    }
}
