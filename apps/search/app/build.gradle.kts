plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.omniflow.search"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.omniflow.search"
        minSdk = 24
        targetSdk = 36
        versionCode = 32
        versionName = "0.26.13-dev"
    }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
        // Locally installable optimized candidate. NOT a production-signed release.
        // Supply the SAME local debug keystore used by the installed preview.
        create("benchmark") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            matchingFallbacks += listOf("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
}

// Optional local SDK cache; normal test runs use Robolectric's standard resolver.
tasks.withType<Test>().configureEach {
    maxHeapSize = "1G"
    maxParallelForks = 1
    providers.gradleProperty("searchRobolectricSdkDir").orNull?.let { cache ->
        systemProperty("robolectric.offline", "true")
        systemProperty("robolectric.dependency.dir", file(cache).absolutePath)
    }
}
