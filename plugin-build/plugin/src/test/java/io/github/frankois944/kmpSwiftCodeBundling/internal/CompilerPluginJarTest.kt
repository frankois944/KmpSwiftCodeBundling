package io.github.frankois944.kmpSwiftCodeBundling.internal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.zip.ZipInputStream

/**
 * The compiler plugin is built once per Kotlin version; picking the wrong one fails inside the
 * Kotlin/Native compiler, far from the cause.
 */
class CompilerPluginJarTest {
    private fun jarFor(kotlinVersion: String) = CompilerPluginJar.fileName(kotlinVersion).removeSuffix(".jar")

    @Test
    fun `maps each supported minor to its own jar`() {
        assertEquals("compiler-plugin-kotlin-2.2", jarFor("2.2.21"))
        assertEquals("compiler-plugin-kotlin-2.3", jarFor("2.3.0"))
        assertEquals("compiler-plugin-kotlin-2.4", jarFor("2.4.10"))
        assertEquals("compiler-plugin-kotlin-2.5", jarFor("2.5.0"))
    }

    @Test
    fun `ignores the patch and any qualifier`() {
        assertEquals("compiler-plugin-kotlin-2.3", jarFor("2.3.21"))
        assertEquals("compiler-plugin-kotlin-2.4", jarFor("2.4.0-RC2"))
        assertEquals("compiler-plugin-kotlin-2.2", jarFor("2.2.0-Beta1"))
        assertEquals("compiler-plugin-kotlin-2.5", jarFor("2.5.0-RC2"))
    }

    @Test
    fun `falls back to the newest known variant for later versions`() {
        // Failing on the day a new Kotlin is released would be worse than trying.
        assertEquals("compiler-plugin-kotlin-2.5", jarFor("2.6.0"))
        assertEquals("compiler-plugin-kotlin-2.5", jarFor("3.0.0"))
    }

    /** The embedded jars and the version mapping must agree, or a supported version finds no jar. */
    @Test
    fun `lists every supported variant`() {
        assertEquals(listOf("2.2", "2.3", "2.4", "2.5"), CompilerPluginJar.variants)
    }

    @Test
    fun `rejects a kotlin version older than the plugin supports`() {
        val error = runCatching { CompilerPluginJar.fileName("2.1.21") }.exceptionOrNull()

        assertTrue(error?.message.orEmpty().contains("2.2 or newer"))
    }

    @Test
    fun `rejects a version it cannot read`() {
        assertTrue(runCatching { CompilerPluginJar.fileName("unknown") }.isFailure)
    }

    /**
     * 0.2.0 shipped a Gradle plugin whose compiler plugin was published nowhere. Every variant must
     * now be inside the plugin jar, and be a compiler plugin rather than an empty or misnamed file.
     */
    @Test
    fun `embeds every variant as a loadable compiler plugin`() {
        CompilerPluginJar.variants.forEach { variant ->
            val entries =
                CompilerPluginJar.open(CompilerPluginJar.resourcePath("$variant.0")).use { stream ->
                    ZipInputStream(stream).use { zip ->
                        generateSequence { zip.nextEntry?.name }.toSet()
                    }
                }

            assertTrue(
                "compiler-plugin-kotlin-$variant.jar has no CompilerPluginRegistrar service",
                "META-INF/services/org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar" in entries,
            )
            assertTrue(
                "compiler-plugin-kotlin-$variant.jar has no classes",
                entries.any { it.endsWith(".class") },
            )
        }
    }

    @Test
    fun `hashes an embedded jar`() {
        val path = CompilerPluginJar.resourcePath("2.4.0")

        assertEquals(64, CompilerPluginJar.sha256(path).length)
        assertEquals(CompilerPluginJar.sha256(path), CompilerPluginJar.sha256(path))
    }
}
