plugins {
    kotlin("jvm")
    `java-library`
    id("com.google.devtools.ksp")
    id("com.airbnb.viaduct.module-gradle-plugin")
}

val viaductVersion: String by project

// No storage dependency: this tenant reads series through the graph.
dependencies {
    api("com.airbnb.viaduct:api:$viaductVersion")
    implementation("com.airbnb.viaduct:runtime:$viaductVersion")

    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
