plugins {
    id("polyphemus.android.library")
}

android {
    namespace = "com.polyphemus.speech"
}

dependencies {
    implementation(project(":core:common"))
    implementation(libs.sherpa.onnx) { artifact { type = "aar" } }

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.timber)

    testImplementation(libs.junit)
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:${libs.versions.coroutines.get()}")
}
