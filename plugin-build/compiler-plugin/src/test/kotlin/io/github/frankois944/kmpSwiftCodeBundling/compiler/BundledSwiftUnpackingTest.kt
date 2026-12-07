package io.github.frankois944.kmpSwiftCodeBundling.compiler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BundledSwiftUnpackingTest {
    @JvmField
    @Rule
    var temporaryFolder: TemporaryFolder = TemporaryFolder()

    @Test
    fun `unpacked path folds the directory into the file name`() {
        // These paths are the keys of the Swift output file map: changing them throws away the
        // incremental state of every consumer.
        assertEquals("example/bundled.example.A.swift", BundledSwiftUnpacking.unpackedPath("example", "A.swift"))
        assertEquals(
            "example/sub/bundled.example.sub.A.swift",
            BundledSwiftUnpacking.unpackedPath("example", "sub/A.swift"),
        )
        assertEquals(
            "example/a/b/bundled.example.a.b.A.swift",
            BundledSwiftUnpacking.unpackedPath("example", "a/b/A.swift"),
        )
    }

    @Test
    fun `origins are sorted by path and free of collisions`() {
        val first = directoryKlib("first/shared", "A.swift" to "a")
        val second = directoryKlib("second/shared", "B.swift" to "b")

        val origins = BundledSwiftUnpacking.origins(listOf(second, first))

        assertEquals(listOf(first to "shared", second to "shared_"), origins)
    }

    @Test
    fun `origins ignore libraries that do not exist and list a library once`() {
        val klib = directoryKlib("example", "A.swift" to "a")

        val origins = BundledSwiftUnpacking.origins(listOf(klib, klib, File(klib.parentFile, "missing.klib")))

        assertEquals(listOf(klib to "example"), origins)
    }

    @Test
    fun `unpacks a directory klib keeping the bundled layout`() {
        val klib = directoryKlib("example", "A.swift" to "a", "sub/B.swift" to "b")
        val root = temporaryFolder.newFolder("unpacked")

        val written = BundledSwiftUnpacking.unpack(listOf(klib), root)

        assertEquals(
            listOf("example/bundled.example.A.swift", "example/sub/bundled.example.sub.B.swift"),
            written.relativeTo(root),
        )
        assertEquals("a", root.resolve("example/bundled.example.A.swift").readText())
        assertEquals("b", root.resolve("example/sub/bundled.example.sub.B.swift").readText())
    }

    @Test
    fun `unpacks a zipped klib and skips everything that is not swift`() {
        val klib =
            zippedKlib(
                "example.klib",
                "${BundledSwiftUnpacking.KLIB_SWIFT_DIRECTORY}/A.swift" to "a",
                "${BundledSwiftUnpacking.KLIB_SWIFT_DIRECTORY}/notes.txt" to "ignored",
                "default/manifest" to "ignored",
            )
        val root = temporaryFolder.newFolder("unpacked-zip")

        val written = BundledSwiftUnpacking.unpack(listOf(klib), root)

        assertEquals(listOf("example/bundled.example.A.swift"), written.relativeTo(root))
        assertEquals("a", root.resolve("example/bundled.example.A.swift").readText())
    }

    @Test
    fun `leaves an unchanged source untouched`() {
        // The Swift compiler decides what to recompile from timestamps, so rewriting an identical
        // source would recompile everything on every build.
        val klib = directoryKlib("example", "A.swift" to "a")
        val root = temporaryFolder.newFolder("unpacked-incremental")

        BundledSwiftUnpacking.unpack(listOf(klib), root)
        val unpacked = root.resolve("example/bundled.example.A.swift")
        unpacked.setLastModified(0)

        BundledSwiftUnpacking.unpack(listOf(klib), root)

        assertEquals(0, unpacked.lastModified())
    }

    @Test
    fun `rewrites a source whose content changed`() {
        val klib = directoryKlib("example", "A.swift" to "a")
        val root = temporaryFolder.newFolder("unpacked-changed")

        BundledSwiftUnpacking.unpack(listOf(klib), root)
        klib.resolve("${BundledSwiftUnpacking.KLIB_SWIFT_DIRECTORY}/A.swift").writeText("changed")
        BundledSwiftUnpacking.unpack(listOf(klib), root)

        assertEquals("changed", root.resolve("example/bundled.example.A.swift").readText())
    }

    @Test
    fun `deletes sources no klib provides any more`() {
        val klib = directoryKlib("example", "Kept.swift" to "kept", "sub/Gone.swift" to "gone")
        val root = temporaryFolder.newFolder("unpacked-stale")

        BundledSwiftUnpacking.unpack(listOf(klib), root)
        klib.resolve("${BundledSwiftUnpacking.KLIB_SWIFT_DIRECTORY}/sub").deleteRecursively()
        BundledSwiftUnpacking.unpack(listOf(klib), root)

        assertTrue(root.resolve("example/bundled.example.Kept.swift").exists())
        assertFalse(root.resolve("example/sub").exists())
    }

    @Test
    fun `an empty library list leaves an empty root behind`() {
        val root = temporaryFolder.newFolder("unpacked-empty")
        root.resolve("example").mkdirs()
        root.resolve("example/stale.swift").writeText("stale")

        assertEquals(emptyList<File>(), BundledSwiftUnpacking.unpack(emptyList(), root))
        assertTrue(root.isDirectory)
        assertEquals(emptyList<String>(), root.list()?.toList())
    }

    private fun List<File>.relativeTo(root: File): List<String> = map { it.relativeTo(root).invariantSeparatorsPath }

    private fun directoryKlib(
        path: String,
        vararg sources: Pair<String, String>,
    ): File {
        val klib = temporaryFolder.newFolder(*path.split('/').toTypedArray())

        klib.resolve("default/manifest").apply {
            parentFile.mkdirs()
            writeText("")
        }
        sources.forEach { (relativePath, content) ->
            klib.resolve("${BundledSwiftUnpacking.KLIB_SWIFT_DIRECTORY}/$relativePath").apply {
                parentFile.mkdirs()
                writeText(content)
            }
        }

        return klib
    }

    private fun zippedKlib(
        name: String,
        vararg entries: Pair<String, String>,
    ): File {
        val klib = temporaryFolder.newFile(name)

        ZipOutputStream(klib.outputStream()).use { zip ->
            entries.forEach { (entryName, content) ->
                zip.putNextEntry(ZipEntry(entryName))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }

        return klib
    }
}
