plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Compile exactly the production sender codec: the fixture does not define a second wire protocol.
val copySenderContract by tasks.registering(Sync::class) {
    from(rootProject.file("../../app/src/main/java/dev/omniflow/omniflow/BrowserMediaHandoffContract.kt"))
    into(layout.buildDirectory.dir("generated/contract/dev/omniflow/omniflow"))
}

android {
    namespace = "dev.omniflow.browser.testreceiver"
    compileSdk = 36
    defaultConfig {
        // Deliberately occupies the real target package for isolated device tests ONLY.
        applicationId = "dev.omniflow.media"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "0.0.1-test-receiver"
    }
    sourceSets.getByName("main").java.srcDir(layout.buildDirectory.dir("generated/contract"))
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { jvmToolchain(17) }
tasks.named("preBuild") { dependsOn(copySenderContract) }
