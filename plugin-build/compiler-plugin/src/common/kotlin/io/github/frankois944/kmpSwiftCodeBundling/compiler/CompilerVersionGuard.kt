package io.github.frankois944.kmpSwiftCodeBundling.compiler

import org.jetbrains.kotlin.config.KotlinCompilerVersion
import java.util.Properties

/**
 * Says whether this jar is the one for the compiler that loaded it.
 *
 * The plugin reaches into Kotlin/Native internals, so a jar built against one Kotlin version does
 * not run inside another: the same sources are compiled once per supported Kotlin version, and every
 * build knows the version it was compiled against from a resource its own Gradle project generates
 * (`built-against.properties`). Compared with the version of the running compiler, that says whether
 * the right one was loaded.
 *
 * It matters because the two distribution channels choose the jar differently. The Gradle plugin maps
 * the consumer's Kotlin version to a variant itself, and falls back to the newest build it knows for
 * anything newer - a deliberate bet, hence only a warning when the compiler is newer than this
 * build. A build tool that takes a compiler plugin by Maven coordinates leaves the choice to the
 * user, who can get it wrong in either direction; without this, that mistake surfaces as a
 * `NoSuchMethodError` from inside the linker.
 */
internal object CompilerVersionGuard {
    enum class Severity { NONE, WARNING, ERROR }

    data class Verdict(
        val severity: Severity,
        val message: String,
    )

    /** The verdict for the jar and the compiler actually in play. */
    fun verdict(): Verdict = check(builtAgainstVersion(), runtimeVersion())

    /**
     * Compares two Kotlin versions by their minor, patches being binary compatible - which is the
     * whole promise the variants rest on. Anything unreadable is left alone: a version string we
     * cannot parse is no reason to fail a build.
     */
    fun check(
        builtAgainst: String?,
        runtime: String?,
    ): Verdict {
        val built = builtAgainst?.let(::minorOf)
        val running = runtime?.let(::minorOf)
        return when {
            built == null || running == null || running.compareTo(built) == 0 -> COMPATIBLE
            running < built -> Verdict(Severity.ERROR, wrongBuildMessage(built, running))
            else -> Verdict(Severity.WARNING, unknownCompilerMessage(built, running))
        }
    }

    /** The Kotlin version this jar was compiled against, written in by its own Gradle project. */
    fun builtAgainstVersion(): String? =
        CompilerVersionGuard::class.java
            .getResourceAsStream(BUILT_AGAINST_RESOURCE)
            ?.use { stream -> Properties().apply { load(stream) }.getProperty(KOTLIN_VERSION_PROPERTY) }
            ?.takeUnless { it.isBlank() }

    /** The version of the compiler running this plugin; null in a compiler build that declares none. */
    fun runtimeVersion(): String? = KotlinCompilerVersion.getVersion()

    /** The compiler is older than this build: the wrong artifact, and it cannot work. */
    private fun wrongBuildMessage(
        built: KotlinMinor,
        running: KotlinMinor,
    ): String =
        "$PLUGIN is built for Kotlin ${built.text}, but the compiler running it is Kotlin " +
            "${running.text}. Use the build for your own Kotlin version instead: ${artifactFor(running)}."

    /** The compiler is newer than this build: the Gradle plugin's deliberate bet, so only a warning. */
    private fun unknownCompilerMessage(
        built: KotlinMinor,
        running: KotlinMinor,
    ): String =
        "$PLUGIN is built for Kotlin ${built.text}, but the compiler running it is Kotlin " +
            "${running.text}, which is newer than any build it knows of. It may work; if the link " +
            "fails with NoSuchMethodError or NoClassDefFoundError, this is why - use " +
            "${artifactFor(running)} once it is published."

    private fun artifactFor(version: KotlinMinor): String =
        "${SwiftBundlingPluginIds.COMPILER_PLUGIN_ID}:compiler-plugin-kotlin-$version"

    private fun minorOf(version: String): KotlinMinor? {
        val parts = version.trim().split('.')
        val major = parts.getOrNull(0)?.toIntOrNull()
        val minor = parts.getOrNull(1)?.toIntOrNull()
        return if (major == null || minor == null) null else KotlinMinor(major, minor, version.trim())
    }

    /**
     * A Kotlin version compared down to its minor - the granularity at which the jars are
     * interchangeable - while keeping the [text] it was read from, which is what a message should
     * quote back.
     */
    private class KotlinMinor(
        private val major: Int,
        private val minor: Int,
        val text: String,
    ) : Comparable<KotlinMinor> {
        override fun compareTo(other: KotlinMinor): Int =
            compareValuesBy(this, other, KotlinMinor::major, KotlinMinor::minor)

        override fun toString(): String = "$major.$minor"
    }

    private val COMPATIBLE = Verdict(Severity.NONE, "")

    private const val PLUGIN = "The Swift code bundling compiler plugin"

    /** Generated into this package by every `:compiler-plugin-kotlin-*` project. */
    private const val BUILT_AGAINST_RESOURCE = "built-against.properties"

    private const val KOTLIN_VERSION_PROPERTY = "kotlinVersion"
}
