plugins { `java-library`; kotlin("jvm"); kotlin("plugin.serialization") }
kotlin { jvmToolchain(17) }
dependencies {
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    api("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}
tasks.test {
    inputs.property("localFixtureUrl", providers.environmentVariable("IMPO_ANDROID_FIXTURE_URL").orElse(""))
    // The shared Message Store cases (contracts/message-store.md) are read at test time.
    inputs.file(rootProject.file("../contracts/fixtures/message-store.json"))
    inputs.file(rootProject.file("../contracts/outgoing-delivery.v1.json"))
    inputs.file(rootProject.file("../contracts/fixtures/generated-ui-dimensions.json"))
    testLogging { events("failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL } }
