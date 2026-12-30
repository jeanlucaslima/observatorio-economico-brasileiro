plugins {
    kotlin("jvm")
    `java-library`
    `java-test-fixtures`
}

dependencies {
    api(project(":knowledge"))

    testFixturesApi(kotlin("test-junit5"))
}

tasks.test {
    useJUnitPlatform()
}
