import dev.detekt.gradle.Detekt

plugins {
    alias(libs.plugins.kotlin) apply false
    alias(libs.plugins.kotlinMultiplatform) apply false
    alias(libs.plugins.detekt)
    alias(libs.plugins.ktlint)
}

subprojects {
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
        config.setFrom(rootProject.files("config/detekt/detekt.yml").filter { it.exists() })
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

tasks.register("reformatAll") {
    description = "Reformat all the Kotlin Code"

    dependsOn("ktlintFormat")
    dependsOn(gradle.includedBuild("plugin-build").task(":plugin:ktlintFormat"))
    dependsOn(gradle.includedBuild("plugin-build").task(":compiler-plugin-kotlin-2.5:ktlintFormat"))
}

tasks.register("preMerge") {
    description = "Runs all the tests/verification tasks on both top level and included build."

    dependsOn(":example:check")
    dependsOn(gradle.includedBuild("plugin-build").task(":plugin:check"))
    dependsOn(gradle.includedBuild("plugin-build").task(":plugin:validatePlugins"))
    // The compiler plugin, once per Kotlin version it is built for: `:plugin:check` builds the four
    // jars - it embeds them - but runs none of the compiler plugin's own tests, which belong to the
    // newest variant, and those jars are published artifacts in their own right. One entry per
    // variant, as in `compilerPluginVariants`.
    listOf("2.2", "2.3", "2.4", "2.5").forEach { variant ->
        dependsOn(gradle.includedBuild("plugin-build").task(":compiler-plugin-kotlin-$variant:check"))
    }
}

tasks.wrapper {
    distributionType = Wrapper.DistributionType.ALL
}
