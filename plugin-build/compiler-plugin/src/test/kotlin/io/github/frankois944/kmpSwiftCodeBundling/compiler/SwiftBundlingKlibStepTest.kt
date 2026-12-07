package io.github.frankois944.kmpSwiftCodeBundling.compiler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class SwiftBundlingKlibStepTest {
    @JvmField
    @Rule
    var temporaryFolder: TemporaryFolder = TemporaryFolder()

    @Test
    fun `writes the sources into a directory klib`() {
        val klib = directoryKlib("example")
        val sources = listOf(source("Greeter.swift", "greeter"), source("Other.swift", "other"))

        SwiftBundlingKlibStep(sources, klib.path).run()

        assertEquals(setOf("Greeter.swift", "Other.swift"), klib.bundledNames())
        assertEquals("greeter", klib.bundled("Greeter.swift").readText())
    }

    @Test
    fun `writes the sources into a zipped klib`() {
        // What another build tool, or a published module, hands over.
        val klib = zippedKlib("example.klib")
        val sources = listOf(source("Greeter.swift", "greeter"))

        SwiftBundlingKlibStep(sources, klib.path).run()

        assertEquals(
            mapOf("${BundledSwiftUnpacking.KLIB_SWIFT_DIRECTORY}/Greeter.swift" to "greeter"),
            klib.swiftEntries(),
        )
    }

    @Test
    fun `completes an output path that has no extension`() {
        // The compiler is given a path and adds the extension itself.
        val klib = zippedKlib("example.klib")

        SwiftBundlingKlibStep(listOf(source("Greeter.swift", "greeter")), klib.path.removeSuffix(".klib")).run()

        assertEquals(
            mapOf("${BundledSwiftUnpacking.KLIB_SWIFT_DIRECTORY}/Greeter.swift" to "greeter"),
            klib.swiftEntries(),
        )
    }

    @Test
    fun `does nothing when the output is not a klib`() {
        val framework = temporaryFolder.newFolder("Example.framework")

        SwiftBundlingKlibStep(listOf(source("Greeter.swift", "greeter")), framework.path).run()

        assertEquals(
            emptyList<String>(),
            framework
                .walkTopDown()
                .filter { it.isFile }
                .map { it.name }
                .toList(),
        )
    }

    @Test
    fun `leaves a file that is not a klib alone`() {
        // The plugin is handed to every compilation of a module, an executable's among them.
        val executable = temporaryFolder.newFile("example.kexe").apply { writeBytes(byteArrayOf(0x7f, 1, 2, 3)) }

        SwiftBundlingKlibStep(listOf(source("Greeter.swift", "greeter")), executable.path).run()

        assertEquals(4, executable.length())
    }

    @Test
    fun `does nothing when the output does not exist`() {
        val missing = temporaryFolder.root.resolve("gone/example")

        SwiftBundlingKlibStep(listOf(source("Greeter.swift", "greeter")), missing.path).run()

        assertFalse(missing.exists())
    }

    @Test
    fun `leaves an unchanged source untouched in a directory klib`() {
        // A klib sitting in a build directory is read by swiftc through the unpacking step, which
        // compares content; rewriting an identical source here would still be pure churn.
        val klib = directoryKlib("example")
        val sources = listOf(source("Greeter.swift", "greeter"))

        SwiftBundlingKlibStep(sources, klib.path).run()
        klib.bundled("Greeter.swift").setLastModified(0)
        SwiftBundlingKlibStep(sources, klib.path).run()

        assertEquals(0, klib.bundled("Greeter.swift").lastModified())
    }

    @Test
    fun `removes a source that is no longer part of the module`() {
        val klib = directoryKlib("example")

        SwiftBundlingKlibStep(listOf(source("Kept.swift", "kept"), source("Gone.swift", "gone")), klib.path).run()
        SwiftBundlingKlibStep(listOf(source("Kept.swift", "kept")), klib.path).run()

        assertEquals(setOf("Kept.swift"), klib.bundledNames())
    }

    @Test
    fun `removes a source that is no longer part of the module from a zipped klib`() {
        val klib = zippedKlib("example.klib")

        SwiftBundlingKlibStep(listOf(source("Kept.swift", "kept"), source("Gone.swift", "gone")), klib.path).run()
        SwiftBundlingKlibStep(listOf(source("Kept.swift", "kept")), klib.path).run()

        assertEquals(
            setOf("${BundledSwiftUnpacking.KLIB_SWIFT_DIRECTORY}/Kept.swift"),
            klib.swiftEntries().keys,
        )
    }

    @Test
    fun `keeps the rest of the klib intact`() {
        val klib = zippedKlib("example.klib")

        SwiftBundlingKlibStep(listOf(source("Greeter.swift", "greeter")), klib.path).run()

        ZipFile(klib).use { zip ->
            assertTrue(zip.entries().asSequence().any { it.name == "default/manifest" })
            assertEquals(
                "ir",
                zip.getInputStream(zip.getEntry("default/ir/bodies")).use { it.readBytes().decodeToString() },
            )
        }
    }

    private fun source(
        name: String,
        content: String,
    ): File =
        temporaryFolder.root.resolve("sources/$name").apply {
            parentFile.mkdirs()
            writeText(content)
        }

    private fun directoryKlib(name: String): File =
        temporaryFolder.newFolder(name).apply {
            resolve("default/manifest").apply {
                parentFile.mkdirs()
                writeText("")
            }
        }

    private fun zippedKlib(name: String): File {
        val klib = temporaryFolder.newFile(name)

        ZipOutputStream(klib.outputStream()).use { zip ->
            listOf("default/manifest" to "", "default/ir/bodies" to "ir").forEach { (entryName, content) ->
                zip.putNextEntry(ZipEntry(entryName))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }

        return klib
    }

    private fun File.bundled(name: String): File = resolve("${BundledSwiftUnpacking.KLIB_SWIFT_DIRECTORY}/$name")

    private fun File.bundledNames(): Set<String> =
        resolve(BundledSwiftUnpacking.KLIB_SWIFT_DIRECTORY)
            .listFiles()
            .orEmpty()
            .mapTo(mutableSetOf()) { it.name }

    private fun File.swiftEntries(): Map<String, String> =
        ZipFile(this).use { zip ->
            zip
                .entries()
                .asSequence()
                .filter { !it.isDirectory && it.name.startsWith("${BundledSwiftUnpacking.KLIB_SWIFT_DIRECTORY}/") }
                .associate { entry -> entry.name to zip.getInputStream(entry).use { it.readBytes().decodeToString() } }
        }
}
