package io.github.frankois944.kmpSwiftCodeBundling

import io.github.frankois944.kmpSwiftCodeBundling.ToolchainProject.Companion.FRAMEWORK_NAME
import io.github.frankois944.kmpSwiftCodeBundling.ToolchainProject.Companion.assumeToolchainCanRun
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
    fun `compiles the bundled swift into the framework of the example app`() {
        // The framework task alone, not `build`: everything after it is Xcode compiling the app, and
        // the framework is where this plugin's work ends.
        val framework =
            project.taskId {
                it.startsWith(":app:") && it.contains("framework", ignoreCase = true) && it.endsWith("Debug")
            }

        project.succeed("task", framework)

        val bundle = project.output("$FRAMEWORK_NAME.framework")
        assertTrue(
            "no Swift symbol in the framework",
            bundle.resolve(FRAMEWORK_NAME).hasSymbol("SwiftGreeter"),
        )
        // The Swift of the platform-qualified directory travelled too, UIKit and all.
        assertTrue(
            "the iOS-only Swift of the library is missing",
            bundle.resolve(FRAMEWORK_NAME).hasSymbol("IosOnlyGreeter"),
        )
        assertTrue(
            "no Swift module in the framework",
            bundle.resolve("Modules/$FRAMEWORK_NAME.swiftmodule").isDirectory,
        )
        assertTrue(
            "the framework module map does not declare the Swift overlay",
            bundle.resolve("Modules/module.modulemap").readText().contains("module $FRAMEWORK_NAME.Swift"),
        )
        // The app module must hold its entry point in `src`, where the plugin also looks for Swift -
        // but that module has no Kotlin, so the compiler is never given its sources and the entry
        // point stays Xcode's business. A `.kt` file beside it would change that, silently.
        assertFalse(
            "the app's own entry point was compiled into the framework",
            bundle.resolve(FRAMEWORK_NAME).hasSymbol("ExampleApp"),
        )
    }

    private fun File.hasSymbol(name: String): Boolean =
        ProcessBuilder("nm", "-gU", absolutePath)
            .redirectErrorStream(true)
            .start()
            .inputStream
            .bufferedReader()
            .useLines { lines -> lines.any { it.contains(name) } }
}
