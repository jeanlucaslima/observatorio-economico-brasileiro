plugins {
    kotlin("jvm")
    `java-library`
    id("com.google.devtools.ksp")
    id("com.airbnb.viaduct.module-gradle-plugin")
}

val viaductVersion: String by project

dependencies {
    api("com.airbnb.viaduct:api:$viaductVersion")
    implementation("com.airbnb.viaduct:runtime:$viaductVersion")
    implementation(project(":knowledge"))
}
