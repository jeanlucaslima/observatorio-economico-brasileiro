pluginManagement {
    val viaductVersion: String by settings
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
    plugins {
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

includeViaductApplication {
    project(":")
    modulePackagePrefix("observatorio")

    includeModule {
        project(":")
        modulePackageSuffix("smoke")
    }
}
