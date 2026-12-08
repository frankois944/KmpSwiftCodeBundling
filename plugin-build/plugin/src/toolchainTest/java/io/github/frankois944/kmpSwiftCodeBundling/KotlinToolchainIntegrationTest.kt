package io.github.frankois944.kmpSwiftCodeBundling

import io.github.frankois944.kmpSwiftCodeBundling.ToolchainProject.Companion.FRAMEWORK_NAME
import io.github.frankois944.kmpSwiftCodeBundling.ToolchainProject.Companion.assumeToolchainCanRun
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The feature under the real Kotlin Toolchain CLI - no Gradle at all.
 *
 * `KotlinToolchainStyleIntegrationTest` proves the compiler half stands on its own by handing the
 * jar to the compiler from a Gradle build; this proves the half that is not ours works too: the
 * toolchain resolving the published artifact by coordinates, passing it to the klib compilations and
 * to the framework link, and the options arriving as a map of static strings. It is the difference
 * between "the compiler plugin would work there" and "it does".
 */
class KotlinToolchainIntegrationTest {
    @JvmField
    @Rule
    var temporaryFolder: TemporaryFolder = TemporaryFolder()

    private lateinit var project: ToolchainProject

    @Before
    fun setUp() {
        assumeToolchainCanRun()
        project = ToolchainProject(temporaryFolder.root)
    }

    @Test
    fun `bundles the swift of a library module into its klib`() {
        project.project(SHARED)
        project.libraryModule(SHARED)
        project.write("$SHARED/src/Greeting.kt", "fun greeting(): String = \"hello\"")
        // The Kotlin file is not decoration: the compiler is handed source *files*, so a directory
        // holding Swift alone is one the plugin never hears about.
        project.write("$SHARED/src@ios/Platform.kt", "fun platform(): String = \"ios\"")
        project.write(
            "$SHARED/src@ios/SwiftGreeter.swift",
            """
            public enum SwiftGreeter {
                public static func greet(_ name: String) -> String { "Hello \(name) from Swift" }
            }
            """,
        )

        project.succeed("build")

        val entries = project.klibEntries(project.output("$SHARED.klib"))
        assertTrue(
            "the Swift is not in the klib: $entries",
            BUNDLED_SWIFT_PREFIX + "SwiftGreeter.swift" in entries,
        )
    }

    @Test
    fun `compiles the swift of a library into the framework of an ios app`() {
        project.project(SHARED, APP)
        project.libraryModule(SHARED)
        project.iosAppModule(APP, libraries = listOf(SHARED))
        project.write("$SHARED/src/Greeting.kt", "fun greeting(): String = \"hello\"")
        project.write("$SHARED/src@ios/Platform.kt", "fun platform(): String = \"ios\"")
        project.write(
            "$SHARED/src@ios/SwiftGreeter.swift",
            """
            public enum SwiftGreeter {
                public static func greet(_ name: String) -> String { "Hello \(name) from Swift" }
            }
            """,
        )

        // The framework task alone, not `build`: everything after it is Xcode compiling the app, and
        // the framework is where this plugin's work ends.
        val framework =
            project.taskId {
                it.startsWith(":$APP:") && it.contains("framework", ignoreCase = true) && it.endsWith("Debug")
            }
        project.succeed("task", framework)

        val bundle = project.output("$FRAMEWORK_NAME.framework")
        assertTrue(
            "no Swift symbol in the framework",
            bundle.resolve(FRAMEWORK_NAME).hasSymbol("SwiftGreeter"),
        )
        assertTrue(
            "no Swift module in the framework",
            bundle.resolve("Modules/$FRAMEWORK_NAME.swiftmodule").isDirectory,
        )
        assertTrue(
            "the framework module map does not declare the Swift overlay",
            bundle.resolve("Modules/module.modulemap").readText().contains("module $FRAMEWORK_NAME.Swift"),
        )
        // An `ios/app` module must hold its entry point in `src`, where the plugin also looks for
        // Swift - but that module has no Kotlin, so the compiler is never given its sources and the
        // entry point stays Xcode's business.
        assertFalse(
            "the app's own entry point was compiled into the framework",
            bundle.resolve(FRAMEWORK_NAME).hasSymbol("FixtureApp"),
        )
    }

    /**
     * The whole reason the version guard exists: here the user picks the artifact themselves, and
     * nothing in the toolchain checks that it matches the Kotlin they build with. Without the guard
     * this comes out of the linker as a `NoSuchMethodError`.
     */
    @Test
    fun `says plainly when the artifact does not match the kotlin version`() {
        val newer = ToolchainProject.VARIANT_NEWER_THAN_KOTLIN
        assumeTrue("needs a published build newer than Kotlin ${ToolchainProject.KOTLIN_VERSION}", newer != null)

        project.project(SHARED)
        project.libraryModule(SHARED, variant = newer!!)
        project.write("$SHARED/src/Greeting.kt", "fun greeting(): String = \"hello\"")

        val result = project.run("build")

        assertTrue("the build was expected to fail", result.exitCode != 0)
        assertTrue(
            "the mismatch was not reported: ${result.output}",
            result.output.contains("is built for Kotlin") &&
                result.output.contains("compiler-plugin-kotlin-${ToolchainProject.COMPILER_PLUGIN_VARIANT}"),
        )
    }

    private fun File.hasSymbol(name: String): Boolean =
        ProcessBuilder("nm", "-gU", absolutePath)
            .redirectErrorStream(true)
            .start()
            .inputStream
            .bufferedReader()
            .useLines { lines -> lines.any { it.contains(name) } }

    private companion object {
        const val SHARED = "shared"
        const val APP = "app"

        /** Where step 2 writes, and step 3 reads: the contract between the two halves. */
        const val BUNDLED_SWIFT_PREFIX = "default/swift-code-bundling/swift/"
    }
}
