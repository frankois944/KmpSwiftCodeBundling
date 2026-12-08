import org.gradle.api.file.SourceDirectorySet
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    kotlin("jvm")
    alias(libs.plugins.mavenPublish)
}

/**
 * The Kotlin 2.3 build of the compiler plugin.
 *
 * The sources, the tests and the linter configuration all live in `:compiler-plugin-kotlin-2.5`, which builds
 * the newest supported Kotlin version; this project compiles the very same files against an older
 * compiler. Its jar is embedded in the Gradle plugin's jar (see
 * `plugin-build/plugin/build.gradle.kts`) and published to Maven Central, where a build tool
 * that is not Gradle can resolve it by coordinates.
 */
val kotlinCompilerVersion = libs.versions.kotlinCompiler23.get()
val artifactName = "compiler-plugin-kotlin-2.3"
val shared = "../compiler-plugin/src"

/** KGP adds a `kotlin` source directory set to every Java source set, without a typed accessor. */
val SourceSet.kotlinSources: SourceDirectorySet
    get() = (this as ExtensionAware).extensions.getByName("kotlin") as SourceDirectorySet

sourceSets.named("main") {
    kotlinSources.setSrcDirs(
        listOf(
            "$shared/common/kotlin",
            "$shared/konan-2.2/kotlin",
            "$shared/registrar-2.3/kotlin",
        ),
    )
    java.setSrcDirs(emptyList<String>())
    resources.setSrcDirs(listOf("$shared/common/resources"))
}

val generatedResources = "generated/compilerPluginResources"
val builtAgainstResource = "io/github/frankois944/kmpSwiftCodeBundling/compiler/built-against.properties"

base.archivesName.set(artifactName)

// The Kotlin version this jar is compiled against, baked into a resource of its own so the plugin can
// tell at run time whether the compiler that loaded it is the one it was built for
// (`CompilerVersionGuard`). The jars are not interchangeable across Kotlin minors, and a consumer
// that is not Gradle picks the artifact by hand.
val builtAgainstVersion =
    tasks.register<WriteProperties>("builtAgainstVersion") {
        destinationFile.set(layout.buildDirectory.file("$generatedResources/$builtAgainstResource"))
        property("kotlinVersion", kotlinCompilerVersion)
    }

sourceSets.named("main") {
    resources.srcDir(files(layout.buildDirectory.dir(generatedResources)).builtBy(builtAgainstVersion))
}

// The Kotlin Toolchain - and any build tool that is not Gradle - asks for a compiler plugin by
// Maven coordinates, so this jar has to exist in a repository of its own. `:plugin` goes on
// embedding it in its own jar and resolves nothing from a repository: that, and never the
// publishing, was what broke 0.2.0.
mavenPublishing {
    coordinates(project.group.toString(), artifactName, project.version.toString())
    publishToMavenCentral()
    // The signing key only exists in the release workflow; `publishToMavenLocal` has to work
    // without it, which is how the Kotlin Toolchain path is tried out locally.
    if (providers.gradleProperty("signingInMemoryKey").isPresent) {
        signAllPublications()
    }
}

dependencies {
    // Both are provided by the Kotlin/Native compiler at run time; nothing may be bundled.
    compileOnly(kotlin("stdlib"))
    compileOnly("org.jetbrains.kotlin:kotlin-native-compiler-embeddable:$kotlinCompilerVersion")
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
        optIn.add("org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi")
    }
}

// These files are linted in `:compiler-plugin-kotlin-2.5`. Linting them here as well would have two projects
// reading - and `ktlintFormat` writing - the same files at the same time.
tasks.matching { it.name.startsWith("ktlint") || it.name.startsWith("detekt") }.configureEach {
    enabled = false
}
