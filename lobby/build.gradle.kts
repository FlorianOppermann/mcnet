// Paper-Plugin für die Lobby: Server-Kompass, Menüs, NPCs, Portale, Parkour, Bestenlisten.
plugins {
    java
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

val bundled: Configuration = configurations.create("bundled")

/** Zugriff auf zipTree ohne Skript-Referenz (Configuration Cache). */
interface Archives {
    @get:Inject
    val operations: ArchiveOperations
}

dependencies {
    implementation(project(":common"))
    bundled(project(":common"))
    compileOnly(libs.paper.api)

    testImplementation(libs.paper.api)
    testImplementation(testFixtures(project(":common")))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.compileJava {
    options.release = 25 // Paper 26.x läuft auf Java 25
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Xlint:-processing", "-Werror"))
}

tasks.compileTestJava {
    options.release = 25
    options.encoding = "UTF-8"
}

tasks.processResources {
    val version = project.version.toString()
    inputs.property("version", version)
    filesMatching("plugin.yml") {
        expand("version" to version)
    }
}

tasks.jar {
    archiveFileName = "mcnet-lobby.jar"
    // common-Klassen mit ins Jar (ohne dessen Manifest)
    val archives = project.objects.newInstance<Archives>().operations
    from(bundled.elements.map { files -> files.map { archives.zipTree(it.asFile) } }) {
        exclude("META-INF/MANIFEST.MF")
    }
}

tasks.test {
    useJUnitPlatform()
    // Jede Testklasse in eigener JVM: die Velocity-/Bukkit-Attrappen halten statischen Zustand
    forkEvery = 1
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
