plugins {
    id("polyphemus.android.library")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.polyphemus.agent"
    buildFeatures {
        aidl = true
    }
    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
    }
}

dependencies {
    implementation(project(":core:common"))
    // The sandbox's uniffi bindings.
    implementation(project(":core:native"))
    implementation(project(":sync"))

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.timber)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:${libs.versions.coroutines.get()}")
}
