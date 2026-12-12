plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.omniflow.rss"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.omniflow.rss"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0-dev"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
}

kotlin { jvmToolchain(17) }

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}

tasks.withType<Test>().configureEach {
    maxHeapSize = "600m"
    maxParallelForks = 1
    providers.gradleProperty("rssRobolectricSdkDir").orNull?.let { sdk ->
        systemProperty("robolectric.offline", "true")
        systemProperty("robolectric.dependency.dir", file(sdk).absolutePath)
    }
}
