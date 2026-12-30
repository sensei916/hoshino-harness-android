pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        exclusiveContent {
            forRepository {
                maven { name = "HoshinoPlatform"; url = uri(rootDir.resolve("vendor/platform")) }
            }
            filter { includeGroup("dev.hoshino.platform") }
        }
        google()
        mavenCentral()
    }
}
rootProject.name = "HoshinoHarness"
include(":app", ":core-bridge", ":benchmark-driver")
