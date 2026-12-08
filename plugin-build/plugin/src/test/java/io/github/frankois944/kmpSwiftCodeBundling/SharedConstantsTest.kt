package io.github.frankois944.kmpSwiftCodeBundling

import io.github.frankois944.kmpSwiftCodeBundling.internal.CompilerPluginJar
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.lang.reflect.Modifier
import java.net.URLClassLoader

/**
 * The two halves of the plugin share their constants by duplication: the compiler plugin runs inside
 * the Kotlin/Native compiler and must never reach the Gradle classpath, so it cannot be a dependency
 * of the Gradle plugin, and `SwiftBundling` says in words to keep it in sync with
 * `SwiftBundlingPluginIds`. Nothing made that happen until this test.
 *
 * It reads the constants out of the embedded jars by reflection - the jars that ship, not the
 * sources - so a variant left behind by a rebuild is caught too. A plugin id or an option name that
 * drifted would otherwise be silent: the compiler simply never receives the option, and the Swift is
 * compiled with a default nobody asked for.
 */
class SharedConstantsTest {
    @JvmField
    @Rule
    var temporaryFolder: TemporaryFolder = TemporaryFolder()

    @Test
    fun `every embedded compiler plugin agrees on the plugin id and the option names`() {
        val expected = sharedConstants(SwiftBundling::class.java)
        // The count is spelled out so that a constant leaving the shared set - renamed out of the
        // shape this test looks for - fails here instead of quietly narrowing what is compared.
        assertEquals("the shared constants of the Gradle plugin are not the expected ones", SHARED_COUNT, expected.size)

        forEachEmbeddedVariant { variant, loader ->
            assertEquals(
                "compiler-plugin-kotlin-$variant disagrees with the Gradle plugin",
                expected,
                sharedConstants(loader.loadClass(PLUGIN_IDS_CLASS)),
            )
        }
    }

    /**
     * The path inside a klib is the contract between the two halves of the pipeline: the Gradle side
     * writes there, the compiler side reads from there, and a published module built by one has to
     * be readable by the other.
     */
    @Test
    fun `every embedded compiler plugin agrees on where the swift sits inside a klib`() {
        forEachEmbeddedVariant { variant, loader ->
            assertEquals(
                "compiler-plugin-kotlin-$variant bundles the Swift somewhere else",
                SwiftBundling.KLIB_SWIFT_DIRECTORY,
                constantsOf(loader.loadClass(UNPACKING_CLASS))["KLIB_SWIFT_DIRECTORY"],
            )
        }
    }

    private fun forEachEmbeddedVariant(check: (String, ClassLoader) -> Unit) {
        CompilerPluginJar.variants.forEach { variant ->
            val jar = temporaryFolder.newFile("compiler-plugin-kotlin-$variant.jar")
            CompilerPluginJar.open(CompilerPluginJar.resourcePath("$variant.0")).use { embedded ->
                jar.outputStream().use { file -> embedded.copyTo(file) }
            }
            // The jar's own classes resolve from it; the Kotlin runtime comes from this test's
            // classpath. Nothing in it is called, so the Kotlin/Native API it compiles against -
            // absent here, and deliberately so - is never resolved.
            URLClassLoader(arrayOf(jar.toURI().toURL()), javaClass.classLoader).use { loader ->
                check(variant, loader)
            }
        }
    }

    /** Only what both sides have to agree on: the plugin id and the option names. */
    private fun sharedConstants(type: Class<*>): Map<String, String> =
        constantsOf(type).filterKeys { it == "COMPILER_PLUGIN_ID" || it.startsWith("OPTION_") }

    /** The `const val`s of an object, which Kotlin compiles to static fields of its class. */
    private fun constantsOf(type: Class<*>): Map<String, String> =
        type.fields
            .filter { field -> Modifier.isStatic(field.modifiers) && field.type == String::class.java }
            .associate { field -> field.name to field.get(null) as String }

    private companion object {
        /** The plugin id, plus one per `swiftCodeBundling` option the compiler plugin reads. */
        const val SHARED_COUNT = 6

        const val PLUGIN_IDS_CLASS = "io.github.frankois944.kmpSwiftCodeBundling.compiler.SwiftBundlingPluginIds"

        const val UNPACKING_CLASS = "io.github.frankois944.kmpSwiftCodeBundling.compiler.BundledSwiftUnpacking"
    }
}
