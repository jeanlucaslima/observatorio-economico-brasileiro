plugins {
    kotlin("jvm")
    `java-library`
}

dependencies {
    api(project(":ingestion"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
    implementation("org.postgresql:postgresql:42.7.15")

    testImplementation(testFixtures(project(":ingestion")))
}

tasks.test {
    useJUnitPlatform()
}
