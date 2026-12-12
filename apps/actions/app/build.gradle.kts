plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.omniflow.actions"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.omniflow.actions"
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
    lint { abortOnError = true }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation("androidx.activity:activity:1.10.1") {
        // No profile installation receiver or automatic initializer in this local editor.
        exclude(group = "androidx.profileinstaller", module = "profileinstaller")
    }
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation("androidx.test:core:1.6.1")
}

tasks.withType<Test>().configureEach {
    // Robolectric's Android 16 framework runs on a Java 21 test worker.
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
    maxHeapSize = "768m"
    maxParallelForks = 1
    // Release extracted Android frameworks between suites on small build machines.
    forkEvery = 1
    providers.gradleProperty("actionsRobolectricSdkDir").orNull?.let { localSdk ->
        systemProperty("robolectric.offline", "true")
        systemProperty("robolectric.dependency.dir", file(localSdk).absolutePath)
    }
    providers.gradleProperty("actionsRenderDir").orNull?.let { folder ->
        systemProperty("actions.render.dir", file(folder).absolutePath)
    }
}
