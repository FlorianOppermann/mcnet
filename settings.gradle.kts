rootProject.name = "mcnet"

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        // PaperMC zuerst: Paper/Velocity gibt es nur dort (der Verbund spiegelt auch Maven Central)
        maven("https://repo.papermc.io/repository/maven-public/") {
            name = "papermc"
        }
        mavenCentral()
    }
}

include("common", "proxy", "lobby", "admin", "economy")
