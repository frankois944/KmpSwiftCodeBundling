package io.github.frankois944.kmpSwiftCodeBundling.compiler

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BundledSwiftSourcesTest {
    @JvmField
    @Rule
    var temporaryFolder: TemporaryFolder = TemporaryFolder()

    @Test
    fun `finds the swift beside the kotlin of a source directory`() {
        val root = temporaryFolder.newFolder("src")
        write(root, "Main.kt")
        val swift = write(root, "Greeter.swift")

        assertEquals(listOf(swift), BundledSwiftSources.discover(listOf(root.path)))
    }

    @Test
    fun `searches the directory of a source file the compiler listed`() {
        // The compiler is usually given each source file, not the directory holding them.
        val root = temporaryFolder.newFolder("src-files")
        val kotlin = write(root, "Main.kt")
        val swift = write(root, "Greeter.swift")

        assertEquals(listOf(swift), BundledSwiftSources.discover(listOf(kotlin.path)))
    }

    @Test
    fun `searches sub directories`() {
        val root = temporaryFolder.newFolder("src-nested")
        val swift = write(root, "deep/down/Greeter.swift")

        assertEquals(listOf(swift), BundledSwiftSources.discover(listOf(root.path)))
    }

    @Test
    fun `collects every source directory of the compilation`() {
        val common = temporaryFolder.newFolder("module", "src")
        val ios = temporaryFolder.newFolder("module", "src@ios")
        val shared = write(common, "Shared.swift")
        val iosOnly = write(ios, "DeviceInfo.swift")

        assertEquals(
            listOf(shared, iosOnly).sortedBy { it.absolutePath },
            BundledSwiftSources.discover(listOf(ios.path, common.path)),
        )
    }

    @Test
    fun `a source listed twice, or inside a directory already listed, is collected once`() {
        val root = temporaryFolder.newFolder("src-overlap")
        val kotlin = write(root, "nested/Main.kt")
        val swift = write(root, "nested/Greeter.swift")

        assertEquals(
            listOf(swift),
            BundledSwiftSources.discover(listOf(root.path, kotlin.path, kotlin.path, root.path)),
        )
    }

    @Test
    fun `ignores a path that does not exist`() {
        val root = temporaryFolder.newFolder("src-missing")
        val swift = write(root, "Greeter.swift")

        assertEquals(
            listOf(swift),
            BundledSwiftSources.discover(listOf(root.path, root.resolve("gone/Main.kt").path)),
        )
    }

    @Test
    fun `finds nothing when there is no swift`() {
        val root = temporaryFolder.newFolder("src-kotlin-only")
        write(root, "Main.kt")

        assertEquals(emptyList<File>(), BundledSwiftSources.discover(listOf(root.path)))
    }

    @Test
    fun `reports sources sharing a file name whatever their directory`() {
        val root = temporaryFolder.newFolder("src-duplicates")
        val first = write(root, "Greeter.swift")
        val second = write(root, "nested/Greeter.swift")
        write(root, "Other.swift")

        val duplicates = BundledSwiftSources.duplicateNames(BundledSwiftSources.discover(listOf(root.path)))

        assertEquals(setOf("Greeter.swift"), duplicates.keys)
        assertEquals(listOf(first, second).sortedBy { it.absolutePath }, duplicates.getValue("Greeter.swift"))
    }

    private fun write(
        root: File,
        path: String,
    ): File =
        root.resolve(path).apply {
            parentFile.mkdirs()
            writeText("// $path")
        }
}
