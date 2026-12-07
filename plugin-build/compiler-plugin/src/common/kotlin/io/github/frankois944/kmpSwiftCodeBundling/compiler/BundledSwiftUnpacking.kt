/*
 * Derived from SKIE (https://github.com/touchlab/SKIE)
 * Copyright 2023 Touchlab, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Based on:
 *     SKIE/skie-gradle/plugin-impl/src/main/kotlin/co/touchlab/skie/plugin/switflink/UnpackSwiftSourcesTask.kt
 *     SKIE/common/util/src/main/kotlin/co/touchlab/skie/util/CollisionFreeIdentifier.kt
 *
 * Changes made in this file: moved out of Gradle entirely - the compiler is given the klibs it links
 * against, so it reads them itself instead of being handed a directory a Gradle task prepared.
 */
package io.github.frankois944.kmpSwiftCodeBundling.compiler

import java.io.File
import java.util.zip.ZipFile

/**
 * Extracts, from every klib a binary links against, the Swift sources that were bundled into it.
 *
 * This is the counterpart of the bundling done when a klib is produced: the sources travel inside
 * the klib so that whichever binary links it can compile them again. A klib is either a zip or, for
 * a compilation whose output has not been archived yet, a directory; both are read here.
 *
 * Swift requires every file of a module to have a unique name whatever its path, so a file is named
 * after the klib it came from and the directory it sat in. The [unpackedPath] naming and the
 * collision handling are kept identical to what the Gradle task that used to do this produced: the
 * relative paths are the keys of the Swift output file map, and changing them would throw away the
 * incremental state of every consumer on upgrade.
 */
internal object BundledSwiftUnpacking {
    /** Where the bundling step stores the sources inside a klib. */
    const val KLIB_SWIFT_DIRECTORY = "default/swift-code-bundling/swift"

    /**
     * Unpacks the bundled Swift of [klibs] into [root] and returns the files written, in a stable
     * order.
     *
     * Files whose content has not changed are left untouched, and anything [root] held that no klib
     * provides any more is deleted: the Swift compiler decides what to recompile from timestamps, so
     * rewriting an identical file would defeat the incremental build on every run, and a leftover
     * source would be compiled into the framework forever.
     */
    fun unpack(
        klibs: List<File>,
        root: File,
    ): List<File> {
        val written = mutableListOf<File>()

        origins(klibs).forEach { (klib, origin) ->
            bundledSources(klib).forEach { (entryPath, content) ->
                val destination = root.resolve(unpackedPath(origin, entryPath))

                destination.parentFile?.mkdirs()
                destination.writeBytesIfDifferent(content())
                written.add(destination)
            }
        }

        root.deleteFilesExcept(written.toSet())
        root.mkdirs()

        return written.sortedBy { it.absolutePath }
    }

    /**
     * The klibs to read, each with the name its sources are attributed to, oldest spelling first.
     *
     * Sorted by path so that the names - and therefore the output file map keys - do not depend on
     * the order the compiler happened to list its libraries in.
     */
    fun origins(klibs: List<File>): List<Pair<File, String>> {
        val usedNames = mutableSetOf<String>()

        return klibs
            .filter { it.exists() }
            .distinctBy { it.absolutePath }
            .sortedBy { it.absolutePath }
            .map { klib ->
                val origin = klib.nameWithoutExtension.collisionFreeIdentifier(usedNames)
                usedNames.add(origin)

                klib to origin
            }
    }

    /**
     * The path a bundled entry takes once unpacked, relative to the unpacking root.
     *
     * `A.swift` bundled in `example.klib` becomes `example/bundled.example.A.swift`, and
     * `sub/A.swift` becomes `example/sub/bundled.example.sub.A.swift`: the directory is kept so the
     * layout stays readable, and folded into the file name as well because Swift only looks at the
     * name.
     */
    fun unpackedPath(
        origin: String,
        entryPath: String,
    ): String {
        val directory = entryPath.substringBeforeLast('/', "")
        val fileName = entryPath.substringAfterLast('/')
        val namePrefix = if (directory.isEmpty()) "" else directory.replace('/', '.') + "."
        val unpackedName = "bundled.$origin.$namePrefix$fileName"

        return if (directory.isEmpty()) "$origin/$unpackedName" else "$origin/$directory/$unpackedName"
    }

    /** Appends underscores until the name no longer collides with one already taken. */
    private fun String.collisionFreeIdentifier(usedIdentifiers: Set<String>): String {
        var candidate = this

        while (candidate in usedIdentifiers) {
            candidate += "_"
        }

        return candidate
    }

    /**
     * The bundled sources of one klib, as a path relative to [KLIB_SWIFT_DIRECTORY] and a reader for
     * its content. The content is read lazily so that an unchanged source costs a comparison rather
     * than a write.
     */
    private fun bundledSources(klib: File): List<Pair<String, () -> ByteArray>> =
        if (klib.isDirectory) {
            val sources = klib.resolve(KLIB_SWIFT_DIRECTORY)

            sources
                .walkTopDown()
                .filter { it.isFile && it.extension == SWIFT_EXTENSION }
                .map { source -> source.relativeTo(sources).invariantSeparatorsPath to { source.readBytes() } }
                .sortedBy { (path, _) -> path }
                .toList()
        } else {
            ZipFile(klib).use { zip ->
                zip
                    .entries()
                    .asSequence()
                    .filter { !it.isDirectory && it.name.isBundledSwiftEntry() }
                    .map { entry ->
                        val content = zip.getInputStream(entry).use { it.readBytes() }

                        entry.name.removePrefix("$KLIB_SWIFT_DIRECTORY/") to { content }
                    }.sortedBy { (path, _) -> path }
                    .toList()
            }
        }

    private fun String.isBundledSwiftEntry(): Boolean =
        startsWith("$KLIB_SWIFT_DIRECTORY/") && endsWith(".$SWIFT_EXTENSION")

    /** Removes every file under this directory that is not in [kept], then the directories left empty. */
    private fun File.deleteFilesExcept(kept: Set<File>) {
        if (!isDirectory) {
            return
        }

        walkBottomUp().forEach { file ->
            when {
                file.isFile && file !in kept -> file.delete()
                file.isDirectory && file != this && file.list()?.isEmpty() == true -> file.delete()
            }
        }
    }

    private const val SWIFT_EXTENSION = "swift"
}
