pluginManagement {
    includeBuild("build-logic")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    // Auto-provisions the JDK 21 toolchain.
    id("org.gradle.toolchains.foojay-resolver-convention") version "0.9.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // sherpa-onnx publishes its Android AAR on GitHub only; gradle/verification-metadata.xml pins it.
        exclusiveContent {
            forRepository {
                ivy("https://github.com/k2-fsa/sherpa-onnx/releases/download") {
                    patternLayout { artifact("v[revision]/[module]-[revision].[ext]") }
                    metadataSources { artifact() }
                }
            }
            filter { includeGroup("com.k2fsa") }
        }
    }
}

rootProject.name = "polyphemus-android"

include(":app")

include(
    ":feature:dashboard",
    ":feature:stats",
    ":feature:models",
    ":feature:meals",
    ":feature:insulin",
    ":feature:exercise",
    ":feature:security",
    ":feature:cgm",
    ":feature:settings",
    ":feature:logs",
    ":feature:game",
    ":feature:backup",
    ":feature:twin",
    ":feature:health",
    ":feature:analyze",
    ":feature:workspace",
)

include(":cgm", ":sensors", ":inference", ":calc", ":sync", ":link", ":alerts", ":analyze", ":fhe", ":agent", ":speech")

include(":data", ":core:design", ":core:native", ":core:model", ":core:common", ":core:ble", ":core:i18n")

include(":ui:graph", ":ui:game")
