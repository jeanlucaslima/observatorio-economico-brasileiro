plugins {
    kotlin("jvm")
    `java-library`
    `java-test-fixtures`
}

dependencies {
    api(project(":source-api"))

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")

    // Not a cycle: only this module's tests use the store, which uses only its main code and fixtures.
    testImplementation(project(":memory-store"))
    testImplementation(testFixtures(project(":source-api")))

    testFixturesApi(kotlin("test-junit5"))
    testFixturesApi("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
}

tasks.test {
    useJUnitPlatform()
}
