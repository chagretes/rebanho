plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin { jvmToolchain(17) }

dependencies {
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    api("com.github.mwiede:jsch:0.2.21")
    api("org.bouncycastle:bcprov-jdk18on:1.79")
    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}

tasks.test {
    useJUnitPlatform()
    // Integration tests talk to the local `hc connect`; skip them with -PnoHc.
    systemProperty("hc.integration", if (project.hasProperty("noHc")) "false" else "true")
    testLogging { events("passed", "failed", "skipped"); showStandardStreams = true }
}
