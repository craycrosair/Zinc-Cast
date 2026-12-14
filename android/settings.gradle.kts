pluginManagement {
    repositories {
        // Repository content filters (Batch D5, supply-chain hardening): Google's Maven serves only
        // Google/AndroidX groups, and those groups are never taken from any other repository (a
        // look-alike artifact elsewhere can't be substituted). Group list from the resolved cache.
        google {
            content {
                includeGroupByRegex("androidx\\..*")
                includeGroupByRegex("com\\.android(\\..*)?")
                includeGroupByRegex("com\\.google\\.android\\..*")
                includeGroupByRegex("com\\.google\\.firebase(\\..*)?")
                includeGroupByRegex("com\\.google\\.testing\\.platform(\\..*)?")
            }
        }
        mavenCentral {
            content {
                excludeGroupByRegex("androidx\\..*")
                excludeGroupByRegex("com\\.android(\\..*)?")
                excludeGroupByRegex("com\\.google\\.android\\..*")
                excludeGroupByRegex("com\\.google\\.firebase(\\..*)?")
                excludeGroupByRegex("com\\.google\\.testing\\.platform(\\..*)?")
            }
        }
        gradlePluginPortal {
            content {
                excludeGroupByRegex("androidx\\..*")
                excludeGroupByRegex("com\\.android(\\..*)?")
                excludeGroupByRegex("com\\.google\\.android\\..*")
                excludeGroupByRegex("com\\.google\\.firebase(\\..*)?")
                excludeGroupByRegex("com\\.google\\.testing\\.platform(\\..*)?")
            }
        }
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // Repository content filters (Batch D5, supply-chain hardening): Google's Maven serves only
        // Google/AndroidX groups, and those groups are never taken from any other repository (a
        // look-alike artifact elsewhere can't be substituted). Group list from the resolved cache.
        google {
            content {
                includeGroupByRegex("androidx\\..*")
                includeGroupByRegex("com\\.android(\\..*)?")
                includeGroupByRegex("com\\.google\\.android\\..*")
                includeGroupByRegex("com\\.google\\.firebase(\\..*)?")
                includeGroupByRegex("com\\.google\\.testing\\.platform(\\..*)?")
            }
        }
        mavenCentral {
            content {
                excludeGroupByRegex("androidx\\..*")
                excludeGroupByRegex("com\\.android(\\..*)?")
                excludeGroupByRegex("com\\.google\\.android\\..*")
                excludeGroupByRegex("com\\.google\\.firebase(\\..*)?")
                excludeGroupByRegex("com\\.google\\.testing\\.platform(\\..*)?")
            }
        }
        // Kotlin component of rustls-platform-verifier (Android system trust store for Rust
        // TLS), published by the rustls project on its official GitHub-hosted Maven archive
        // (URL from the crate README). Restricted to that one group, so no other dependency
        // can be resolved from it.
        exclusiveContent {
            forRepository {
                maven {
                    url = uri("https://github.com/rustls/rustls-platform-verifier/raw/maven-archive/android-release-support/maven/")
                }
            }
            filter { includeGroup("org.rustls") }
        }
    }
}

rootProject.name = "zinc-cast"
include(":app")
