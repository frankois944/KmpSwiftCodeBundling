package io.github.frankois944.kmpSwiftCodeBundling

import org.junit.Assume.assumeTrue
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/**
 * A Kotlin Toolchain project, built by the real `kotlin` CLI.
 *
 * This is the only harness in the repository that drives a build tool other than Gradle. Nothing of
 * ours is applied: the toolchain resolves the compiler plugin from `mavenLocal` by Maven
 * coordinates, hands it to the Kotlin/Native compiler as `-Xplugin=` on the klib compilations and on
 * the framework link, and all four steps of the feature happen inside the compiler - which is the
 * claim these tests exist to check.
 *
 * Three things about the toolchain shape the fixtures:
 *
 * - **The sources are platform-qualified directories**, `src/` and `src@ios/`, not named source
 *   sets, and the Swift goes beside the Kotlin.
 * - **A module with no Kotlin file compiles nothing at all** (`NativeCompileKlibTask` skips the
 *   compilation when it finds no `.kt`), so the `.swift` of such a module never reaches the plugin.
 *   That is what keeps an `ios/app` module's `main.swift` - its mandatory entry point, which Xcode
 *   compiles - out of the bundle.
 * - **There is no framework product.** The only framework the toolchain links is `KotlinModules`,
 *   built for an `ios/app` module out of that module and everything it depends on - so the shape
 *   this plugin has to work in needs two modules, which is what `example-toolchain/` is.
 */
internal class ToolchainProject(
    private val root: File,
) {
    /**
     * The CLI insists on knowing the wrapper script it was started from (`KOTLIN_CLI_WRAPPER_PATH`,
     * read by its `ProjectCliContext` and written into the Xcode project it generates), and the
     * distribution contains none: a consumer's own `./kotlin` is the wrapper, and all it adds is the
     * provisioning this build has already done. So the fixture gets a wrapper of its own.
     *
     * The `kotlin_cli_version` assignment is not decoration: the CLI greps its own wrapper for it
     * and refuses to run without it ("Missing kotlin_cli_version in ...").
     */
    private val wrapper: File =
        File(root, "kotlin").apply {
            parentFile.mkdirs()
            writeText(
                lines(
                    "#!/bin/sh",
                    "kotlin_cli_version=$TOOLCHAIN_VERSION",
                    "kotlin_cli_sha256=$TOOLCHAIN_SHA256",
                    "exec /bin/sh \"${launcher.absolutePath}\" \"${'$'}@\"",
                    "",
                ),
            )
            setExecutable(true)
        }

    fun write(
        path: String,
        content: String,
    ): File =
        File(root, path).apply {
            parentFile.mkdirs()
            writeText(content.trimIndent().trim() + "\n")
        }

    /**
     * `project.yaml`: without it the CLI sees no project, only a stray module. Sorted, because the
     * CLI warns about an unsorted `modules` list and these tests read its output.
     */
    fun project(vararg modules: String) =
        write("project.yaml", lines("modules:", *modules.sorted().map { "  - $it" }.toTypedArray()))

    /**
     * A `kmp/lib` module, the one that carries Swift. Its klib is where the Swift is written, and
     * the framework link reads it back out of there.
     */
    fun libraryModule(
        name: String,
        platforms: List<String> = listOf(IOS_SIMULATOR_PLATFORM),
        variant: String = COMPILER_PLUGIN_VARIANT,
    ) = write(
        "$name/module.yaml",
        lines(
            "product:",
            "  type: lib",
            "  platforms: [${platforms.joinToString()}]",
            "",
            "repositories:",
            "  - mavenLocal",
            "",
            "settings:",
            "  kotlin:",
            "    version: $KOTLIN_VERSION",
            *compilerPluginSettings(variant),
        ),
    )

    /**
     * Copies the checked-in example project in, and points its modules at `mavenLocal` so the jar
     * this build just published is the one they resolve.
     *
     * That one line is the only difference between what runs here and what a consumer copies: the
     * versions the example pins are the ones this build produces, which
     * `ToolchainExampleConsistencyTest` checks on every host rather than leaving to this lot.
     */
    fun copyExample() {
        EXAMPLE.copyRecursively(root, overwrite = true)
        root
            .walkTopDown()
            .filter { it.name == "module.yaml" }
            .forEach { module ->
                val text = module.readText()
                check(SETTINGS_BLOCK in text) { "$module has no `settings:` block to anchor the repository on" }
                module.writeText(text.replace(SETTINGS_BLOCK, "repositories:\n  - mavenLocal\n\n$SETTINGS_BLOCK"))
            }
    }

    /** Runs the CLI, whatever it answers. */
    fun run(vararg arguments: String): Result {
        val builder =
            ProcessBuilder(listOf("/bin/sh", launcher.absolutePath) + arguments)
                .directory(root)
                .redirectErrorStream(true)
        builder.environment().apply {
            put("KOTLIN_CLI_WRAPPER_PATH", wrapper.absolutePath)
            put("KOTLIN_CLI_NO_WELCOME_BANNER", "1")
        }
        val process = builder.start()
        // Drained before waiting: the CLI is talkative enough to fill the pipe and deadlock.
        val output = process.inputStream.bufferedReader().readText()
        if (!process.waitFor(TIMEOUT_MINUTES, TimeUnit.MINUTES)) {
            process.destroyForcibly()
            error("the Kotlin CLI did not finish within $TIMEOUT_MINUTES minutes:\n$output")
        }
        return Result(process.exitValue(), output)
    }

    /** Runs the CLI and fails the test when the CLI fails. */
    fun succeed(vararg arguments: String): Result =
        run(*arguments).also { result ->
            check(result.exitCode == 0) {
                "`kotlin ${arguments.joinToString(" ")}` failed with ${result.exitCode}:\n${result.output}"
            }
        }

    /**
     * The ids of the matching tasks in the project's graph, read from the CLI rather than
     * reconstructed: the naming (`:app:frameworkIosSimulatorArm64Debug`) is the toolchain's own
     * business, and so is the number of them - one framework task per platform of the module.
     */
    fun taskIds(matching: (String) -> Boolean): List<String> {
        val output = succeed("show", "tasks").output
        val ids =
            output
                .lineSequence()
                .mapNotNull { TASK_LINE.matchEntire(it.trim())?.groupValues?.get(1) }
                .filter(matching)
                .sorted()
                .toList()
        check(ids.isNotEmpty()) { "no task matched in:\n$output" }
        return ids
    }

    /** The one matching task, when there is expected to be exactly one. */
    fun taskId(matching: (String) -> Boolean): String =
        taskIds(matching).let { ids ->
            check(ids.size == 1) { "expected exactly one matching task, got $ids" }
            ids.single()
        }

    /**
     * Looks an output up by name instead of by path: each one sits under a task output directory
     * whose layout is internal to the toolchain, and pinning it here would break these tests on a
     * toolchain upgrade for no good reason.
     */
    fun output(name: String): File = outputs(name).first()

    /** Every output of that name: one per platform, for anything built per architecture. */
    fun outputs(name: String): List<File> =
        root
            .walkTopDown()
            .filter { it.name == name }
            .sortedBy { it.path }
            .toList()
            .also { found -> check(found.isNotEmpty()) { "no $name was produced under $root" } }

    /** The entries of a klib, which the toolchain writes as a zip and Gradle as a directory. */
    fun klibEntries(klib: File): Set<String> =
        if (klib.isDirectory) {
            klib
                .walkTopDown()
                .filter { it.isFile }
                .map { it.relativeTo(klib).invariantSeparatorsPath }
                .toSet()
        } else {
            ZipFile(klib).use { zip ->
                zip
                    .entries()
                    .toList()
                    .map { it.name }
                    .toSet()
            }
        }

    data class Result(
        val exitCode: Int,
        val output: String,
    )

    companion object {
        const val IOS_SIMULATOR_PLATFORM = "iosSimulatorArm64"

        /** The framework the toolchain links for an `ios/app`; the name is not configurable. */
        const val FRAMEWORK_NAME = "KotlinModules"

        const val PLUGIN_ID = "io.github.frankois944.kmpSwiftCodeBundling"

        private const val TIMEOUT_MINUTES = 60L

        /** Anchored on, rather than appended to, so a module file that changed shape fails loudly. */
        private const val SETTINGS_BLOCK = "settings:\n"

        private val TASK_LINE = Regex("""task (\S+)(?: -> .*)?""")

        /** Version of the plugin under test, published to `mavenLocal` by the Gradle task. */
        val PLUGIN_VERSION: String
            get() = System.getProperty("pluginVersion") ?: error("pluginVersion system property is not set")

        /**
         * The Kotlin version the fixtures pin. Pinned, and not left to the toolchain's default,
         * because it decides which compiler plugin artifact is the right one - and the toolchain
         * moves its default Kotlin on its own schedule.
         */
        val KOTLIN_VERSION: String
            get() = System.getProperty("kotlinVersion") ?: error("kotlinVersion system property is not set")

        /** The artifact a consumer picks by hand, from the Kotlin version they build with. */
        val COMPILER_PLUGIN_VARIANT: String
            get() = KOTLIN_VERSION.split('.').take(2).joinToString(".")

        /**
         * A published build that is *newer* than the pinned Kotlin, if there is one: the mistake a
         * consumer choosing the artifact by hand can make, and the one the compiler cannot survive.
         */
        val VARIANT_NEWER_THAN_KOTLIN: String?
            get() =
                System
                    .getProperty("compilerPluginVariants")
                    .orEmpty()
                    .split(',')
                    .filter { it.isNotBlank() }
                    .firstOrNull { variant -> variant > COMPILER_PLUGIN_VARIANT }

        /** The CLI version, from the version catalog. */
        val TOOLCHAIN_VERSION: String
            get() =
                System.getProperty("kotlinToolchainVersion")
                    ?: error("kotlinToolchainVersion system property is not set")

        /** Checksum of the distribution, which the CLI expects its wrapper to declare. */
        val TOOLCHAIN_SHA256: String
            get() =
                System.getProperty("kotlinToolchainSha256")
                    ?: error("kotlinToolchainSha256 system property is not set")

        /** The example project at the root of the repository, which the end-to-end test builds. */
        private val EXAMPLE: File
            get() =
                File(
                    System.getProperty("toolchainExample")
                        ?: error("toolchainExample system property is not set"),
                )

        /** The CLI distribution, resolved and unpacked by `:plugin:extractKotlinToolchainCli`. */
        private val launcher: File
            get() =
                File(
                    System.getProperty("kotlinToolchainCli")
                        ?: error("kotlinToolchainCli system property is not set"),
                ).resolve("bin/launcher.sh")

        /** Skips the test unless the host can link an Apple framework and has the CLI at hand. */
        fun assumeToolchainCanRun() {
            assumeTrue("needs macOS", System.getProperty("os.name").startsWith("Mac"))
            assumeTrue("needs Xcode command line tools", runsSuccessfully("xcrun", "--find", "swiftc"))
            assumeTrue("needs the Kotlin Toolchain distribution", launcher.isFile)
        }

        /**
         * The `settings.kotlin.compilerPlugins` entry, written at the indentation the module files
         * need. This block is the whole integration: one artifact and a map of static strings.
         */
        private fun compilerPluginSettings(variant: String = COMPILER_PLUGIN_VARIANT): Array<String> =
            arrayOf(
                "    compilerPlugins:",
                "      - id: $PLUGIN_ID",
                "        dependency: $PLUGIN_ID:compiler-plugin-kotlin-$variant:$PLUGIN_VERSION",
                "        options:",
                "          swiftVersion: \"5\"",
            )

        private fun lines(vararg lines: String): String = lines.joinToString(separator = "\n")

        private fun runsSuccessfully(vararg command: String): Boolean =
            runCatching {
                ProcessBuilder(*command)
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start()
                    .waitFor() == 0
            }.getOrDefault(false)
    }
}
