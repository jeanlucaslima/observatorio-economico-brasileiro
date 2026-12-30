plugins {
    kotlin("jvm")
    `java-library`
}

dependencies {
    api(project(":ingestion"))

    testImplementation(testFixtures(project(":ingestion")))
}

tasks.test {
    useJUnitPlatform()
}
