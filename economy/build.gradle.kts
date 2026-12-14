// Paper-Plugin für einzelne Spiel-Server: Geld (/money, /pay, /eco, /baltop) mit Vault-Anbindung.
// Nachfolger von SimpleEconomy (Famoushistory & PixHD); per Paket "economy" pro Server einschaltbar.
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
    compileOnly(libs.paper.api.compat)

    testImplementation(libs.paper.api.compat)
    testImplementation(testFixtures(project(":common")))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.compileJava {
    options.release = 21 // läuft auf Paper 1.21.x (Java 21) und 26.x (Java 25)
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Xlint:-processing", "-Werror"))
}

tasks.compileTestJava {
    options.release = 21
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
    archiveFileName = "mcnet-economy.jar"
    val archives = project.objects.newInstance<Archives>().operations
    from(bundled.elements.map { files -> files.map { archives.zipTree(it.asFile) } }) {
        exclude("META-INF/MANIFEST.MF")
    }
}

tasks.test {
    useJUnitPlatform()
    forkEvery = 1
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
