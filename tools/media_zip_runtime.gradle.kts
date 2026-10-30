// Append to the isolated Media feature build before :feature:exportZipRuntime.
// Kotlin/Flutter remain Core-owned; every other resolved dependency is private.
val mediaZipRuntime = configurations.getByName("releaseRuntimeClasspath").incoming.artifactView {
    componentFilter { id -> id is org.gradle.api.artifacts.component.ModuleComponentIdentifier &&
        id.group !in listOf("org.jetbrains.kotlin", "io.flutter") }
}
tasks.register<Copy>("exportZipRuntime") {
    from(mediaZipRuntime.files)
    into(layout.buildDirectory.dir("zip-runtime"))
    doLast {
        val rows = mediaZipRuntime.artifacts.artifacts.map { artifact ->
            val id = artifact.id.componentIdentifier as org.gradle.api.artifacts.component.ModuleComponentIdentifier
            mapOf("group" to id.group, "artifact" to id.module, "version" to id.version,
                "file" to artifact.file.name)
        }.distinct().sortedBy { it["file"] }
        layout.buildDirectory.file("zip-runtime/dependency-manifest.json").get().asFile.writeText(
            groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson(rows)))
    }
}
