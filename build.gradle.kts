plugins {
    java
}

group = providers.gradleProperty("group").get()
version = providers.gradleProperty("version").get()

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

dependencies {
    compileOnly(libs.paper.api)

    testImplementation(libs.paper.api)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.gson)
    testRuntimeOnly(libs.junit.launcher)
}

java {
    toolchain { languageVersion = JavaLanguageVersion.of(25) }
}

tasks.jar {
    // Fixed base name so a download link in the README keeps working across versions.
    archiveBaseName = "Galewing"
}

tasks.test {
    useJUnitPlatform()
}
