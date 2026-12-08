package io.github.frankois944.kmpSwiftCodeBundling

import io.github.frankois944.kmpSwiftCodeBundling.ToolchainProject.Companion.assumeToolchainCanRun
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The feature under the real Kotlin Toolchain CLI - no Gradle at all.
 *
 * `KotlinToolchainStyleIntegrationTest` proves the compiler half stands on its own by handing the
 * jar to the compiler from a Gradle build; this proves the half that is not ours works too: the
 * toolchain resolving the published artifact by coordinates and handing it to the compiler. It is
 * the difference between "the compiler plugin would work there" and "it does".
 *
 * The cases here are the ones a fixture states better than an example would - one module, and a
 * deliberately wrong artifact. The end-to-end case belongs to the example a consumer copies, and
 * lives in `ToolchainExampleIntegrationTest`.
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

    private companion object {
        const val SHARED = "shared"

        /** Where step 2 writes, and step 3 reads: the contract between the two halves. */
        const val BUNDLED_SWIFT_PREFIX = "default/swift-code-bundling/swift/"
    }
}
