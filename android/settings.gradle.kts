pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google(); mavenCentral()
        maven("https://jitpack.io") { content { includeGroup("com.github.PhilJay") } }
        // The photo models' Android SDK (npm run setup:photo-intelligence): a private release kept out of git.
        maven(File(rootDir, "../.local/vendor/photo-intelligence-android/repository")) { content { includeGroup("com.photolife") } }
    }
}
rootProject.name = "Impo"
include(":client", ":app", ":voiceinput")
