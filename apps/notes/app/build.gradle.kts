plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Whitelist only the repository's domain, codec and matcher. Never pull in the old host.
val policySources = tasks.register<Sync>("syncNotesPolicies") {
    from(rootProject.file("../../native/android/content")) {
        include("CoreTextPolicy.kt", "ContentContract.kt", "OpenNoteMarkdown.kt",
            "OpenNotePortableReader.kt", "OpenNotePrimaryChain.kt", "PrimaryNoteSearchPolicy.kt")
    }
    into(layout.buildDirectory.dir("generated/notesPolicies"))
}

android {
    namespace = "dev.omniflow.notes"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.omniflow.notes"
        minSdk = 24
        targetSdk = 36
        versionCode = 2
        versionName = "0.2.0-dev"
    }
    sourceSets.getByName("main").java.srcDir(layout.buildDirectory.dir("generated/notesPolicies"))
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions.unitTests.isIncludeAndroidResources = true
}
tasks.named("preBuild").configure { dependsOn(policySources) }
kotlin { jvmToolchain(17) }

tasks.withType<Test>().configureEach {
    maxHeapSize = "512m"
    jvmArgs("-XX:ActiveProcessorCount=2", "-XX:+UseSerialGC")
    maxParallelForks = 1
    // Robolectric's Android images are provided separately from Gradle dependencies.
    System.getenv("OFFLINE_ROBO_SDK")?.let { directory ->
        systemProperty("robolectric.offline", "true")
        systemProperty("robolectric.dependency.dir", directory)
    }
    systemProperty("robolectric.logging.enabled", "false")
    System.getenv("NOTES_TEST_RENDER_DIR")?.let { directory ->
        systemProperty("notes.renderDir",directory)
        System.getenv("NOTES_TEST_FONT")?.let { font -> systemProperty("notes.testFont",font) }
    }
    testLogging { events("passed", "skipped", "failed") }
}
dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
