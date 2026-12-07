package io.github.frankois944.kmpSwiftCodeBundling.compiler

import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.FileSystem
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipFile

/**
 * Writes the module's Swift sources into the klib the compilation produces, so that they travel with
 * the published module and whichever binary links it can compile them.
 *
 * This is the counterpart, inside the compiler, of the `doLast` the Gradle plugin adds to the Kotlin
 * compile task. It exists because a build tool may have no way to run anything after the compiler:
 * the klib *is* the compiler's output, so the plugin waits for the end of the compilation - a
 * disposable registered on the plugin registrar - and adds to it then.
 *
 * Both shapes of klib are handled: a directory, which is what the Kotlin Gradle Plugin produces, and
 * a zip, which is what a klib published or produced by another build tool usually is.
 */
internal class SwiftBundlingKlibStep(
    private val sources: List<File>,
    private val outputPath: String,
) {
    fun run() {
        val klib = resolveKlib() ?: return

        if (klib.isDirectory) {
            writeIntoDirectory(klib)
        } else {
            writeIntoZip(klib)
        }
    }

    /**
     * The klib this compilation produced, or null when it did not produce one.
     *
     * The compiler is given an output *path*, which it may complete with the extension itself, so
     * both spellings are tried. What makes a candidate a klib is its manifest, nothing else: this
     * plugin is handed to every compilation of a module, and an executable or a framework must be
     * left alone rather than opened as an archive.
     */
    private fun resolveKlib(): File? =
        listOf(File(outputPath), File("$outputPath.$KLIB_EXTENSION"))
            .firstOrNull { candidate ->
                when {
                    candidate.isDirectory -> candidate.resolve(KLIB_MANIFEST).isFile
                    candidate.isFile -> candidate.isZipHolding(KLIB_MANIFEST)
                    else -> false
                }
            }

    private fun File.isZipHolding(entry: String): Boolean =
        try {
            ZipFile(this).use { it.getEntry(entry) != null }
        } catch (_: IOException) {
            false
        }

    private fun writeIntoDirectory(klib: File) {
        val swiftDirectory = klib.resolve(BundledSwiftUnpacking.KLIB_SWIFT_DIRECTORY)

        swiftDirectory.mkdirs()
        swiftDirectory
            .listFiles()
            .orEmpty()
            .filter { it.name !in sourceNames }
            .forEach { it.deleteRecursively() }

        sources.forEach { source ->
            swiftDirectory.resolve(source.name).writeBytesIfDifferent(source.readBytes())
        }
    }

    private fun writeIntoZip(klib: File) {
        zipFileSystem(klib).use { zip ->
            val swiftDirectory = zip.getPath(BundledSwiftUnpacking.KLIB_SWIFT_DIRECTORY)

            Files.createDirectories(swiftDirectory)
            Files
                .list(swiftDirectory)
                .use { entries -> entries.toList() }
                .filter { it.fileName.toString() !in sourceNames }
                .forEach { Files.delete(it) }

            sources.forEach { source ->
                Files.copy(
                    source.toPath(),
                    swiftDirectory.resolve(source.name),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
        }
    }

    /**
     * Opens the klib as a file system.
     *
     * Through the URI overload rather than `FileSystems.newFileSystem(Path, Map)`, which only exists
     * from Java 13 on: the compiler may well be running on an older one.
     */
    private fun zipFileSystem(klib: File): FileSystem =
        FileSystems.newFileSystem(URI.create("jar:${klib.toURI()}"), mapOf("create" to "false"))

    private val sourceNames: Set<String>
        get() = sources.mapTo(mutableSetOf()) { it.name }

    private companion object {
        const val KLIB_EXTENSION = "klib"
        const val KLIB_MANIFEST = "default/manifest"
    }
}
