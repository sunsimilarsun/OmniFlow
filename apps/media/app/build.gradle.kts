plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val nativeSources = rootProject.file("native-sources.txt").readLines()
    .map(String::trim).filter { it.isNotEmpty() && !it.startsWith("#") }
val canonicalNative = rootProject.file("../../native/android")
val stageMediaSources by tasks.registering(Sync::class) {
    from(canonicalNative) { include(nativeSources) }
    into(layout.buildDirectory.dir("generated/media-native"))
    doFirst {
        nativeSources.forEach { check(canonicalNative.resolve(it).isFile) { "Missing Media source: $it" } }
    }
}
val pureTests = listOf(
    "MediaHlsHeaderIndexTest.kt", "MediaHlsScopeTest.kt",
    "MediaPendingSaveGuardTest.kt", "MediaRangeOverlapLedgerTest.kt",
    "MediaRecentItemsTest.kt", "MediaSavedCandidateMatchTest.kt",
    "MediaStoragePolicyTest.kt", "PlaybackUiContractTest.kt", "PlaybackUiContractChecks.kt",
    "MediaLocalSourcePolicyTest.kt", "MediaResourceIdentityTest.kt",
    "MediaNetworkPolicyTest.kt",
    "MediaRepresentationPolicyTest.kt", "MediaCacheIntegrationScenario.kt",
    "MediaAdaptiveCacheScenario.kt", "MediaMp4ExtractorScenario.kt"
)
val stageMediaTests by tasks.registering(Sync::class) {
    from(canonicalNative.resolve("test")) { include(pureTests) }
    into(layout.buildDirectory.dir("generated/media-tests"))
}
val stageDeviceScenario by tasks.registering(Sync::class) {
    from(canonicalNative.resolve("test")) { include("MediaCacheIntegrationScenario.kt") }
    into(layout.buildDirectory.dir("generated/media-device-tests"))
}

android {
    namespace = "dev.omniflow.media"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.omniflow.media"
        minSdk = 24
        targetSdk = 36
        versionCode = 13
        versionName = "0.5.3-dev"
        ndk { abiFilters += "arm64-v8a" }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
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
            matchingFallbacks += listOf("release")
        }
    }
    sourceSets {
        getByName("main").java.srcDir(layout.buildDirectory.dir("generated/media-native"))
        getByName("test").java.srcDir(layout.buildDirectory.dir("generated/media-tests"))
        getByName("androidTest").java.srcDir(layout.buildDirectory.dir("generated/media-device-tests"))
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isReturnDefaultValues = false
        unitTests.isIncludeAndroidResources = true
        unitTests.all { test ->
            providers.gradleProperty("mediaFixtureBaseUrl").orNull?.let {
                test.systemProperty("omniflow.media.fixtureUrl", it)
            }
        }
    }
    packaging { jniLibs.useLegacyPackaging = false }
}
kotlin { jvmToolchain(17) }
tasks.configureEach {
    if (name == "preBuild" || (name.startsWith("compile") && name.endsWith("Kotlin")) ||
        name.contains("lint", ignoreCase = true)) {
        dependsOn(stageMediaSources)
        if (name.contains("UnitTest")) dependsOn(stageMediaTests)
        if (name.contains("AndroidTest")) dependsOn(stageDeviceScenario)
    }
}
dependencies {
    val media3 = "1.9.4" // Existing repository engine version; no toolchain upgrade.
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-exoplayer-dash:$media3")
    implementation("androidx.media3:media3-session:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.media3:media3-datasource:$media3")
    implementation("androidx.media3:media3-datasource-okhttp:$media3")
    implementation("androidx.media3:media3-database:$media3")
    implementation("androidx.media3:media3-transformer:$media3")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    // JVM integration tests use Android 15 shadows; no device or APK claim.
    testImplementation("org.robolectric:robolectric:4.14.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
