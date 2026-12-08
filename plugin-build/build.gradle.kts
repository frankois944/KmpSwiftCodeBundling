import dev.detekt.gradle.Detekt
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.tasks.testing.logging.TestLogEvent

plugins {
    alias(libs.plugins.kotlin) apply false
    alias(libs.plugins.pluginPublish) apply false
    alias(libs.plugins.mavenPublish) apply false
    alias(libs.plugins.detekt)
    alias(libs.plugins.ktlint)
}

allprojects {
    group = property("GROUP").toString()
    version = property("VERSION").toString()

    apply {
        plugin(
            rootProject.libs.plugins.detekt
                .get()
                .pluginId,
        )
        plugin(
            rootProject.libs.plugins.ktlint
                .get()
                .pluginId,
        )
    }

    ktlint {
        debug.set(false)
        verbose.set(true)
        android.set(false)
        outputToConsole.set(true)
        ignoreFailures.set(false)
        enableExperimentalRules.set(true)
        filter {
            exclude("**/generated/**")
            include("**/kotlin/**")
        }
    }

    detekt {
        // detekt 2.0 rejects the 1.x config format: run `./gradlew detektGenerateConfig`
        // to recreate config/detekt/detekt.yml. Until then detekt falls back to its defaults.
        config.setFrom(rootProject.files("../config/detekt/detekt.yml").filter { it.exists() })
    }

    // Gradle's default `SHORT` exception format prints an exception's name and the line it was
    // thrown at, and drops its message - which is where every one of these tests keeps its cause. A
    // TestKit test fails with an `UnexpectedBuildFailure` whose message holds the entire output of
    // the build it ran, `forwardOutput()` included: that output reaches the test JVM's stdout, which
    // Gradle captures rather than prints, so the message is the only copy on the console. A
    // `kotlinVersionTest` failure on CI left nothing behind but `UnexpectedBuildFailure at
    // KotlinVersionIntegrationTest.kt:63`, the cause having lived in the HTML report that died with
    // the runner.
    tasks.withType<Test>().configureEach {
        testLogging {
            events(TestLogEvent.FAILED)
            exceptionFormat = TestExceptionFormat.FULL
            showCauses = true
            showStackTraces = true
        }
    }
}

tasks.withType<Detekt>().configureEach {
    reports {
        html.required.set(true)
        html.outputLocation.set(file("build/reports/detekt.html"))
    }
}

tasks.register("clean", Delete::class.java) {
    delete(rootProject.layout.buildDirectory)
}

tasks.wrapper {
    distributionType = Wrapper.DistributionType.ALL
}
