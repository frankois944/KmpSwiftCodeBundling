package io.github.frankois944.kmpSwiftCodeBundling.compiler

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class SwiftBundlingWorkLayoutTest {
    @Test
    fun `work directory sits beside the directory the framework is written to`() {
        // Never inside it: that one is the link task's output directory, and Gradle caches it.
        val work = SwiftBundlingWorkLayout.forFramework(File("/p/build/bin/iosArm64/debugFramework/Example.framework"))

        assertEquals(File("/p/build/bin/iosArm64/swift-code-bundling/debugFramework"), work.root)
    }

    @Test
    fun `two binaries of the same target get their own work directory`() {
        val debug = SwiftBundlingWorkLayout.forFramework(File("/p/build/bin/iosArm64/debugFramework/Example.framework"))
        val release =
            SwiftBundlingWorkLayout.forFramework(File("/p/build/bin/iosArm64/releaseFramework/Example.framework"))

        assertEquals(File("/p/build/bin/iosArm64/swift-code-bundling/debugFramework"), debug.root)
        assertEquals(File("/p/build/bin/iosArm64/swift-code-bundling/releaseFramework"), release.root)
    }

    @Test
    fun `a relative output path is resolved before it is split`() {
        val work = SwiftBundlingWorkLayout.forFramework(File("build/bin/iosArm64/debugFramework/Example.framework"))

        assertEquals(
            File(File("").absoluteFile, "build/bin/iosArm64/swift-code-bundling/debugFramework"),
            work.root,
        )
    }

    @Test
    fun `every directory hangs off the root`() {
        val work = SwiftBundlingWorkLayout(File("/work"))

        assertEquals(File("/work/unpacked-swift"), work.unpackedSwiftSources)
        assertEquals(File("/work/module"), work.moduleDirectory)
        assertEquals(File("/work/objects"), work.objectDirectory)
        assertEquals(File("/work/config"), work.configDirectory)
        assertEquals(File("/work/module-cache"), work.moduleCacheDirectory)
        assertEquals(File("/work/kotlin-framework"), work.kotlinFrameworkDirectory)
        assertEquals(File("/work/logs/swiftc.log"), work.swiftcLogFile)
    }
}
