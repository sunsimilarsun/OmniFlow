plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.omniflow.ai"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.omniflow.ai"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0-dev"
    }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxHeapSize = "640m"
            it.maxParallelForks = 1
            it.jvmArgs("-XX:ActiveProcessorCount=2")
            // An optional local Robolectric SDK cache makes tests independent of a network.
            providers.environmentVariable("ROBOLECTRIC_SDK_DIR").orNull?.let { dir ->
                it.systemProperty("robolectric.offline", "true")
                it.systemProperty("robolectric.dependency.dir", dir)
            }
            providers.environmentVariable("AI_TEST_SNAPSHOTS").orNull?.let { dir ->
                it.systemProperty("ai.test.snapshots", dir)
            }
        }
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
