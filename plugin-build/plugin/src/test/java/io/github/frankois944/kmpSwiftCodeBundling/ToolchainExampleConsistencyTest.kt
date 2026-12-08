package io.github.frankois944.kmpSwiftCodeBundling

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * `example-toolchain/` is documentation that runs: a consumer copies its `module.yaml` and gets a
 * working build. But a Kotlin Toolchain module names the Kotlin version and the compiler plugin
 * artifact by hand, so a release or a Kotlin bump leaves it pinning something that no longer exists
 * - and nobody notices, because `toolchainTest` only runs on macOS, on `main`.
 *
 * This runs everywhere and on every change, and only reads the files.
 */
class ToolchainExampleConsistencyTest {
    @Test
    fun `the example pins the kotlin version this build is cut against`() {
        modules().forEach { module ->
            assertTrue(
                "${module.parentFile.name}/${module.name} does not pin Kotlin $KOTLIN_VERSION",
                "version: $KOTLIN_VERSION" in module.readText(),
            )
        }
    }

    @Test
    fun `the example asks for the compiler plugin this build publishes`() {
        val variant = KOTLIN_VERSION.split('.').take(2).joinToString(".")
        val coordinates =
            "${SwiftBundling.COMPILER_PLUGIN_ID}:compiler-plugin-kotlin-$variant:$PLUGIN_VERSION"

        modules().forEach { module ->
            assertTrue(
                "${module.parentFile.name}/${module.name} does not ask for $coordinates",
                coordinates in module.readText(),
            )
        }
    }

    /** Every module of the example: the plugin has to be declared in each one of them. */
    private fun modules(): List<File> =
        EXAMPLE
            .walkTopDown()
            .filter { it.name == "module.yaml" }
            .toList()
            .also { modules -> assertTrue("no module.yaml under $EXAMPLE", modules.size > 1) }

    private companion object {
        val EXAMPLE: File
            get() =
                File(
                    System.getProperty("toolchainExample")
                        ?: error("toolchainExample system property is not set"),
                )

        val KOTLIN_VERSION: String
            get() = System.getProperty("kotlinVersion") ?: error("kotlinVersion system property is not set")

        val PLUGIN_VERSION: String
            get() = System.getProperty("pluginVersion") ?: error("pluginVersion system property is not set")
    }
}
