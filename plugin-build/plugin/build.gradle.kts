import org.jetbrains.kotlin.gradle.dsl.JvmTarget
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
// (`CompilerPluginJar`). Nothing but the Gradle plugin is published, so a consumer resolves nothing
// else and needs no extra repository - version 0.2.0 published the Gradle plugin alone and could
// not find its compiler plugin anywhere.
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
        // `compiler-plugin-kotlin-2.5-0.3.0.jar` -> `compiler-plugin-kotlin-2.5.jar`: the plugin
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
