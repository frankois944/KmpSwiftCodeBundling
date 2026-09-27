package io.github.frankois944.kmpSwiftCodeBundling

import io.github.frankois944.kmpSwiftCodeBundling.internal.CompilerPluginJar
import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/**
 * Copies the compiler plugin matching the build's Kotlin version out of this plugin's jar, so it can
 * be handed to the Kotlin/Native link tasks as a file.
 */
@Suppress("AbstractClassCanBeConcreteClass")
@DisableCachingByDefault(because = "Copies a small file out of the plugin jar; a cache round trip would cost more.")
abstract class ExtractCompilerPluginTask : DefaultTask() {
    init {
        description = "Extracts the Swift code bundling compiler plugin for this build's Kotlin version."
    }

    /** Location of the compiler plugin jar inside the Gradle plugin jar. */
    @get:Input
    abstract val resourcePath: Property<String>

    /**
     * Content hash of that resource. The path alone does not change when the plugin is rebuilt at the
     * same version, which is the everyday case in a composite build.
     */
    @get:Input
    abstract val resourceHash: Property<String>

    @get:OutputFile
    abstract val output: RegularFileProperty

    @TaskAction
    fun extract() {
        val target = output.get().asFile
        target.parentFile.mkdirs()

        CompilerPluginJar.open(resourcePath.get()).use { input ->
            target.outputStream().use { input.copyTo(it) }
        }
    }
}
