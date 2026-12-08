import dev.detekt.gradle.Detekt
import org.gradle.api.file.SourceDirectorySet
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    kotlin("jvm")
    alias(libs.plugins.mavenPublish)
}

/**
 * The compiler plugin is loaded inside the Kotlin/Native compiler and uses its internal API, so a
 * jar built against one Kotlin version will not run inside another. The same sources are therefore
 * compiled once per supported Kotlin version, and every build is embedded in the Gradle plugin's jar,
 * which extracts the one matching the Kotlin version of the consuming build. Each one is also
 * published to Maven Central on its own, for the build tools that cannot read a Gradle plugin.
 *
 * This project - `:compiler-plugin-kotlin-2.5`, whose directory is deliberately named after no
 * Kotlin version - owns the sources, the tests and the linter configuration, and builds the newest
 * supported version. The older ones are `:compiler-plugin-kotlin-2.2`, `:compiler-plugin-kotlin-2.3`
 * and `:compiler-plugin-kotlin-2.4`, which point their source directories back here.
 */
val kotlinCompilerVersion = libs.versions.kotlinCompiler25.get()
val artifactName = "compiler-plugin-kotlin-2.5"

/** KGP adds a `kotlin` source directory set to every Java source set, without a typed accessor. */
val SourceSet.kotlinSources: SourceDirectorySet
    get() = (this as ExtensionAware).extensions.getByName("kotlin") as SourceDirectorySet

// `src/common` holds everything; the compat directories only the handful of names JetBrains renamed.
// Two independent axes: the registrar changed in 2.3, the Kotlin/Native config types in 2.4. Kotlin
// 2.5 renamed nothing we use, so it compiles the same directories as 2.4 - against its own compiler,
// because the jars are not binary compatible (`LinkerPhaseInput` gained fields, so its `copy` changed).
sourceSets.named("main") {
    kotlinSources.setSrcDirs(
        listOf(
            "src/common/kotlin",
            "src/konan-2.4/kotlin",
            "src/registrar-2.3/kotlin",
        ),
    )
    java.setSrcDirs(emptyList<String>())
    resources.setSrcDirs(listOf("src/common/resources"))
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

    testImplementation(libs.junit)
    testImplementation("org.jetbrains.kotlin:kotlin-native-compiler-embeddable:$kotlinCompilerVersion")
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

// The compat directories of the older variants belong to no source set here, so detekt would never
// look at them - which is how seventeen over-long lines got in unnoticed. This task has no type
// resolution, so analysing sources written against three different Kotlin versions is fine.
tasks.withType<Detekt>().configureEach {
    setSource(
        files(
            "src/common/kotlin",
            "src/konan-2.2/kotlin",
            "src/konan-2.4/kotlin",
            "src/registrar-2.2/kotlin",
            "src/registrar-2.3/kotlin",
            "src/test/kotlin",
        ),
    )
}

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
        // Compiler plugin entry points (CompilerPluginRegistrar, CommandLineProcessor) are all
        // marked experimental; there is no stable alternative to opt out of.
        optIn.add("org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi")
        // Kotlin 2.5 put `MESSAGE_COLLECTOR_KEY` behind this error-level opt-in. The marker does not
        // exist before 2.5, so the shared sources cannot name it: it is opted into here instead, and
        // must stay on every project compiled against Kotlin 2.5 or newer - including this one's
        // thin copy once a newer Kotlin takes over this directory.
        optIn.add("org.jetbrains.kotlin.config.MessageCollectorAccess")
    }
}
