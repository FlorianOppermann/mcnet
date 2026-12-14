// mcnet – Gesamtbau. Ergebnis: build/dist/mcnet.zip (Installationspaket) plus die Plugin-Jars
// (Velocity, Lobby; admin und economy stecken zusätzlich im Velocity-Jar und werden per Paket verteilt).
//   ./gradlew build        kompilieren + alle Tests
//   ./gradlew dist         Installationspaket bauen

val writeVersion = tasks.register("writeVersion") {
    val versionFile = layout.buildDirectory.file("dist-version/VERSION")
    val version = project.version.toString()
    inputs.property("version", version)
    outputs.file(versionFile)
    doLast { versionFile.get().asFile.writeText("$version\n") }
}

tasks.register<Zip>("dist") {
    group = "distribution"
    description = "Baut das Installationspaket mcnet.zip (auf dem Server entpacken, ./install.sh <name>)."
    val proxyJar = project(":proxy").tasks.named<Jar>("jar")
    val lobbyJar = project(":lobby").tasks.named<Jar>("jar")

    archiveFileName = "mcnet.zip"
    destinationDirectory = layout.buildDirectory.dir("dist")

    into("mcnet") {
        from("deploy") {
            include("install.sh", "node-install.sh", "import-server.sh", "bedrock.sh", "mcnet")
            filePermissions { unix("rwxr-xr-x") }
        }
        from("deploy/docker-compose.yml")
        from("deploy/velocity/config") { into("velocity/config") }
        from(proxyJar) { into("velocity/plugins") }
        from(lobbyJar) { into("lobby") }
        from("README.md", "README.de.md", "LICENSE", "THIRD_PARTY_NOTICES.md")
        from(writeVersion)
    }
}

tasks.register("printVersion") {
    description = "Gibt die Projektversion aus (für die Release-Pipeline)."
    val version = project.version.toString()
    doLast { println(version) }
}
