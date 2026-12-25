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
        // Deliberately free of C++ PSI: CLion's default (Nova) engine parses in an out-of-process backend and
        // exposes no C++ PSI, so this module scans source text and works with either engine (and in other IDEs).
        create(
            providers.gradleProperty("platformType").get(),
            providers.gradleProperty("platformVersion").get(),
        )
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
