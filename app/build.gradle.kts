import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// To sign releases with your own key, put its passwords in keystore.properties beside it. Git ignores both.
val signing = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "app.kompakt.cameraplus"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.kompakt.cameraplus"
        // Android 10 and later let an app see and delete its own photos and videos without asking for storage access.
        minSdk = 29
        targetSdk = 34
        // The Kompakt (and the test emulator) are 64-bit ARM; the text reader's code for other chips would triple the APK.
        ndk { abiFilters += listOf("arm64-v8a") }
        versionCode = 47
        versionName = "1.0.12"
        // The Kompakt's own nine languages, and only those (libraries bring dozens more).
        resourceConfigurations += listOf("en", "pl", "de", "fr", "es", "it", "pt", "nl", "cs")
    }

    signingConfigs {
        create("release") {
            storeFile = rootProject.file("kameraplus.keystore")
            storePassword = signing.getProperty("storePassword")
            // The key's name inside the file, from when the app was called Camera Plus; it stays, like the app ID,
            // so updates keep installing.
            keyAlias = "cameraplus"
            keyPassword = signing.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            // R8 takes the app's code to a fraction of its size, and Compose relies on its inlining for speed.
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName(if (signing.isEmpty) "debug" else "release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
        // MMD builds on Material 3 APIs marked experimental.
        freeCompilerArgs += listOf("-opt-in=androidx.compose.material3.ExperimentalMaterial3Api")
    }
    buildFeatures { compose = true; buildConfig = true }
    testOptions { unitTests.isReturnDefaultValues = true; unitTests.isIncludeAndroidResources = true }
    packaging { resources { excludes += listOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/9/OSGI-INF/MANIFEST.MF") } }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    // Smooth stabilization: GL images straight from the camera's buffers.
    implementation("androidx.graphics:graphics-core:1.0.2")

    // Mudita Mindful Design: E Ink components, Lato, black and white.
    implementation("com.mudita:MMD:1.0.2")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    implementation("androidx.camera:camera-camera2:1.4.0")
    implementation("androidx.camera:camera-lifecycle:1.4.0")
    implementation("androidx.camera:camera-view:1.4.0")
    implementation("androidx.camera:camera-video:1.4.0")
    // Reading QR codes on the phone itself (no Google services, nothing sent anywhere).
    implementation("com.google.zxing:core:3.5.3")
    // Reading text in photos, on the phone: the model ships inside the app and needs no Google services. Its usage
    // reports are cut off in the manifest, so nothing it reads leaves the phone.
    implementation("com.google.mlkit:text-recognition:16.0.1")
    // The same on-phone engine reads QR codes in saved photos, where codes are often small, soft or at an angle.
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")

    testImplementation("junit:junit:4.13.2")
    // Rendering the screens at the Kompakt's size in tests (nothing here ships in the app).
    testImplementation("org.robolectric:robolectric:4.13")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
