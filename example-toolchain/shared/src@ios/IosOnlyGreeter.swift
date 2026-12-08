import UIKit

/// Swift that only the iOS platforms of this module should get.
///
/// `UIKit` would not compile for a macOS or a watchOS target, so the file lives in the
/// platform-qualified directory and travels exactly as far as the Kotlin beside it. The rule is the
/// one Kotlin already follows - the Swift of a source directory reaches the frameworks its Kotlin
/// reaches.
public enum IosOnlyGreeter {
    public static func deviceGreeting() -> String {
        SwiftGreeter.greet(UIDevice.current.name)
    }
}
