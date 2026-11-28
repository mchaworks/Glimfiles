pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositories {
        google(); mavenCentral()
        maven { url = uri("https://jitpack.io"); content { includeGroup("com.github.QWEA0") } }
    }
}
rootProject.name = "Glimfiles"
include(":app")
