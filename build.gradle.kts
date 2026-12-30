plugins {
    kotlin("jvm")
    id("com.airbnb.viaduct.application-gradle-plugin")
    application
}

val viaductVersion: String by project

dependencies {
    implementation(project(":knowledge"))
    implementation(project(":memory-store"))

    implementation("com.airbnb.viaduct:api:$viaductVersion")
    implementation("com.airbnb.viaduct:runtime:$viaductVersion")

    // Viaduct does not bundle these two; the application must supply them.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
    runtimeOnly("org.jetbrains.kotlin:kotlin-reflect:2.3.21")

    implementation("com.fasterxml.jackson.core:jackson-databind:2.17.3")
    runtimeOnly("org.slf4j:slf4j-nop:2.0.16")

    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}

tasks.register("fullTest") {
    description = "Builds and tests everything, including the tests that need PostgreSQL."
    group = "verification"
    dependsOn(subprojects.filter { it.buildFile.exists() }.map { "${it.path}:build" }, "build", ":postgres-store:integrationTest")
}

application {
    mainClass.set("observatorio.MainKt")
}
