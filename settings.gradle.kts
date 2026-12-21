pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google(); mavenCentral()
        // NewPipeExtractor (and its nanojson fork) are published by JitPack. Limit this repository
        // to those coordinates so unrelated dependencies cannot be fetched from there.
        maven {
            url = uri("https://jitpack.io")
            content {
                includeGroup("com.github.teamnewpipe")
                includeGroup("com.github.TeamNewPipe")
                includeGroup("com.github.MetrolistGroup")
                includeGroup("com.github.MetrolistGroup.innertubex")
                includeGroup("com.github.MetrolistGroup.quackjs")
            }
        }
    }
}
rootProject.name = "Wave"
include(":app")
