pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "FX3PhotoStudio"

include(
    ":app",
    ":domain",
    ":camera-ptp",
    ":core-usb",
    ":camera-sony",
    ":camera-uvc",
    ":core-imaging",
    ":ai",
    ":data",
    ":ai-core",
    ":feature-background",
    ":backend",
)
