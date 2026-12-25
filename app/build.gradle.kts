plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "app.xtrmeplayer"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.xtrmeplayer"
        minSdk = 26
        targetSdk = 35
        // Every CI build gets its own number and the commit it was built from, so Settings shows which build is installed.
        val ciRun = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()
        val ciSha = System.getenv("GITHUB_SHA")?.take(7)
        // The code only ever goes up, whichever workflow built it (their run numbers are separate, and Android refuses to
        // install a lower one over a higher one): minutes since the start of 2025, above every code used before.
        versionCode = if (ciRun != null) ((System.currentTimeMillis() / 1000 - 1_735_689_600L) / 60).toInt() else 3
        versionName = if (ciRun != null && ciSha != null) "0.3.$ciRun ($ciSha)" else "0.3.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables.useSupportLibrary = true
    }
    signingConfigs {
        // A fixed, public debug key so every build (local or CI) is signed the same way and installs over the
        // previous one instead of failing with a signature conflict. Debug only; use a private key for a store release.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        // A private key for published builds, given by the environment and never stored in the project (see the README).
        System.getenv("XTRME_KEYSTORE")?.takeIf { it.isNotBlank() }?.let { path ->
            create("private") {
                storeFile = file(path)
                storePassword = System.getenv("XTRME_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("XTRME_KEY_ALIAS")
                keyPassword = System.getenv("XTRME_KEY_PASSWORD") ?: System.getenv("XTRME_KEYSTORE_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            // Without a private key: the same public key as before, so it still installs over earlier builds. Either way,
            // unlike a debug build, a computer connected to the TV cannot read the saved login out of it.
            signingConfig = signingConfigs.findByName("private") ?: signingConfigs.getByName("debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { viewBinding = true }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        // Robolectric downloads its Android images itself; from the same place as everything else (see settings.gradle.kts).
        unitTests.all { it.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2") }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.10.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("androidx.tvprovider:tvprovider:1.0.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha07")
    implementation("com.google.android.material:material:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")
    implementation("io.coil-kt:coil:2.7.0")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("xmlpull:xmlpull:1.1.3.1")
    testImplementation("xpp3:xpp3:1.1.4c")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
}
