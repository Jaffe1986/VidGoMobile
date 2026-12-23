// Vision and voice AI: background removal (person segmentation), auto-reframe (subject tracking),
// stabilization (camera path smoothing) and text-to-speech. Depends on core only, so the engine can read
// the masks and stabilization tracks it produces.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.videotbd.vision"
    compileSdk = 37

    defaultConfig {
        minSdk = 29
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        // MediaPipe, OpenCV and sherpa-onnx are reached through JNI and reflection: keep them in minified apps.
        consumerProguardFiles("consumer-rules.pro")
    }

    androidResources {
        // The .tflite models are memory-mapped by MediaPipe.
        noCompress += "tflite"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        // OpenCV ships its own libc++_shared.so (the test APK only; the app module picks one too).
        jniLibs { pickFirsts += "**/libc++_shared.so" }
    }
}

dependencies {
    api(project(":core"))
    implementation(libs.coroutines.android)
    implementation(libs.core.ktx)

    // Segmentation, face and object detection (small models bundled in src/main/assets/vision; the big ones
    // are downloaded on first use, see ModelStore.kt).
    implementation(libs.mediapipe.tasks.vision)
    // Feature tracking and motion estimation for stabilization.
    implementation(libs.opencv.android)
    // Neural TTS: sherpa-onnx v1.13.8 (Apache-2.0), onnxruntime linked statically so it cannot clash with
    // another onnxruntime in the app. From https://github.com/k2-fsa/sherpa-onnx/releases/tag/v1.13.8
    // (the last 1.x: 2.x dropped the built-in espeak-ng phonemizer that Piper voices need).
    implementation(files("libs/sherpa-onnx-static-link-onnxruntime-1.13.8.aar"))
    // Unpacks the downloaded Piper voices (.tar.bz2).
    implementation(libs.commons.compress)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.coroutines.android)
}
