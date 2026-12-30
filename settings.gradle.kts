pluginManagement {
    val viaductVersion: String by settings
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
    plugins {
        kotlin("jvm") version "2.3.21"
        id("com.google.devtools.ksp") version "2.3.7"
        id("com.airbnb.viaduct.settings-gradle-plugin") version viaductVersion
        id("com.airbnb.viaduct.application-gradle-plugin") version viaductVersion
        id("com.airbnb.viaduct.module-gradle-plugin") version viaductVersion
    }
}

plugins {
    id("com.airbnb.viaduct.settings-gradle-plugin")
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

rootProject.name = "observatorio-economico-brasil"

// Plain Kotlin: no Viaduct, no database.
include(":knowledge")
include(":source-api")
include(":connectors")
include(":ingestion")

// Implementations of the storage interfaces.
include(":memory-store")
include(":artifact-store")
include(":postgres-store")

includeViaductApplication {
    project(":")
    modulePackagePrefix("observatorio")

    includeModule {
        project(":tenants:catalog")
        modulePackageSuffix("catalog")
    }
    includeModule {
        project(":tenants:economy")
        modulePackageSuffix("economy")
    }
}
