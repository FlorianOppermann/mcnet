// Velocity-Plugin: das "Gehirn" von mcnet (Server-Verwaltung, Befehle, Dashboard, Live-Karte …).
plugins {
    java
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

/** Wird ins Plugin-Jar eingebettet (kein Shadow-Plugin nötig – common hat keine Abhängigkeiten). */
val bundled: Configuration = configurations.create("bundled")

/** Mitgelieferte Server-Plugins (admin, economy): landen als bundled/mcnet-*.jar im Velocity-Jar. */
val serverPlugins: Configuration = configurations.create("serverPlugins") {
    isTransitive = false
}

/** Zugriff auf zipTree ohne Skript-Referenz (Configuration Cache). */
interface Archives {
    @get:Inject
    val operations: ArchiveOperations
}

dependencies {
    implementation(project(":common"))
    bundled(project(":common"))
    serverPlugins(project(":admin"))
    serverPlugins(project(":economy"))
    compileOnly(libs.velocity.api)
    annotationProcessor(libs.velocity.api) // erzeugt velocity-plugin.json aus @Plugin

    testImplementation(libs.velocity.api)
    testImplementation(testFixtures(project(":common")))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

// Version aus gradle.properties als Konstante für @Plugin(version = …)
val generateBuildConstants = tasks.register("generateBuildConstants") {
    val outputDir = layout.buildDirectory.dir("generated/sources/buildConstants/java/main")
    val version = project.version.toString()
    inputs.property("version", version)
    outputs.dir(outputDir)
    doLast {
        val file = outputDir.get().file("de/oppermann/mcnet/BuildConstants.java").asFile
        file.parentFile.mkdirs()
        file.writeText(
            """
            |package de.oppermann.mcnet;
            |
            |/** Vom Build erzeugt – nicht von Hand ändern. */
            |public final class BuildConstants {
            |  public static final String VERSION = "$version";
            |
            |  private BuildConstants() {
            |  }
            |}
            |""".trimMargin()
        )
    }
}

sourceSets.main {
    java.srcDir(generateBuildConstants)
}

tasks.processResources {
    from(serverPlugins) {
        into("bundled")
    }
}

tasks.compileJava {
    options.release = 25
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Xlint:-processing", "-Werror"))
}

tasks.compileTestJava {
    options.release = 25
    options.encoding = "UTF-8"
}

tasks.jar {
    archiveFileName = "mcnet-velocity.jar"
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
    maxHeapSize = "1g"
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// Entwickler-Demo: Dashboard mit Beispieldaten auf http://localhost:8099 (./gradlew :proxy:dashboardDemo)
tasks.register<JavaExec>("dashboardDemo") {
    group = "application"
    description = "Startet das Dashboard mit Beispieldaten (Port 8099, öffentliche Seiten auf 8100)."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "de.oppermann.mcnet.demo.DashboardDemo"
    args("8099")
}
