import java.util.zip.ZipFile

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.omniflow.todo"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.omniflow.todo"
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

kotlin {
    jvmToolchain(17)
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
}

// Optional pre-populated Robolectric SDK cache for isolated, offline builds.
tasks.withType<Test>().configureEach {
    maxHeapSize = "1G"
    maxParallelForks = 1
    providers.gradleProperty("todoRobolectricSdkDir").orNull?.let { cache ->
        systemProperty("robolectric.offline", "true")
        systemProperty("robolectric.dependency.dir", file(cache).absolutePath)
    }
}

// The candidate is deliberately closed over this one application. Check resolved modules and
// the final DEX contents so transitive app implementations cannot be mistaken for shared tools.
tasks.register("verifyTodoDebug") {
    group = "verification"
    description = "Test, lint and verify the standalone Todo debug APK."
    dependsOn("assembleDebug", "testDebugUnitTest", "lintDebug")
    val debugApk = layout.buildDirectory.file("outputs/apk/debug/app-debug.apk")
    val runtime = configurations.named("debugRuntimeClasspath")
    doLast {
        val allowed = setOf("org.jetbrains.kotlin:kotlin-stdlib", "org.jetbrains:annotations")
        val actual = runtime.get().resolvedConfiguration.resolvedArtifacts.map {
            val id = it.moduleVersion.id
            "${id.group}:${id.name}"
        }.toSet()
        check(actual == allowed) { "Review standalone runtime dependencies: $actual" }
        ZipFile(debugApk.get().asFile).use { zip ->
            val appClasses = Regex("""Ldev/omniflow/([A-Za-z0-9_]+)/""")
            val owners = mutableSetOf<String>()
            var hasEntry = false
            zip.entries().asSequence().filter { it.name.endsWith(".dex") }.forEach { entry ->
                val dex = zip.getInputStream(entry).use { it.readBytes().toString(Charsets.ISO_8859_1) }
                owners.addAll(appClasses.findAll(dex).map { it.groupValues[1] })
                hasEntry = hasEntry || "Ldev/omniflow/todo/MainActivity;" in dex
                check("Lio/flutter/" !in dex) { "Unexpected Flutter runtime" }
            }
            check(hasEntry && owners == setOf("todo")) { "Unexpected OmniFlow owner set: $owners" }
        }
        println("Standalone Todo debug APK verified. Runtime dependencies: $actual")
    }
}
