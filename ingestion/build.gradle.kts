plugins {
    kotlin("jvm")
    `java-library`
    `java-test-fixtures`
}

dependencies {
    api(project(":source-api"))

    testFixturesApi(kotlin("test-junit5"))
    testFixturesApi("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
}

tasks.test {
    useJUnitPlatform()
}
