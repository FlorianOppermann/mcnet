// Code, den Proxy- und Lobby-Plugin teilen (wird in beide Jars eingebettet).
plugins {
    `java-library`
    `java-test-fixtures` // LangCheck: Prüfung der Sprachdateien in den Tests von Proxy und Lobby
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

tasks.compileJava {
    options.release = 25
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
}
