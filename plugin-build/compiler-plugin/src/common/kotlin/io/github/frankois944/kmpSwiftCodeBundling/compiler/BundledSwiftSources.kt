package io.github.frankois944.kmpSwiftCodeBundling.compiler

import java.io.File

/**
 * Finds the Swift sources of the module being compiled, from the Kotlin sources the compiler was
 * given.
 *
 * This is the counterpart, inside the compiler, of the Gradle task that collects
 * `src/<sourceSet>/swift`: a build tool that cannot run tasks has nothing to hand over, but the
 * compiler already knows every Kotlin source root of the compilation, and that is enough.
 *
 * **The convention is that Swift sits beside the Kotlin.** It is the natural one for a build tool
 * whose sources are directories qualified by platform rather than named source sets - the Kotlin
 * Toolchain's `src/`, `src@apple/`, `src@ios/` - and it needs nothing declared anywhere. The
 * consequence to know about: a directory holding Swift but no Kotlin is never passed to the
 * compiler, so it is invisible here. One `.kt` in it is enough to make it visible.
 *
 * Under Gradle the Swift lives in a sibling `swift` directory instead, and a task puts it into the
 * klib; this step never runs there, because the Gradle plugin puts the compiler plugin on the link
 * task's plugin classpath only.
 */
internal object BundledSwiftSources {
    private const val SWIFT_EXTENSION = "swift"

    /**
     * The Swift found under [kotlinSourcePaths], in a stable order.
     *
     * Each path is a Kotlin source root as the compiler received it: a directory, or a single file
     * whose directory is searched. Directories contained in another are dropped first, so a source
     * is never collected twice.
     */
    fun discover(kotlinSourcePaths: List<String>): List<File> =
        searchRoots(kotlinSourcePaths)
            .flatMap { root ->
                root
                    .walkTopDown()
                    .filter { it.isFile && it.extension == SWIFT_EXTENSION }
            }.distinctBy { it.absolutePath }
            .sortedBy { it.absolutePath }
            .toList()

    /**
     * The sources sharing a file name, keyed by that name.
     *
     * Swift requires every file of a module to have a unique name whatever its directory, so this is
     * a build error rather than something to work around - the same rule the Gradle task enforces.
     */
    fun duplicateNames(sources: List<File>): Map<String, List<File>> =
        sources
            .groupBy { it.name }
            .filterValues { it.size > 1 }

    private fun searchRoots(kotlinSourcePaths: List<String>): List<File> {
        val directories =
            kotlinSourcePaths
                .map { File(it).absoluteFile }
                .map { if (it.isDirectory) it else it.parentFile }
                .filterNotNull()
                .filter { it.isDirectory }
                .distinctBy { it.absolutePath }

        return directories.filterNot { directory ->
            directories.any { other -> other != directory && directory.startsWith(other) }
        }
    }

    private fun File.startsWith(other: File): Boolean =
        absolutePath == other.absolutePath || absolutePath.startsWith(other.absolutePath + File.separator)
}
