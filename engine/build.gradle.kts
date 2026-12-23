// The render and audio engine shared by preview and export: MediaCodec decoding into a GLES 3 compositor
// (layers, transitions, effects, LUTs, keys, masks, blend modes, text and captions), an audio mixer with the
// native DSP chain, and the H.264/HEVC + AAC exporter.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.videotbd.engine"
    compileSdk = 37

    defaultConfig {
        minSdk = 29
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":core"))
    api(project(":native"))
    // Cutout masks and stabilization tracks the compositor applies; also re-exported to the app.
    api(project(":vision"))
    // Sonic: pitch-preserving time stretch for speed changes.
    implementation(libs.media3.common)
    implementation(libs.coroutines.android)
    implementation(libs.core.ktx)
    implementation(libs.exifinterface)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext)
    androidTestImplementation(libs.junit)
}
