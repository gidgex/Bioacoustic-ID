plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.bioarchive.birdid"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.bioarchive.birdid"
        minSdk = 26 // adaptive-icon-only resources; bump avoids needing PNG fallbacks
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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
        compose = true
        viewBinding = false
    }
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }

    // The BirdNET model is ~50 MB; keep it uncompressed in the APK so we can
    // memory-map it without inflating into RAM.
    androidResources {
        noCompress.addAll(listOf("tflite", "bin"))
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.06.00")
    implementation(composeBom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.9.0")
    // Pinned at 2.7.0 deliberately: lifecycle 2.8.0 introduced its own
    // `androidx.lifecycle.compose.LocalLifecycleOwner` CompositionLocal that
    // is only auto-installed by compose-ui 1.7.x (compose-bom 2024.09.00+).
    // With our Compose 1.6.x BOM, `collectAsStateWithLifecycle` would crash
    // on first composition with "CompositionLocal LocalLifecycleOwner not
    // present". 2.7.0 uses the platform LocalLifecycleOwner that Compose
    // 1.6.x already provides.
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.7.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.7.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.navigation:navigation-compose:2.7.7")

    // LiteRT (the renamed/continued TensorFlow Lite) for on-device inference.
    // The legacy `org.tensorflow:tensorflow-lite` artifact ships native libraries
    // whose LOAD segments are not aligned to 16 KB boundaries, which fails the
    // Play Store 16 KB page size requirement (enforced from 2025-11-01 for apps
    // targeting Android 15+). LiteRT ships 16 KB-aligned .so files and keeps the
    // `org.tensorflow.lite.Interpreter` API, so no source changes are needed.
    implementation("com.google.ai.edge.litert:litert:1.0.1")

    // Kotlin coroutines for the mic + inference pipeline.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.0")

    // JSON parsing for the species database (Android's built-in org.json).

    debugImplementation("androidx.compose.ui:ui-tooling")
}
