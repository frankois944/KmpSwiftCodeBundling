import Foundation

/// Swift bundled into the framework this module's Kotlin ends up in.
///
/// It sits beside the Kotlin, in the same source directory, and there is no `swift` directory to
/// declare: the compiler plugin looks for `*.swift` in the source directories it is handed.
///
/// Declarations must be explicitly `public`: unlike Kotlin, Swift defaults to `internal`, so
/// anything without a visibility modifier would be invisible to the consumers of the framework.
public enum SwiftGreeter {
    /// Calls the Kotlin of this very module. The bundled Swift is compiled as an overlay of the
    /// framework's own module, so the Kotlin API is simply in scope - no import, no bridging header.
    public static func greet(_ name: String) -> String {
        Greeting().greet(name: name)
    }
}
