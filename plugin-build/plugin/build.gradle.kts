import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.security.MessageDigest
import java.time.Duration

plugins {
    kotlin("jvm")
    `java-gradle-plugin`
    alias(libs.plugins.pluginPublish)
}

// The functional tests build a real Kotlin Multiplatform project, so the Kotlin Gradle Plugin has to
// be on the classpath injected by `withPluginClasspath()` - it is only `compileOnly` for the plugin
// itself, which must never bundle it.
val functionalTestPluginClasspath: Configuration =
    configurations.create("functionalTestPluginClasspath") {
        isCanBeConsumed = false
        isCanBeResolved = true
    }

dependencies {
    implementation(kotlin("stdlib"))
    implementation(gradleApi())

    // The Kotlin Gradle Plugin is provided by the consuming build, never bundled.
    compileOnly(libs.kotlin.gradle.plugin.min)
    functionalTestPluginClasspath(libs.kotlin.gradle.plugin)

    testImplementation(libs.junit)
    testImplementation(gradleTestKit())
}

tasks.pluginUnderTestMetadata {
    pluginClasspath.from(functionalTestPluginClasspath)
}

// Integration tests build real Apple frameworks, so they need macOS, Xcode and the Kotlin/Native
// toolchain. They live in their own source set and their own task: `test` has to stay runnable
// anywhere and fast.
val integrationTestSourceSet: SourceSet = sourceSets.create("integrationTest")

configurations.named("integrationTestImplementation") {
    extendsFrom(configurations.getByName("testImplementation"))
}

// Both source sets, otherwise `test` loses the injected plugin classpath.
gradlePlugin.testSourceSets(sourceSets["test"], integrationTestSourceSet)

// Every Kotlin version the compiler plugin is built for, with the compiler it is built against.
val compilerPluginVariants =
    listOf(
        "2.2" to libs.versions.kotlinCompiler22,
        "2.3" to libs.versions.kotlinCompiler23,
        "2.4" to libs.versions.kotlinCompiler24,
        "2.5" to libs.versions.kotlinCompiler25,
    )

val kotlinVersionMatrixTestClass = "*KotlinVersionIntegrationTest"

// What Maven Central requires of a POM, over the coordinates themselves.
val requiredPomTags = listOf("name", "description", "url", "licenses", "developers", "scm")

// The checked-in Kotlin Toolchain example, at the root of the repository beside `example/`. It is
// what `toolchainTest` builds rather than a fixture of its own, so the YAML a consumer copies is the
// YAML that is tested; `test` only reads it, to check the versions it pins are still current.
val toolchainExample: File = rootDir.parentFile.resolve("example-toolchain")

fun Test.useToolchainExample() {
    check(toolchainExample.isDirectory) { "the Kotlin Toolchain example is not at $toolchainExample" }
    inputs.dir(toolchainExample).withPropertyName("toolchainExample")
    systemProperty("toolchainExample", toolchainExample.absolutePath)
}

tasks.test {
    useToolchainExample()
    systemProperty("pluginVersion", project.version.toString())
    systemProperty("kotlinVersion", libs.versions.kotlin.get())
}

fun Test.configureIntegrationTest() {
    group = LifecycleBasePlugin.VERIFICATION_GROUP

    testClassesDirs = integrationTestSourceSet.output.classesDirs
    // Plus the main output, for its generated resources: the embedded compiler plugin jars are what
    // `KotlinToolchainStyleIntegrationTest` hands to the compiler, standing in for a build tool that
    // resolves them itself. The source set's own classpath does not carry the main output.
    classpath = integrationTestSourceSet.runtimeClasspath + sourceSets["main"].output
    shouldRunAfter(tasks.test)

    // The generated projects resolve the plugin the way a real consumer does, from a repository, so
    // it has to be published first. The compiler plugins travel inside its jar.
    dependsOn("publishToMavenLocal")

    systemProperty("pluginVersion", project.version.toString())
    systemProperty("kotlinVersions", compilerVariantKotlinVersions.joinToString(","))
    systemProperty("skieVersion", libs.versions.skie.get())
    systemProperty("composeVersion", libs.versions.compose.get())
    systemProperty("kotlinVersion", libs.versions.kotlin.get())

    // A Kotlin/Native link is slow, and the first one downloads the toolchain.
    timeout.set(Duration.ofMinutes(60))
}

val compilerVariantKotlinVersions = compilerPluginVariants.map { (_, kotlinVersion) -> kotlinVersion.get() }

val integrationTest =
    tasks.register<Test>("integrationTest") {
        description = "Builds real Apple frameworks with the plugin. Requires macOS with Xcode."
        configureIntegrationTest()
        filter { excludeTestsMatching(kotlinVersionMatrixTestClass) }
    }

val kotlinVersionTest =
    tasks.register<Test>("kotlinVersionTest") {
        description =
            "Links a framework with every supported Kotlin version. Downloads one Kotlin/Native toolchain each."
        configureIntegrationTest()
        filter { includeTestsMatching(kotlinVersionMatrixTestClass) }
        shouldRunAfter(integrationTest)
    }

// The compiler plugin is built once per supported Kotlin version, and every build ships inside this
// plugin's jar: the plugin extracts the one matching the consumer's Kotlin at run time
// (`CompilerPluginJar`). A Gradle consumer therefore resolves one artifact and needs no extra
// repository - version 0.2.0 published the Gradle plugin alone and could not find its compiler
// plugin anywhere. The jars are published to Maven Central as well, for the build tools that take a
// compiler plugin by coordinates, but this plugin never resolves them from there.
//
// Written into a generated resource directory rather than through a `processResources` hook, which
// IntelliJ cannot model and warns about on every Gradle sync.
val embeddedCompilerPlugins: Configuration =
    configurations.create("embeddedCompilerPlugins") {
        isCanBeConsumed = false
        isCanBeResolved = true
        // Only the jars themselves: everything they need is provided by the Kotlin/Native compiler.
        isTransitive = false
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
            attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
            attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
        }
    }

dependencies {
    compilerPluginVariants.forEach { (variant, _) ->
        embeddedCompilerPlugins(project(":compiler-plugin-kotlin-$variant"))
    }
}

val generatedPluginResources: Provider<Directory> = layout.buildDirectory.dir("generated/pluginResources")

// Where `CompilerPluginJar` looks the jars up, as a resource path.
val embeddedCompilerPluginsPath = "io/github/frankois944/kmpSwiftCodeBundling/compiler-plugins"

val embeddedCompilerPluginsDirectory: Provider<Directory> =
    generatedPluginResources.map { it.dir(embeddedCompilerPluginsPath) }

val embedCompilerPlugins =
    tasks.register<Sync>("embedCompilerPlugins") {
        // The sync root is the whole generated resource directory, not just the jars' own
        // subdirectory, so nothing an earlier version of this build left there ends up in the jar.
        into(generatedPluginResources)
        from(embeddedCompilerPlugins) {
            into(embeddedCompilerPluginsPath)
        }
        // `compiler-plugin-kotlin-2.5-<version>.jar` -> `compiler-plugin-kotlin-2.5.jar`: the plugin
        // looks its jar up by Kotlin variant only, the version is its own.
        rename("""(compiler-plugin-kotlin-\d+\.\d+)-.+\.jar""", "$1.jar")

        // Locals, not the script's own values: a task action capturing the script cannot be stored in
        // the configuration cache.
        val expected = compilerPluginVariants.map { (variant, _) -> "compiler-plugin-kotlin-$variant.jar" }.toSet()
        val directory = embeddedCompilerPluginsDirectory
        doLast {
            val embeddedDirectory = directory.get().asFile
            val embedded = embeddedDirectory.list().orEmpty().toSet()
            check(embedded == expected) { "Expected to embed $expected, embedded $embedded." }
        }
    }

// ---- The Kotlin Toolchain ---------------------------------------------------------------------
//
// The toolchain (ex-Amper) runs no Gradle plugin: it takes a Kotlin compiler plugin by Maven
// coordinates. These tests drive its real `kotlin` CLI over a fixture project, which is the only way
// to cover the half of the path that is not ours - resolving the published artifact, passing it to
// the klib compilations and to the framework link, and handing it options as static strings.
val toolchainTestSourceSet: SourceSet = sourceSets.create("toolchainTest")

configurations.named("toolchainTestImplementation") {
    extendsFrom(configurations.getByName("testImplementation"))
}

// The CLI is a self-contained distribution, not a library: resolved as a plain artifact so the
// version is pinned in the catalog and Gradle caches the download like any other dependency.
val kotlinToolchainCli: Configuration =
    configurations.create("kotlinToolchainCli") {
        isCanBeConsumed = false
        isCanBeResolved = true
        isTransitive = false
    }

dependencies {
    // The string form of this is `org.jetbrains.kotlin:kotlin-cli:<version>:dist@tgz`; it goes
    // through the catalog so that the version sits with the others and can be bumped like them.
    kotlinToolchainCli(
        variantOf(libs.kotlin.cli) {
            classifier("dist")
            artifactType("tgz")
        },
    )
}

val kotlinToolchainCliDirectory: Provider<Directory> = layout.buildDirectory.dir("kotlin-toolchain/cli")

val extractKotlinToolchainCli =
    tasks.register("extractKotlinToolchainCli") {
        description = "Unpacks the Kotlin Toolchain CLI distribution that `toolchainTest` drives."

        val archive: FileCollection = kotlinToolchainCli
        val target = kotlinToolchainCliDirectory
        inputs.files(archive)
        outputs.dir(target)

        doLast {
            val directory = target.get().asFile
            directory.deleteRecursively()
            directory.mkdirs()
            // `tar`, not `tarTree`: the distribution is a few hundred megabytes of jars, and
            // unpacking it through Gradle's file API costs minutes for nothing.
            val exitCode =
                ProcessBuilder("tar", "-xzf", archive.singleFile.absolutePath, "-C", directory.path)
                    .inheritIO()
                    .start()
                    .waitFor()
            check(exitCode == 0) { "unpacking the Kotlin Toolchain CLI failed with $exitCode" }
        }
    }

fun sha256(file: File): String =
    MessageDigest
        .getInstance("SHA-256")
        .digest(file.readBytes())
        .joinToString("") { byte: Byte -> "%02x".format(byte) }

// The variant the fixtures ask for, from the Kotlin version they pin - the same arithmetic the test
// does, and the only variant that has to be in `mavenLocal` for them to resolve it.
val toolchainTestVariant =
    libs.versions.kotlin
        .get()
        .split(".")
        .take(2)
        .joinToString(".")

tasks.register<Test>("toolchainTest") {
    description = "Builds a Kotlin Toolchain project with the real `kotlin` CLI. Requires macOS with Xcode."
    group = LifecycleBasePlugin.VERIFICATION_GROUP

    check(compilerPluginVariants.any { (variant, _) -> variant == toolchainTestVariant }) {
        "no compiler plugin is built for Kotlin $toolchainTestVariant, which the toolchain fixtures pin"
    }

    testClassesDirs = toolchainTestSourceSet.output.classesDirs
    classpath = toolchainTestSourceSet.runtimeClasspath
    shouldRunAfter(tasks.test)

    // Only the compiler plugins: the toolchain never sees the Gradle plugin, and resolving the jar
    // from a repository is precisely what is under test. Every variant is published, not just the
    // one the fixtures pin: one test deliberately asks for the wrong one.
    compilerPluginVariants.forEach { (variant, _) ->
        dependsOn(":compiler-plugin-kotlin-$variant:publishToMavenLocal")
    }
    dependsOn(extractKotlinToolchainCli)

    useToolchainExample()
    systemProperty("pluginVersion", project.version.toString())
    systemProperty("kotlinVersion", libs.versions.kotlin.get())
    systemProperty("kotlinToolchainVersion", libs.versions.kotlinToolchain.get())
    systemProperty(
        "compilerPluginVariants",
        compilerPluginVariants.joinToString(",") { (variant, _) -> variant },
    )
    // Lazily, so no build that merely configures this task resolves the distribution: it is a few
    // hundred megabytes, and only this task needs it.
    val distribution: FileCollection = kotlinToolchainCli
    val directory = kotlinToolchainCliDirectory
    jvmArgumentProviders.add(
        CommandLineArgumentProvider {
            listOf(
                "-DkotlinToolchainCli=${directory.get().asFile.absolutePath}",
                // The CLI parses the wrapper script it was started from and refuses to run unless it
                // declares both the version and the checksum of the distribution.
                "-DkotlinToolchainSha256=${sha256(distribution.singleFile)}",
            )
        },
    )

    // The first run downloads a JRE for the CLI and a Kotlin/Native toolchain, then links a
    // framework and compiles Swift.
    timeout.set(Duration.ofMinutes(90))
}

sourceSets.named("main") {
    // `files(...).builtBy(...)` and not `map`/`flatMap` on the task provider: mapping to a provider
    // that has no producer of its own (`layout.buildDirectory`) silently drops the task dependency,
    // and the jars would never be copied in.
    resources.srcDir(files(generatedPluginResources).builtBy(embedCompilerPlugins))
}

java {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_1_8)
    }
}

gradlePlugin {
    plugins {
        create(property("ID").toString()) {
            id = property("ID").toString()
            implementationClass = property("IMPLEMENTATION_CLASS").toString()
            version = property("VERSION").toString()
            description = property("DESCRIPTION").toString()
            displayName = property("DISPLAY_NAME").toString()
            // Note: tags cannot include "plugin" or "gradle" when publishing
            tags.set(listOf("kotlin", "multiplatform", "swift", "ios", "kmp"))
        }
    }
}

gradlePlugin {
    website.set(property("WEBSITE").toString())
    vcsUrl.set(property("VCS_URL").toString())
}

// Use Detekt with type resolution for check
tasks.named("check").configure {
    this.setDependsOn(
        this.dependsOn.filterNot {
            it is TaskProvider<*> && it.name == "detekt"
        } + tasks.named("detektMain"),
    )
}

// Where `generatePomFileForMavenPublication` writes, in the project that publishes the variant.
fun compilerPluginPom(variant: String): File =
    project(":compiler-plugin-kotlin-$variant")
        .layout
        .buildDirectory
        .file("publications/maven/pom-default.xml")
        .get()
        .asFile

// The four jars are Maven artifacts too - a build tool that is not Gradle names one by coordinates,
// so their POMs are part of the contract. A POM Maven Central refuses would otherwise only come to
// light at release time, after `publishPlugins` has already taken the version on the Plugin Portal.
// So the POMs are generated and read on every `check`, with no repository involved.
//
// Not the Kotlin Gradle Plugin's own `checkPomFileForMavenPublication`: that one also demands a
// developer e-mail and organization, which Central does not ask for.
val verifyCompilerPluginPoms =
    tasks.register("verifyCompilerPluginPoms") {
        description = "Checks every published compiler plugin POM carries what Maven Central requires."
        group = LifecycleBasePlugin.VERIFICATION_GROUP

        compilerPluginVariants.forEach { (variant, _) ->
            dependsOn(":compiler-plugin-kotlin-$variant:generatePomFileForMavenPublication")
        }

        // Plain values in the action, as everywhere else in this build: the configuration cache does
        // not have to serialize a project or a task.
        val poms = compilerPluginVariants.map { (variant, _) -> variant to compilerPluginPom(variant) }
        val expectedVersion = project.version.toString()
        val report =
            layout.buildDirectory
                .file("reports/compiler-plugin-poms.txt")
                .get()
                .asFile

        inputs.files(poms.map { (_, pom) -> pom })
        outputs.file(report)

        doLast {
            val checked =
                poms.map { (variant, pom) ->
                    val text = pom.readText()
                    val missing = requiredPomTags.filterNot { tag -> "<$tag>" in text }
                    check(missing.isEmpty()) {
                        "the POM of Kotlin $variant is missing ${missing.joinToString()} - see POM_* in gradle.properties"
                    }
                    // The artifact id is what a Kotlin Toolchain consumer types by hand, and the
                    // README names: publishing it under another one breaks both.
                    check("<artifactId>compiler-plugin-kotlin-$variant</artifactId>" in text) {
                        "the POM of Kotlin $variant does not publish compiler-plugin-kotlin-$variant"
                    }
                    check("<version>$expectedVersion</version>" in text) {
                        "the POM of Kotlin $variant does not publish version $expectedVersion"
                    }
                    "compiler-plugin-kotlin-$variant:$expectedVersion"
                }
            report.writeText(checked.joinToString("\n", postfix = "\n"))
        }
    }

tasks.named("check").configure { dependsOn(verifyCompilerPluginPoms) }

tasks.register("setupPluginUploadFromEnvironment") {
    doLast {
        val key = System.getenv("GRADLE_PUBLISH_KEY")
        val secret = System.getenv("GRADLE_PUBLISH_SECRET")

        if (key == null || secret == null) {
            throw GradleException("gradlePublishKey and/or gradlePublishSecret are not defined environment variables")
        }

        System.setProperty("gradle.publish.key", key)
        System.setProperty("gradle.publish.secret", secret)
    }
}
