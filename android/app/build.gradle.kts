import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Release signing: keystore.properties (local) or env vars (CI). Falls back to the debug key so the
// release APK is always installable.
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun signingValue(key: String, env: String): String? = keystoreProps.getProperty(key) ?: System.getenv(env)

android {
    namespace = "com.aimusicmaster.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.aimusicmaster.app"
        minSdk = 29 // Android 10
        targetSdk = 35
        versionCode = (System.getenv("VERSION_CODE") ?: "1").toInt()
        versionName = "1.0.0"
        // Only the PUBLIC address of your backend goes into the APK. No API keys, ever.
        buildConfigField("String", "DEFAULT_SERVER_URL",
            "\"${System.getenv("DEFAULT_SERVER_URL") ?: "http://10.0.2.2:8000"}\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Two editions from one code base:
    //  * online  – server mode or Claude/ElevenLabs keys (AI sung vocals)
    //  * offline – everything runs on the phone: local lyricist, optional local AI model, local music engine
    flavorDimensions += "edition"
    productFlavors {
        create("online") {
            dimension = "edition"
            buildConfigField("Boolean", "OFFLINE", "false")
        }
        create("offline") {
            dimension = "edition"
            applicationIdSuffix = ".offline"
            versionNameSuffix = "-offline"
            buildConfigField("Boolean", "OFFLINE", "true")
        }
    }

    signingConfigs {
        create("release") {
            val storePath = signingValue("storeFile", "RELEASE_STORE_FILE")
            if (storePath != null && file(storePath).exists()) {
                storeFile = file(storePath)
                storePassword = signingValue("storePassword", "RELEASE_STORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "RELEASE_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "RELEASE_KEY_PASSWORD")
            } else {
                initWith(getByName("debug"))
            }
        }
    }

    buildTypes {
        release {
            // phones are arm64; x86_64 is only kept in debug builds for the emulator tests
            ndk { abiFilters += "arm64-v8a" }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            // CI emulator tests: only package the emulator's ABI (keeps the 1.1 GB model in one copy)
            System.getenv("DEBUG_ABI")?.let { abi -> ndk { abiFilters += abi } }
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        jniLibs {
            // Native libs are extracted at install: llama.cpp loads its CPU backend variants from that folder and
            // the offline edition's AI model (lib/<abi>/libaimm_model.so, a GGUF file) is memory-mapped from there.
            useLegacyPackaging = true
            keepDebugSymbols += "**/libaimm_model.so"
            // remix studio data files shipped as "libraries" (extracted at install, read in place): not ELF, never strip
            keepDebugSymbols += listOf("**/libaimm_demucs.so", "**/libaimm_notes.so", "**/libaimm_sounds.so")
        }
    }
    // the remix studio's device test imports a real 20 s song (tools/remix/testdata)
    sourceSets["androidTestOnline"].assets.srcDir("../../tools/remix/testdata")

    testOptions {
        unitTests.all {
            it.maxHeapSize = "3g"
            // REMIX_MODELS / REMIX_MP3CODEC / REMIX_OUT come from the environment (tools/ci/fetch-remix-models.sh)
            it.testLogging { events("passed", "failed", "skipped"); showStandardStreams = true }
        }
    }
    lint {
        abortOnError = false
        textReport = true
        textOutput = file("stdout")
        checkReleaseBuilds = true
    }
}

// The phone's ONNX Runtime (Android AAR) cannot load on a desktop JVM: unit tests use the desktop one instead.
configurations.configureEach {
    if (name.endsWith("UnitTestRuntimeClasspath")) exclude(group = "com.microsoft.onnxruntime", module = "onnxruntime-android")
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.05.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.animation:animation")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-process:2.9.0")
    implementation("androidx.navigation:navigation-compose:2.9.0")
    implementation("androidx.datastore:datastore-preferences:1.1.7")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("androidx.media3:media3-exoplayer:1.6.1")
    implementation("androidx.media3:media3-session:1.6.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.6.1")
    implementation("com.google.guava:guava:33.4.8-android")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-guava:1.10.2")

    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.retrofit2:converter-kotlinx-serialization:2.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("io.coil-kt:coil-compose:2.7.0")

    "offlineImplementation"(project(":llm"))

    // remix studio: stem separation and note recognition networks run with ONNX Runtime on the phone's CPU
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    // the JVM tests run the very same networks with the desktop build of ONNX Runtime (same Java API)
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.22.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core-ktx:1.6.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
