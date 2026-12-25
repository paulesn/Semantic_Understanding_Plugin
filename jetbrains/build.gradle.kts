import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType

plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm") version "2.3.21"
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

val activeLanguages = providers.gradleProperty("includeLanguages")
    .get()
    .split(",")
    .map { it.trim() }
    .filter { it.isNotEmpty() }

allprojects {
    group = providers.gradleProperty("pluginGroup").get()
    version = providers.gradleProperty("pluginVersion").get()

    repositories {
        mavenCentral()
    }
}

kotlin {
    jvmToolchain(21)
}

repositories {
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        create(
            providers.gradleProperty("platformType").get(),
            providers.gradleProperty("platformVersion").get(),
        )

        pluginComposedModule(implementation(project(":core")))
        activeLanguages.forEach { lang ->
            pluginComposedModule(implementation(project(":languages:$lang")))
        }
    }
}

intellijPlatform {
    pluginConfiguration {
        id = providers.gradleProperty("pluginId")
        name = providers.gradleProperty("pluginName")
        version = providers.gradleProperty("pluginVersion")

        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
            // Open-ended, as JetBrains recommends: otherwise every new IDE version would refuse the plugin
            untilBuild = provider { null }
        }
    }
}

// `runIde` starts RustRover, which has no Java, Kotlin, or Python support. These start the IDEs that do; the first run
// of each downloads it.
intellijPlatformTesting {
    runIde {
        mapOf(
            "runIntelliJ" to IntelliJPlatformType.IntellijIdea,
            "runCLion" to IntelliJPlatformType.CLion,
            "runPyCharm" to IntelliJPlatformType.PyCharm,
            "runWebStorm" to IntelliJPlatformType.WebStorm,
        ).forEach { (taskName, ide) ->
            register(taskName) {
                type = ide
                version = providers.gradleProperty("platformVersion")
            }
        }
    }
}

tasks {
    withType<JavaCompile> {
        sourceCompatibility = "21"
        targetCompatibility = "21"
    }
}
