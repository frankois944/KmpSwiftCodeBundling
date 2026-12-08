import KotlinModules
import SwiftUI

/// The entry point the toolchain requires of an `ios/app`, which Xcode compiles - not this plugin.
///
/// It is left alone only because this module holds no Kotlin: a module with no `.kt` file is not
/// compiled at all, so its `.swift` is never collected. Put a Kotlin file beside this one and the
/// entry point would be bundled into the framework as well.
@main
struct ExampleApp: App {
    var body: some Scene {
        WindowGroup {
            // Written in Swift, bundled into the framework from `shared`, and reached through the
            // same import as the Kotlin API - a consumer cannot tell the two apart.
            Text(SwiftGreeter.greet("Kotlin Toolchain"))
        }
    }
}
