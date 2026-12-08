package io.github.frankois944.kmpSwiftCodeBundling

import io.github.frankois944.kmpSwiftCodeBundling.ToolchainProject.Companion.FRAMEWORK_NAME
import io.github.frankois944.kmpSwiftCodeBundling.ToolchainProject.Companion.assumeToolchainCanRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Builds `example-toolchain/`, the example at the root of the repository, with the real `kotlin` CLI.
 *
 * The end-to-end case is checked on the example and not on a fixture on purpose: a fixture that
 * agrees with the README only by chance is worth little, and the example is what a consumer copies.
 * The only thing added here is a `mavenLocal` repository, so the artifact this build publishes is
 * the one the toolchain resolves.
 *
 * Both platforms of the example are built, device included: the toolchain links one framework per
 * platform, each from a Swift compilation of its own, and the device slice is the one a release
 * ships.
 */
class ToolchainExampleIntegrationTest {
    @JvmField
    @Rule
    var temporaryFolder: TemporaryFolder = TemporaryFolder()

    private lateinit var project: ToolchainProject

    @Before
    fun setUp() {
        assumeToolchainCanRun()
        project = ToolchainProject(temporaryFolder.root)
        project.copyExample()
    }

    @Test
    fun `compiles the bundled swift into every framework of the example app`() {
        // The framework tasks alone, not `build`: everything after them is Xcode compiling and
        // signing the app, and the framework is where this plugin's work ends.
        val frameworkTasks =
            project.taskIds {
                it.startsWith(":app:") && it.contains("framework", ignoreCase = true) && it.endsWith("Debug")
            }
        assertEquals(
            "one framework task per platform of the app was expected, got $frameworkTasks",
            PLATFORMS.size,
            frameworkTasks.size,
        )

        frameworkTasks.forEach { task -> project.succeed("task", task) }

        // Not the flat copy the plugin keeps in its work directory - the headers, module map and
        // apinotes swiftc compiles the bundled Swift against, which is a sibling of the real
        // framework on purpose and is not a product.
        val bundles =
            project
                .outputs("$FRAMEWORK_NAME.framework")
                .filterNot { WORK_DIRECTORY in it.path }
        val paths = bundles.map { it.path }
        assertEquals("one framework per platform was expected, got $paths", PLATFORMS.size, bundles.size)
        // The device slice is the one a release ships, and it is a Swift compilation of its own -
        // another target triple, another set of object files, another `.swiftmodule` to install.
        PLATFORMS.forEach { platform ->
            assertTrue(
                "nothing was built for $platform: $paths",
                bundles.any { it.path.contains(platform, ignoreCase = true) },
            )
        }

        bundles.forEach { bundle ->
            assertTrue(
                "no Swift symbol in ${bundle.path}",
                bundle.resolve(FRAMEWORK_NAME).hasSymbol("SwiftGreeter"),
            )
            // The Swift of the platform-qualified directory travelled too, UIKit and all.
            assertTrue(
                "the iOS-only Swift of the library is missing from ${bundle.path}",
                bundle.resolve(FRAMEWORK_NAME).hasSymbol("IosOnlyGreeter"),
            )
            assertTrue(
                "no Swift module in ${bundle.path}",
                bundle.resolve("Modules/$FRAMEWORK_NAME.swiftmodule").isDirectory,
            )
            assertTrue(
                "${bundle.path} does not declare the Swift overlay in its module map",
                bundle.resolve("Modules/module.modulemap").readText().contains("module $FRAMEWORK_NAME.Swift"),
            )
            // The app module must hold its entry point in `src`, where the plugin also looks for
            // Swift - but that module has no Kotlin, so the compiler is never given its sources and
            // the entry point stays Xcode's business. A `.kt` file beside it would change that.
            assertFalse(
                "the app's own entry point was compiled into ${bundle.path}",
                bundle.resolve(FRAMEWORK_NAME).hasSymbol("ExampleApp"),
            )
        }
    }

    private fun File.hasSymbol(name: String): Boolean =
        ProcessBuilder("nm", "-gU", absolutePath)
            .redirectErrorStream(true)
            .start()
            .inputStream
            .bufferedReader()
            .useLines { lines -> lines.any { it.contains(name) } }

    private companion object {
        /** The directory the plugin derives from the framework's output path, and works in. */
        const val WORK_DIRECTORY = "swift-code-bundling"

        /** The platforms `example-toolchain/app` declares, and one framework is linked per entry. */
        val PLATFORMS = listOf("iosArm64", "iosSimulatorArm64")
    }
}
