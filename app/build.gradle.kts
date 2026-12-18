plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "ai.openclaw.companion"
    compileSdk = 35

    defaultConfig {
        applicationId = "ai.openclaw.companion"
        minSdk = 26
        targetSdk = 35
        // CI passes the release number (v0.0.41 -> name "0.0.41", code 41); local builds stay dev.
        versionCode = (findProperty("appVersionCode") as String?)?.toInt() ?: 1
        versionName = (findProperty("appVersionName") as String?) ?: "0.0.0-dev"

        // The agent's model runtime (llama.cpp, MIT), built from source by CMake.
        externalNativeBuild {
            cmake {
                arguments += listOf("-DCMAKE_BUILD_TYPE=Release", "-DANDROID_STL=c++_static")
                // Offline builds: -PllamaDir=/path/to/llama.cpp uses a local checkout.
                (findProperty("llamaDir") as String?)?.let { arguments += "-DCLAW_LLAMA_DIR=$it" }
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // standard: 64-bit ARM phones and x86_64 emulators, MIT (the agent's llama.cpp is MIT too).
    // parse: adds /parse (OmniParser V2 detector + OCR), 64-bit ARM, APK distributed under AGPL-3.0.
    flavorDimensions += "parser"
    productFlavors {
        create("standard") {
            dimension = "parser"
            ndk {
                abiFilters += listOf("arm64-v8a", "x86_64")
            }
        }
        create("parse") {
            dimension = "parser"
            versionNameSuffix = "-parse"
            ndk {
                // Emulator builds: ./gradlew assembleParseDebug -Pemulator
                abiFilters += if (project.hasProperty("emulator")) "x86_64" else "arm64-v8a"
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
        // BuildConfig.DEBUG shows debug-only tools, like the agent's export button.
        buildConfig = true
    }

    packaging {
        jniLibs {
            // Keep native libraries uncompressed and page aligned in the APK.
            useLegacyPackaging = false
        }
    }
}

dependencies {
    // Core
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    // Material
    implementation("com.google.android.material:material:1.12.0")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // HTTP Server (lightweight)
    implementation("org.nanohttpd:nanohttpd:2.3.1")

    // JSON serialization
    implementation("com.google.code.gson:gson:2.12.1")

    // Lifecycle
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")

    // Screen parsing: OmniParser V2 icon detector + OCR
    "parseImplementation"("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    "parseImplementation"("com.google.mlkit:text-recognition:16.0.1")

    testImplementation("junit:junit:4.13.2")
    // Run log tests use real SQLite on the JVM
    testImplementation("org.xerial:sqlite-jdbc:3.47.1.0")
}