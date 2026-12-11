pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }
dependencyResolutionManagement { repositories { mavenCentral() } }
rootProject.name = "ktor-io-slice"
include(":ktor-io", ":ktor-test-dispatcher", ":app")
