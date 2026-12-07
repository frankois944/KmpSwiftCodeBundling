package io.github.frankois944.kmpSwiftCodeBundling

import io.github.frankois944.kmpSwiftCodeBundling.AppleFrameworkProject.Companion.FRAMEWORK_NAME
import io.github.frankois944.kmpSwiftCodeBundling.AppleFrameworkProject.Companion.KOTLIN_VERSION
import io.github.frankois944.kmpSwiftCodeBundling.AppleFrameworkProject.Companion.assumeApplePlatform
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The feature without any Gradle plugin of ours: the compiler plugin is handed to the Kotlin/Native
 * compiler with `-Xplugin=`, on the klib compilation and on the link, which is all a build tool has
 * to do - and all the Kotlin Toolchain *can* do, a `compilerPlugins:` entry being a jar plus static
 * options.
 *
 * It is what proves the two halves the compiler now owns work on their own: collecting the Swift
 * beside the Kotlin and writing it into the klib, then reading it back out of the klibs at link
 * time. The Gradle plugin is not applied here, so nothing it does can stand in for them.
 */
class KotlinToolchainStyleIntegrationTest {
    @JvmField
    @Rule
    var temporaryFolder: TemporaryFolder = TemporaryFolder()

    private lateinit var project: AppleFrameworkProject
    private lateinit var compilerPluginJar: File

    @Before
    fun setUp() {
        assumeApplePlatform()
        compilerPluginJar = CompilerPluginArtifact.forKotlin(KOTLIN_VERSION)
        project = AppleFrameworkProject(temporaryFolder.root, applyGradlePlugin = false)
    }

    @Test
    fun `compiles the swift beside the kotlin into the framework`() {
        project.toolchainStyleModule(compilerPluginJar)
        project.write(
            "src/commonMain/kotlin/Greeter.swift",
            """
            public enum Greeter {
                public static func greet() -> String { "hello" }
            }
            """,
        )

        project.link()

        assertTrue(
            "the Swift is not in the klib",
            project.klib.resolve("default/swift-code-bundling/swift/Greeter.swift").isFile,
        )
        assertTrue("no Swift symbol in the framework", project.frameworkBinary.hasSymbol("Greeter"))
        assertTrue("no Swift module in the framework", project.swiftModuleDirectory.isDirectory)
        assertTrue(
            "the framework module map does not declare the Swift overlay",
            project.modulemapFile.readText().contains("module $FRAMEWORK_NAME.Swift"),
        )
    }

    @Test
    fun `finds the swift of a platform directory too`() {
        project.toolchainStyleModule(compilerPluginJar)
        project.write(
            "src/commonMain/kotlin/Shared.swift",
            "public enum Shared { public static let name = \"shared\" }",
        )
        project.write("src/iosMain/kotlin/Platform.kt", "class Platform")
        project.write(
            "src/iosMain/kotlin/DeviceInfo.swift",
            "public enum DeviceInfo { public static let name = \"device\" }",
        )

        project.link()

        assertTrue(
            "the shared Swift is not in the klib",
            project.klib.resolve("default/swift-code-bundling/swift/Shared.swift").isFile,
        )
        assertTrue(
            "the platform Swift is not in the klib",
            project.klib.resolve("default/swift-code-bundling/swift/DeviceInfo.swift").isFile,
        )
        assertTrue("no shared Swift symbol in the framework", project.frameworkBinary.hasSymbol("Shared"))
        assertTrue("no platform Swift symbol in the framework", project.frameworkBinary.hasSymbol("DeviceInfo"))
    }

    @Test
    fun `fails the compilation when two sources share a file name`() {
        project.toolchainStyleModule(compilerPluginJar)
        project.write("src/commonMain/kotlin/Greeter.swift", "public enum Greeter {}")
        project.write("src/commonMain/kotlin/nested/Greeter.swift", "public enum GreeterToo {}")

        val result = project.linkAndFail()

        assertTrue(
            "the duplicate name was not reported: ${result.output}",
            result.output.contains("unique name") && result.output.contains("Greeter.swift"),
        )
    }

    private fun File.hasSymbol(name: String): Boolean =
        ProcessBuilder("nm", "-gU", absolutePath)
            .redirectErrorStream(true)
            .start()
            .inputStream
            .bufferedReader()
            .useLines { lines -> lines.any { it.contains(name) } }
}
