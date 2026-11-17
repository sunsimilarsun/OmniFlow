plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "dev.omniflow.browser"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.omniflow.browser"
        minSdk = 24
        targetSdk = 36
        versionCode = 17
        versionName = "0.5.5-dev"
        ndk {
            // Preserve the ARM64 native-library contract; build_browser.ps1 checks the APK.
            // This Kotlin/WebView app currently packages no native libraries.
            //noinspection ChromeOsAbiSupport
            abiFilters += "arm64-v8a"
        }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures { buildConfig = true }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        create("benchmark") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            matchingFallbacks += "release"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
}
kotlin { jvmToolchain(17) }
dependencies {
    // Pinned 2026-11-09: 5.4.0 supports compileSdk 36; 5.5.x requires 37 in its AAR metadata.
    // https://repo.maven.apache.org/maven2/com/squareup/okhttp3/okhttp-android/5.5.1/okhttp-android-5.5.1.aar
    //noinspection NewerVersionAvailable
    implementation("com.squareup.okhttp3:okhttp:5.4.0")
    implementation("androidx.webkit:webkit:1.18.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20260814")
    // Pinned 2026-11-09 with the client: OkHttp Android 5.5.x requires compileSdk 37.
    // https://repo.maven.apache.org/maven2/com/squareup/okhttp3/okhttp-android/5.5.1/okhttp-android-5.5.1.aar
    //noinspection NewerVersionAvailable
    testImplementation("com.squareup.okhttp3:mockwebserver:5.4.0")
    testImplementation("org.robolectric:robolectric:4.17")
}

tasks.withType<Test>().configureEach {
    maxHeapSize = "1G"
    maxParallelForks = 1
    providers.gradleProperty("browserRobolectricSdkDir").orNull?.let { cache ->
        systemProperty("robolectric.offline", "true")
        systemProperty("robolectric.dependency.dir", file(cache).absolutePath)
    }
}
