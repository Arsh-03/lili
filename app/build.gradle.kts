plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.jarvis.core"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.jarvis.core"
        minSdk = 28
        targetSdk = 35
        versionCode = (project.findProperty("versionCode") as? String)?.toIntOrNull() ?: 1
        versionName = (project.findProperty("versionName") as? String) ?: "0.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Keep APK lean (arm64-v8a only) even when AARs ship extra ABIs.
        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        externalNativeBuild {
            cmake {
                cppFlags += listOf("-std=c++17", "-O3", "-fexceptions", "-frtti")
                arguments += listOf(
                    "-DCACTUS_TELEMETRY=0",
                    "-DANDROID_STL=c++_shared"
                )
            }
        }
    }

    val customDebugKeystore = (project.findProperty("debugKeystorePath") as? String)
        ?.takeIf { it.isNotBlank() && file(it).isFile }
        ?.let { file(it) }
    if (customDebugKeystore != null) {
        signingConfigs {
            getByName("debug") {
                storeFile = customDebugKeystore
                storePassword = (project.findProperty("debugKeystorePassword") as? String) ?: "android"
                keyAlias = (project.findProperty("debugKeyAlias") as? String) ?: "androiddebugkey"
                keyPassword = (project.findProperty("debugKeyPassword") as? String) ?: "android"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isDebuggable = true
            if (customDebugKeystore != null) {
                signingConfig = signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.all {
            it.testLogging {
                events("passed", "skipped", "failed")
                exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.security.crypto)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.kotlinx.coroutines.android)

    // Pick up local sherpa-onnx AAR/JAR when placed in app/libs/ (offline TTS/STT/VAD/speaker).
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.jar", "*.aar"))))

    // Offline on-device Deep Brain LLM runtime (Gemma 4 E2B .litertlm).
    // 0.19.1 adds the format 1.9.0 external TFLiteWeights loader required by current Gemma 4 E2B
    // while keeping Java 21 bytecode (major 65) + Kotlin 2.4.0 + zero permissions in AAR manifest.
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.19.1")

    // ZERO networking libraries allowed (no okhttp, retrofit, ktor).
    testImplementation(libs.junit)
}
