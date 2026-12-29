plugins {
    kotlin("jvm")
    `java-library`
}

dependencies {
    api(project(":knowledge"))

    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
}

tasks.test {
    useJUnitPlatform()
}
