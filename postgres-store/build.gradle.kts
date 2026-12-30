plugins {
    kotlin("jvm")
    `java-library`
    `java-test-fixtures`
}

// Everything that needs a running PostgreSQL. Not part of `build` or `check`: see `fullTest`.
val integrationTest: SourceSet by sourceSets.creating

dependencies {
    api(project(":ingestion"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
    implementation("org.postgresql:postgresql:42.7.15")

    "integrationTestImplementation"(project(":postgres-store"))
    "integrationTestImplementation"(testFixtures(project(":ingestion")))
    "integrationTestImplementation"(testFixtures(project(":postgres-store")))
    "integrationTestImplementation"("org.postgresql:postgresql:42.7.15")
}

kotlin.target.compilations.getByName("integrationTest").associateWith(kotlin.target.compilations.getByName("main"))

tasks.register<Test>("integrationTest") {
    description = "Runs the storage tests against PostgreSQL."
    group = "verification"
    testClassesDirs = integrationTest.output.classesDirs
    classpath = integrationTest.runtimeClasspath
    useJUnitPlatform()
    // The database is not an input Gradle can see, so an earlier success proves nothing.
    outputs.upToDateWhen { false }
}
