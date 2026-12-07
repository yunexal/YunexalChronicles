rootProject.name = "YunexalChronicles"

pluginManagement {
    repositories {
        gradlePluginPortal()
        maven("https://repo.papermc.io/repository/maven-public/")
    }
}

include(
    "chronicles-protocol",
    "chronicles-velocity",
    "chronicles-hub-agent",
    "chronicles-server"
)
