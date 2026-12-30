plugins {
    kotlin("jvm")
    id("com.airbnb.viaduct.application-gradle-plugin")
    application
}

val viaductVersion: String by project

// Runs the whole system, in processes of its own, against PostgreSQL. Not part of `build`: see `fullTest`.
val integrationTest: SourceSet by sourceSets.creating {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}
configurations["integrationTestImplementation"].extendsFrom(configurations.implementation.get())
configurations["integrationTestRuntimeOnly"].extendsFrom(configurations.runtimeOnly.get())

dependencies {
    implementation(project(":knowledge"))
    implementation(project(":memory-store"))
    implementation(project(":connectors"))
    implementation(project(":artifact-store"))
    implementation(project(":postgres-store"))

    implementation("com.airbnb.viaduct:api:$viaductVersion")
    implementation("com.airbnb.viaduct:runtime:$viaductVersion")

    // Viaduct does not bundle these two; the application must supply them.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
    runtimeOnly("org.jetbrains.kotlin:kotlin-reflect:2.3.21")

    implementation("com.fasterxml.jackson.core:jackson-databind:2.17.3")
    runtimeOnly("org.slf4j:slf4j-nop:2.0.16")

    testImplementation(kotlin("test"))
    "integrationTestImplementation"(kotlin("test-junit5"))
    "integrationTestImplementation"(testFixtures(project(":postgres-store")))
}

tasks.test {
    useJUnitPlatform()
}

tasks.register<Test>("integrationTest") {
    description = "Runs the whole system against PostgreSQL, killing it on the way."
    group = "verification"
    testClassesDirs = integrationTest.output.classesDirs
    classpath = integrationTest.runtimeClasspath
    useJUnitPlatform()
    outputs.upToDateWhen { false }
}

tasks.register("fullTest") {
    description = "Builds and tests everything, including the tests that need PostgreSQL."
    group = "verification"
    dependsOn(subprojects.filter { it.buildFile.exists() }.map { "${it.path}:build" }, "build", "integrationTest", ":postgres-store:integrationTest")
}

application {
    mainClass.set("observatorio.MainKt")
}
