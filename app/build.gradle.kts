import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// The signing key lives outside this repository. Without it, release builds are unsigned.
val keyFolder = rootDir.resolve("../Luna-signing-key")
val signing = keyFolder.resolve("keystore.properties").takeIf { it.isFile }
    ?.let { file -> Properties().apply { file.inputStream().use(::load) } }

android {
    namespace = "app.luna.player"
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        applicationId = "app.luna.player"
        minSdk = 26
        targetSdk = 36
        versionCode = 16
        versionName = "2.0.0-beta.3"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") } // the last one is for emulators
    }

    if (signing != null) {
        signingConfigs.create("release") {
            storeFile = keyFolder.resolve(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("storePassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("release")
        }
    }

    packaging.jniLibs.useLegacyPackaging = true // a download of 6 MB less, for more space on the phone

    testOptions.unitTests.isIncludeAndroidResources = true
}

kotlin { jvmToolchain(21) }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("io.coil-kt.coil3:coil-compose:3.7.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.7.0")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.media3:media3-exoplayer:1.11.2")
    implementation("androidx.media3:media3-inspector:1.11.2")
    implementation("androidx.media3:media3-session:1.11.2")
    implementation("com.github.MetrolistGroup.innertubex:innertubex:9470423464f7ed4de400810feb8bb3a42f2b7303")
    implementation("io.ktor:ktor-client-okhttp:3.6.2")
    implementation("io.ktor:ktor-client-content-negotiation:3.6.2")
    implementation("io.ktor:ktor-serialization-kotlinx-json:3.6.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")

    implementation("com.google.ai.edge.litert:litert:1.4.2") // runs the two models in assets

    implementation("io.github.jaredmdobson:concentus:1.0.2") // decodes Opus where only beats are needed

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1") // Android's own database and files, for tests on a computer
}
