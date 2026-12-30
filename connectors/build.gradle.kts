plugins {
    kotlin("jvm")
    `java-library`
}

// Deliberately without `ingestion`: a connector cannot reach storage or the network.
dependencies {
    api(project(":source-api"))
    implementation("com.fasterxml.jackson.core:jackson-databind:2.17.3")

    testImplementation(testFixtures(project(":source-api")))
}

tasks.test {
    useJUnitPlatform()
}
