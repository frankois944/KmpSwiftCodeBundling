package io.github.frankois944.kmpSwiftCodeBundling.internal

import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

/**
 * The companion compiler plugin, shipped inside this Gradle plugin's own jar.
 *
 * The compiler plugin runs inside the Kotlin/Native compiler and uses its internal API, so it is
 * built once per supported Kotlin version. All of those builds are embedded in this jar as resources
 * and the right one is picked from the Kotlin version of the consuming build.
 *
 * They are published to Maven Central as well, for a build tool that takes a compiler plugin by
 * coordinates and nothing else, but embedding them is what keeps the Gradle plugin the only thing a
 * Gradle consumer has to resolve: this plugin never looks a compiler plugin jar up in a repository,
 * so the two halves cannot be resolved at different versions. 0.2.0 shipped it the other way round
 * and every consumer failed on a missing dependency.
 */
internal object CompilerPluginJar {
    private const val RESOURCE_DIRECTORY = "/io/github/frankois944/kmpSwiftCodeBundling/compiler-plugins"
    private const val JAR_PREFIX = "compiler-plugin-kotlin-"

    private const val KOTLIN_MAJOR = 2
    private const val OLDEST_SUPPORTED_MINOR = 2
    private const val NEWEST_SUPPORTED_MINOR = 5

    /** Every variant embedded in the jar, oldest first. */
    val variants: List<String> = (OLDEST_SUPPORTED_MINOR..NEWEST_SUPPORTED_MINOR).map { "$KOTLIN_MAJOR.$it" }

    fun fileName(kotlinVersion: String): String = fileNameOfVariant(variantFor(kotlinVersion))

    fun resourcePath(kotlinVersion: String): String = "$RESOURCE_DIRECTORY/${fileName(kotlinVersion)}"

    private fun fileNameOfVariant(variant: String): String = "$JAR_PREFIX$variant.jar"

    fun open(resourcePath: String): InputStream =
        CompilerPluginJar::class.java.getResourceAsStream(resourcePath)
            ?: error(
                "$resourcePath is missing from the KMP Swift code bundling plugin jar: " +
                    "the plugin was not packaged correctly.",
            )

    /** Content hash of an embedded jar, so a rebuilt plugin refreshes the extracted copy even at the same version. */
    fun sha256(resourcePath: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        open(resourcePath).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { String.format(Locale.ROOT, "%02x", it) }
    }

    /**
     * Newer Kotlin versions fall back to the latest known variant: it usually works, and failing
     * loudly on the day a new Kotlin is released would be worse than trying.
     */
    private fun variantFor(kotlinVersion: String): String {
        val (major, minor) = parseVersion(kotlinVersion)

        // Derived from the same bounds as [variants], so adding a Kotlin version means moving
        // NEWEST_SUPPORTED_MINOR and nothing else here.
        return when {
            major > KOTLIN_MAJOR || (major == KOTLIN_MAJOR && minor >= NEWEST_SUPPORTED_MINOR) ->
                "$KOTLIN_MAJOR.$NEWEST_SUPPORTED_MINOR"
            major == KOTLIN_MAJOR && minor >= OLDEST_SUPPORTED_MINOR -> "$KOTLIN_MAJOR.$minor"
            else ->
                error(
                    "Kotlin $kotlinVersion is not supported by the KMP Swift code bundling plugin, which needs " +
                        "Kotlin 2.2 or newer.",
                )
        }
    }

    private fun parseVersion(kotlinVersion: String): Pair<Int, Int> {
        val parts = kotlinVersion.substringBefore("-").split(".")
        val major = parts.getOrNull(0)?.toIntOrNull()
        val minor = parts.getOrNull(1)?.toIntOrNull()

        return if (major == null || minor == null) {
            error("Could not read the Kotlin version '$kotlinVersion'.")
        } else {
            major to minor
        }
    }
}
