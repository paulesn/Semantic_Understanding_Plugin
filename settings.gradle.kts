plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "semantic-understanding-plugin"

include(":core")

val activeLanguages = providers.gradleProperty("includeLanguages")
    .orElse("rust")
    .get()
    .split(",")
    .map { it.trim() }
    .filter { it.isNotEmpty() }

activeLanguages.forEach { lang ->
    include(":languages:$lang")
}
