pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        // The Kotlin Toolchain CLI distribution is published nowhere else. The content filter keeps
        // every other lookup off this server - and keeps this one off Maven Central.
        exclusiveContent {
            forRepository {
                maven {
                    name = "kotlinToolchain"
                    setUrl("https://packages.jetbrains.team/maven/p/amper/amper")
                }
            }
            filter { includeModule("org.jetbrains.kotlin", "kotlin-cli") }
        }
    }

    versionCatalogs {
        create("libs") {
            from(files("../gradle/libs.versions.toml"))
        }
    }
}

plugins {
    id("com.gradle.develocity") version "4.5.0"
}

develocity {
    buildScan.termsOfUseUrl = "https://gradle.com/terms-of-service"
    buildScan.termsOfUseAgree = "yes"
    buildScan.publishing.onlyIf {
        System.getenv("GITHUB_ACTIONS") == "true" &&
            it.buildResult.failures.isNotEmpty()
    }
}

rootProject.name = ("io.github.frankois944.kmpSwiftCodeBundling")

include(":plugin")

// One project per Kotlin version the compiler plugin is built for, named after the jar it produces.
// `:plugin` embeds all of their jars in its own and resolves none of them from a repository; they
// are published to Maven Central as well, for build tools that take a compiler plugin by
// coordinates instead of a Gradle plugin.
//
// The sources are shared and belong to no single Kotlin version, so they stay in a neutral
// directory; the project that compiles the newest version simply points at it.
include(":compiler-plugin-kotlin-2.2")
include(":compiler-plugin-kotlin-2.3")
include(":compiler-plugin-kotlin-2.4")
include(":compiler-plugin-kotlin-2.5")

project(":compiler-plugin-kotlin-2.5").projectDir = file("compiler-plugin")
