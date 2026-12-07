package io.github.frankois944.kmpSwiftCodeBundling.compiler

import java.io.File

/**
 * The directories this plugin works in, all derived from where the framework is being produced.
 *
 * Nothing tells the plugin where to work: the build tool only has to put the plugin on the
 * compiler's plugin classpath, which is all the Kotlin Toolchain can do - it passes static strings
 * as options and cannot compute a path. The compiler, on the other hand, always knows its own output
 * path, and that is enough to give every binary a work directory of its own.
 *
 * The work directory sits *beside* the directory the framework is written to, never inside it: that
 * one is the output directory of the build tool's link task - a cacheable task under Gradle - so
 * leaving incremental Swift state there would hand it to the build cache and have it restored,
 * stale, on the next cache hit.
 */
internal class SwiftBundlingWorkLayout(
    val root: File,
) {
    /**
     * Where the Swift extracted from the klibs is written. It is also the working directory of the
     * Swift compilation, because the output file map keys are paths relative to it.
     */
    val unpackedSwiftSources: File = root.resolve("unpacked-swift")

    /** The `.swiftmodule`, `.swiftinterface` and `-Swift.h` swiftc produces, before installation. */
    val moduleDirectory: File = root.resolve("module")

    /** The object files handed to the native linker, and the incremental state beside them. */
    val objectDirectory: File = root.resolve("objects")

    /** The output file map and the source list, both passed to swiftc as files. */
    val configDirectory: File = root.resolve("config")

    val moduleCacheDirectory: File = root.resolve("module-cache")

    /** The flat copy of the Kotlin framework swiftc reads as a Clang module. */
    val kotlinFrameworkDirectory: File = root.resolve("kotlin-framework")

    /** The swiftc command line and its output, kept for diagnosing a build. */
    val swiftcLogFile: File = root.resolve("logs/swiftc.log")

    companion object {
        private const val DIRECTORY_NAME = "swift-code-bundling"

        /**
         * The work directory of the binary whose framework is written to [frameworkDirectory].
         *
         * `…/bin/iosArm64/debugFramework/Example.framework` gives
         * `…/bin/iosArm64/swift-code-bundling/debugFramework`: one directory per binary, named after
         * it, and outside the directory the framework itself goes to.
         */
        fun forFramework(frameworkDirectory: File): SwiftBundlingWorkLayout {
            val binaryDirectory = frameworkDirectory.absoluteFile.parentFile
            val root =
                binaryDirectory.parentFile?.resolve("$DIRECTORY_NAME/${binaryDirectory.name}")
                    ?: binaryDirectory.resolve(DIRECTORY_NAME)

            return SwiftBundlingWorkLayout(root)
        }
    }
}
