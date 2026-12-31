plugins {
    kotlin("jvm")
    `java-library`
}

dependencies {
    api(project(":ingestion"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")

    testImplementation(testFixtures(project(":ingestion")))
    testImplementation(project(":memory-store"))
}

tasks.test {
    useJUnitPlatform()
}
