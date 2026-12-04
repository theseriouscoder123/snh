plugins {
    id("com.android.application")
    // The Flutter Gradle Plugin must be applied after the Android and Kotlin Gradle plugins.
    id("dev.flutter.flutter-gradle-plugin")
}

android {
    namespace = "dev.snh26.devicemesh"
    compileSdk = flutter.compileSdkVersion
    ndkVersion = flutter.ndkVersion

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        applicationId = "dev.snh26.devicemesh"
        minSdk = 26
        targetSdk = flutter.targetSdkVersion
        versionCode = flutter.versionCode
        versionName = flutter.versionName
    }

    buildTypes {
        release {
            // TODO: Add your own signing config for the release build.
            // Signing with the debug keys for now, so `flutter run --release` works.
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

flutter {
    source = "../.."
}

dependencies {
    implementation("dev.snh26:mesh-core") // substituted by the composite build (see settings.gradle.kts)
    implementation(libs.play.services.nearby)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play.services) // Task.await() for Nearby calls
    implementation(libs.androidx.core.ktx)
    // Use case E: on-device ML (bundled models, no download, works offline)
    implementation(libs.mlkit.image.labeling)
    implementation(libs.mlkit.text.recognition)
    // Feature #4: faces are found and blurred on the sending phone before a photo goes on the radio.
    implementation(libs.mlkit.face.detection)
    // Feature #2, live interpreter: on-device translation + offline speech recognition (models in assets/vosk-*).
    implementation(libs.mlkit.translate)
    implementation(libs.vosk.android)
    implementation(libs.jna) { artifact { type = "aar" } } // Android build of JNA (native libs), needed by Vosk
    // Sensing mesh (feature #6): remote camera. ProcessLifecycleOwner lets the engine use the camera while the app is open.
    implementation(libs.camerax.core)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.androidx.lifecycle.process)
}
