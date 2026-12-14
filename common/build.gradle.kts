// Code, den Proxy- und Lobby-Plugin teilen (wird in beide Jars eingebettet).
plugins {
    `java-library`
    `java-test-fixtures` // LangCheck: Prüfung der Sprachdateien in den Tests von Proxy und Lobby
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

tasks.compileJava {
    // Java 21: steckt auch in den Server-Plugins (admin, economy), die auf 1.21.x-Servern (Java 21) laufen
    options.release = 21
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
}

tasks.named<JavaCompile>("compileTestFixturesJava") {
    options.release = 21 // auch von den Tests der Server-Plugins (Java 21) genutzt
    options.encoding = "UTF-8"
}
