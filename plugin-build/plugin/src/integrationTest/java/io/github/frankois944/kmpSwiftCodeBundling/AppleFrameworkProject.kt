package io.github.frankois944.kmpSwiftCodeBundling

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.junit.Assume.assumeTrue
import java.io.File

/**
 * A generated Kotlin Multiplatform project that really links an Apple framework.
 *
 * Unlike the functional tests, these builds run the Kotlin/Native toolchain and `swiftc`, so they
 * are skipped anywhere they cannot succeed rather than failing.
 */
internal class AppleFrameworkProject(
    private val root: File,
    private val target: String = "iosSimulatorArm64",
    private val targetTriple: String = "arm64-apple-ios-simulator",
    /** macOS frameworks are versioned bundles; every other Apple platform is flat. */
    private val isVersionedBundle: Boolean = false,
    /**
     * When set, the project resolves both plugins from repositories at this Kotlin version instead
     * of taking them from the classpath TestKit injects. That is the only way to exercise a Kotlin
     * version other than the one this build was compiled against - and it goes through the real
     * plugin marker, exactly as a consumer would.
     *
     * It is also the only mode a third-party plugin can be trusted in: SKIE finds the Kotlin Gradle
     * Plugin by loading `KotlinBasePlugin` from its own class loader and testing the applied plugins
     * against it, which never matches the copy TestKit injects. SKIE then logs that it cannot infer
     * the Kotlin version and quietly does nothing.
     */
    private val kotlinVersion: String? = null,
    /** When set, the project also applies the real SKIE plugin at this version. */
    private val skieVersion: String? = null,
    /**
     * When set, the project also applies the real Compose Multiplatform plugin, and the Compose
     * compiler plugin, at this version. Like SKIE, it needs a [kotlinVersion]: both look the Kotlin
     * Gradle Plugin up from their own class loader.
     */
    private val composeVersion: String? = null,
    /**
     * When false the project does not apply this Gradle plugin at all, which is how a build tool
     * that has no Gradle plugin uses the feature: the compiler plugin is handed to the compiler
     * directly, see [toolchainStyleModule].
     */
    private val applyGradlePlugin: Boolean = true,
) {
    val frameworkDirectory: File
        get() = root.resolve("build/bin/$target/debugFramework/$FRAMEWORK_NAME.framework")

    private val frameworkContent: File
        get() = if (isVersionedBundle) frameworkDirectory.resolve("Versions/A") else frameworkDirectory

    val frameworkBinary: File
        get() = frameworkContent.resolve(FRAMEWORK_NAME)

    val modulemapFile: File
        get() = frameworkContent.resolve("Modules/module.modulemap")

    val swiftModuleDirectory: File
        get() = frameworkContent.resolve("Modules/$FRAMEWORK_NAME.swiftmodule")

    val swiftModule: File
        get() = swiftModuleDirectory.resolve("$targetTriple.swiftmodule")

    val swiftInterface: File
        get() = swiftModuleDirectory.resolve("$targetTriple.swiftinterface")

    val swiftHeader: File
        get() = frameworkContent.resolve("Headers/$FRAMEWORK_NAME-Swift.h")

    val xcFrameworkDirectory: File
        get() = root.resolve("build/XCFrameworks/debug/$FRAMEWORK_NAME.xcframework")

    /** Derived by the compiler plugin from the framework's output path, beside the binary directory. */
    private val workDirectory: File
        get() = root.resolve("build/bin/$target/swift-code-bundling/debugFramework")

    val swiftObjectFiles: File
        get() = workDirectory.resolve("objects")

    /** Holds the swiftc command line and its output, including `-driver-show-incremental` remarks. */
    val swiftcLog: File
        get() = workDirectory.resolve("logs/swiftc.log")

    fun write(
        path: String,
        content: String,
    ): File =
        root.resolve(path).apply {
            parentFile.mkdirs()
            writeText(content.trimIndent())
        }

    /** A single-module project: Kotlin and Swift in the module that produces the framework. */
    fun singleModule(
        pluginConfiguration: String = "",
        isStatic: Boolean = false,
        skieConfiguration: String = "",
    ) {
        writeSettings("")
        write(
            "build.gradle.kts",
            """
            plugins {
                $pluginsBlock
            }

            kotlin {
                $target {
                    binaries.framework {
                        baseName = "$FRAMEWORK_NAME"
                        isStatic = $isStatic
                    }
                }
            }

            swiftCodeBundling {
                $pluginConfiguration
            }

            ${skieBlock(skieConfiguration)}
            """,
        )
        writePlaceholderKotlin("src/commonMain/kotlin/Placeholder.kt")
    }

    /**
     * A single module built the way a build tool with no Gradle plugin builds one: the compiler
     * plugin is passed to the Kotlin/Native compiler with `-Xplugin=`, on the klib compilation and
     * on the link, and its options as `-P plugin:<id>:<key>=<value>`. That is exactly what the
     * Kotlin Toolchain does with a `compilerPlugins:` entry of a `module.yaml`, and nothing of this
     * project's Gradle plugin takes part.
     *
     * The Swift sits beside the Kotlin, the convention the compiler plugin follows when it is the
     * one collecting the sources.
     */
    fun toolchainStyleModule(compilerPluginJar: File) {
        writeSettings("")
        write(
            "build.gradle.kts",
            """
            import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile

            plugins {
                $pluginsBlock
            }

            kotlin {
                $target {
                    binaries.framework {
                        baseName = "$FRAMEWORK_NAME"
                    }
                }
            }

            val swiftBundling = listOf(
                "-Xplugin=${compilerPluginJar.absolutePath}",
                "-P",
                "plugin:$PLUGIN_ID:swiftVersion=5",
            )

            // On the compilation only: the Kotlin Gradle Plugin passes a compilation's free
            // compiler arguments to its link task as well, so both invocations get the plugin -
            // adding them to the link task too would pass every option twice and fail the link.
            tasks.withType<KotlinNativeCompile>().configureEach {
                compilerOptions.freeCompilerArgs.addAll(swiftBundling)
            }
            """,
        )
        writePlaceholderKotlin("src/commonMain/kotlin/Placeholder.kt")
    }

    /** The klib this module produces, which is where its bundled Swift has to end up. */
    val klib: File
        get() =
            root
                .resolve("build/classes/kotlin/$target/main/klib")
                .listFiles()
                .orEmpty()
                .single()

    /** Kept on one line: a multi-line insert would defeat the `trimIndent` of the template. */
    private fun skieBlock(configuration: String): String = if (skieVersion == null) "" else "skie { $configuration }"

    /**
     * A single module using Compose Multiplatform resources, its framework also assembled into an
     * XCFramework - the two together are what the Compose plugin wires its resources through.
     */
    fun composeModule() {
        val composeVersion = checkNotNull(composeVersion) { "composeVersion is not set" }
        writeSettings("")
        write(
            "build.gradle.kts",
            """
            import org.jetbrains.kotlin.gradle.plugin.mpp.apple.XCFramework

            plugins {
                $pluginsBlock
            }

            kotlin {
                val xcFramework = XCFramework("$FRAMEWORK_NAME")
                $target {
                    binaries.framework {
                        baseName = "$FRAMEWORK_NAME"
                        xcFramework.add(this)
                    }
                }
                sourceSets.commonMain.dependencies {
                    implementation("org.jetbrains.compose.runtime:runtime:$composeVersion")
                    implementation("org.jetbrains.compose.components:components-resources:$composeVersion")
                }
            }
            """,
        )
        write(
            "src/commonMain/composeResources/values/strings.xml",
            """
            <resources>
                <string name="greeting">hello from compose resources</string>
            </resources>
            """,
        )
        // Goes through the generated accessor, so the resources really are wired into the build.
        write(
            "src/commonMain/kotlin/Greeting.kt",
            """
            import integration_test.generated.resources.Res
            import integration_test.generated.resources.greeting
            import org.jetbrains.compose.resources.getString

            suspend fun composeGreeting(): String = getString(Res.string.greeting)
            """,
        )
    }

    /**
     * Two modules: the Swift lives in a library the framework module merely depends on, so it can
     * only reach the framework by travelling through the library's klib.
     */
    fun withLibraryModule() {
        writeSettings("""include(":library")""")
        write(
            "build.gradle.kts",
            """
            plugins {
                $pluginsBlock
            }

            kotlin {
                $target {
                    binaries.framework {
                        baseName = "$FRAMEWORK_NAME"
                    }
                }
                sourceSets.commonMain.dependencies {
                    implementation(project(":library"))
                }
            }
            """,
        )
        writePlaceholderKotlin("src/commonMain/kotlin/Placeholder.kt")
        write(
            "library/build.gradle.kts",
            """
            plugins {
                $pluginsBlock
            }

            kotlin {
                $target()
            }
            """,
        )
    }

    /**
     * With no [kotlinVersion] the plugins come from the classpath TestKit injects, so they carry no
     * version; with one, both are resolved from repositories through their plugin markers, exactly
     * as a consumer resolves them. SKIE is always resolved from a repository.
     */
    private val pluginsBlock: String
        get() =
            listOfNotNull(
                pluginLine("org.jetbrains.kotlin.multiplatform", kotlinVersion),
                PLUGIN_ID.takeIf { applyGradlePlugin }?.let { pluginLine(it, kotlinVersion?.let { PLUGIN_VERSION }) },
                skieVersion?.let { pluginLine(SKIE_PLUGIN_ID, it) },
                composeVersion?.let { pluginLine(COMPOSE_COMPILER_PLUGIN_ID, kotlinVersion) },
                composeVersion?.let { pluginLine(COMPOSE_PLUGIN_ID, it) },
            ).joinToString("\n")

    private fun pluginLine(
        id: String,
        version: String?,
    ): String = if (version == null) "id(\"$id\")" else "id(\"$id\") version \"$version\""

    /**
     * A module with no Kotlin source at all produces no framework, so every generated project gets
     * one. Nothing under test depends on its content.
     */
    private fun writePlaceholderKotlin(path: String) {
        write(path, "class Placeholder")
    }

    private fun writeSettings(extra: String) {
        write(
            "settings.gradle.kts",
            """
            pluginManagement {
                repositories {
                    mavenLocal()
                    gradlePluginPortal()
                    google()
                    mavenCentral()
                }
            }

            dependencyResolutionManagement {
                repositories {
                    // No mavenLocal here: a real consumer declares the plugin's repository for
                    // plugins only, and the plugin must bring everything else it needs. Declaring
                    // it here is what hid 0.2.0's unpublished compiler plugin.
                    google()
                    mavenCentral()
                }
            }

            rootProject.name = "integration-test"
            $extra
            """,
        )
        write("gradle.properties", "org.gradle.jvmargs=-Xmx3g")
    }

    fun build(vararg arguments: String): BuildResult =
        GradleRunner
            .create()
            .withProjectDir(root)
            .withArguments(*arguments, "--stacktrace")
            .apply { if (kotlinVersion == null) withPluginClasspath() }
            .forwardOutput()
            .build()

    fun link(vararg extraArguments: String): BuildResult =
        build("linkDebugFramework${target.replaceFirstChar { it.uppercase() }}", *extraArguments)

    fun buildAndFail(vararg arguments: String): BuildResult =
        GradleRunner
            .create()
            .withProjectDir(root)
            .withArguments(*arguments, "--stacktrace")
            .apply { if (kotlinVersion == null) withPluginClasspath() }
            .forwardOutput()
            .buildAndFail()

    fun linkAndFail(vararg extraArguments: String): BuildResult =
        buildAndFail("linkDebugFramework${target.replaceFirstChar { it.uppercase() }}", *extraArguments)

    fun assembleXCFramework(vararg extraArguments: String): BuildResult =
        build("assemble${FRAMEWORK_NAME}DebugXCFramework", *extraArguments)

    companion object {
        const val FRAMEWORK_NAME = "IntegrationKit"

        const val PLUGIN_ID = "io.github.frankois944.kmpSwiftCodeBundling"

        const val SKIE_PLUGIN_ID = "co.touchlab.skie"

        const val COMPOSE_PLUGIN_ID = "org.jetbrains.compose"

        const val COMPOSE_COMPILER_PLUGIN_ID = "org.jetbrains.kotlin.plugin.compose"

        /** Version of SKIE the coexistence test applies, from the version catalog. */
        val SKIE_VERSION: String
            get() = System.getProperty("skieVersion") ?: error("skieVersion system property is not set")

        /** Version of Compose Multiplatform the Compose test applies, from the version catalog. */
        val COMPOSE_VERSION: String
            get() = System.getProperty("composeVersion") ?: error("composeVersion system property is not set")

        /** The Kotlin version this build uses, from the version catalog. */
        val KOTLIN_VERSION: String
            get() = System.getProperty("kotlinVersion") ?: error("kotlinVersion system property is not set")

        /** Version of the plugin under test, published to mavenLocal by the Gradle task. */
        val PLUGIN_VERSION: String
            get() = System.getProperty("pluginVersion") ?: error("pluginVersion system property is not set")

        /** Kotlin versions the plugin claims to support, from the version catalog. */
        val SUPPORTED_KOTLIN_VERSIONS: List<String>
            get() = System.getProperty("kotlinVersions")?.split(",").orEmpty()

        /** Skips the test when the host cannot link an Apple framework. */
        fun assumeApplePlatform() {
            assumeTrue("needs macOS", System.getProperty("os.name").startsWith("Mac"))
            assumeTrue("needs Xcode command line tools", runsSuccessfully("xcrun", "--find", "swiftc"))
        }

        /** Skips the test when the platform SDK is not installed in the current Xcode. */
        fun assumeSdkInstalled(sdk: String) {
            assumeTrue("needs the $sdk SDK", runsSuccessfully("xcrun", "--sdk", sdk, "--show-sdk-path"))
        }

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

/** Mach-O symbol names are plain ASCII in the binary, so no toolchain is needed to look for one. */
internal fun File.containsSymbol(name: String): Boolean = readBytes().toString(Charsets.ISO_8859_1).contains(name)
