package io.github.frankois944.kmpSwiftCodeBundling

import java.io.File

/**
 * The compiler plugin jar, as something that can be passed to a compiler with `-Xplugin=`.
 *
 * The Gradle plugin extracts it from its own jar at build time; a build tool that knows nothing about
 * this project resolves it from a Maven repository instead. Either way what reaches the compiler is
 * this file, which is why a test can hand it over directly and stand in for such a build tool.
 *
 * Found by listing the directory the jars are embedded in rather than by naming one: the test then
 * keeps working when a Kotlin version is added.
 */
internal object CompilerPluginArtifact {
    private const val RESOURCE_DIRECTORY = "/io/github/frankois944/kmpSwiftCodeBundling/compiler-plugins"
    private const val JAR_PREFIX = "compiler-plugin-kotlin-"

    /** The variant built for [kotlinVersion], or the newest one when it is newer than all of them. */
    fun forKotlin(kotlinVersion: String): File {
        val variants =
            directory()
                .listFiles()
                .orEmpty()
                .filter { it.name.startsWith(JAR_PREFIX) && it.extension == "jar" }
                .associateBy { it.name.removePrefix(JAR_PREFIX).removeSuffix(".jar") }

        check(variants.isNotEmpty()) { "No compiler plugin jar is embedded in $RESOURCE_DIRECTORY." }

        val wanted = kotlinVersion.split(".").take(2).joinToString(".")

        return variants[wanted] ?: variants.entries.maxBy { (variant, _) -> minorOf(variant) }.value
    }

    private fun directory(): File {
        val url =
            CompilerPluginArtifact::class.java.getResource(RESOURCE_DIRECTORY)
                ?: error("$RESOURCE_DIRECTORY is not on the test classpath; :plugin:embedCompilerPlugins did not run.")

        return File(url.toURI())
    }

    private fun minorOf(variant: String): Int = variant.substringAfter(".").toIntOrNull() ?: 0
}
