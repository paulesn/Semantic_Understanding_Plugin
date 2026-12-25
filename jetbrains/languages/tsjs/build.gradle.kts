import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.intellij.platform.module")
}

kotlin {
    jvmToolchain(21)
    sourceSets.test { kotlin.srcDir(rootProject.file("test-support/kotlin")) }
}

repositories {
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    compileOnly(project(":core"))
    testImplementation(project(":core"))

    intellijPlatform {
        // The same JavaScript plugin ships in WebStorm, IntelliJ IDEA, PyCharm, and RustRover.
        create(IntelliJPlatformType.IntellijIdea, providers.gradleProperty("platformVersion").get())
        bundledPlugin("JavaScript")
        testFramework(TestFrameworkType.Platform)
    }

    testImplementation("junit:junit:4.13.2")
}

tasks {
    withType<JavaCompile> {
        sourceCompatibility = "21"
        targetCompatibility = "21"
    }

    test {
        useJUnit()
        inputs.dir(rootProject.file("../testdata/parity")).withPathSensitivity(PathSensitivity.RELATIVE)
        environment("PARITY_UPDATE", providers.environmentVariable("PARITY_UPDATE").getOrElse(""))
    }
}
