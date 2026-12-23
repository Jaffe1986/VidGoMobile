// The NDK module: whisper.cpp (captions, transcript), RNNoise + the desktop denoiser (Clean audio),
// the desktop loudness meter, a band-limited resampler, voice effects and beat detection.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.videotbd.nativelib"
    compileSdk = 37

    defaultConfig {
        minSdk = 29
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        externalNativeBuild {
            cmake {
                // Static C++ runtime: all our native code is one library, and OpenCV (vision) ships its own libc++_shared.
                arguments += listOf("-DANDROID_STL=c++_static")
                cppFlags += "-std=c++20"
            }
        }
    }

    buildTypes {
        // Speech recognition is far too slow unoptimised; debug builds use an optimised native build too.
        debug { externalNativeBuild { cmake { arguments += "-DCMAKE_BUILD_TYPE=Release" } } }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext)
    androidTestImplementation(libs.junit)
}
