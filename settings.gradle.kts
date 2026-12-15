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

rootProject.name = "HeterodyneFM"
include(":app", ":ui-contract", ":ui-compose", ":ui-sandbox")
include(":sdr-bench")
project(":sdr-bench").projectDir = file("research-tools/sdr-bench")
include(":sdr-hu")
project(":sdr-hu").projectDir = file("research-tools/sdr-hu")
include(":motion-hu")
project(":motion-hu").projectDir = file("research-tools/motion-hu")
