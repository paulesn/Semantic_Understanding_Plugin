import org.gradle.api.tasks.testing.logging.TestExceptionFormat

plugins {
    kotlin("jvm") version "2.3.21"
    `java-library`
}

// Libraries shared by all modules.
dependencies {
    implementation(project(":core"))
    testImplementation("junit:junit:4.13.2") // JUnit 4 only
}

val generateSources by tasks.registering(Copy::class) {
    from("templates")
    into(layout.buildDirectory.dir("generated"))
}

tasks.withType<Test>().configureEach {
    useJUnit()
    testLogging {
        exceptionFormat = TestExceptionFormat.FULL
        showStackTraces = true
    }
}

listOf("alpha", "beta").forEach { name ->
    tasks.register("print-$name") {
        doLast { println(name) }
    }
}

fun version(suffix: String): String {
    return "1.0-$suffix"
}
