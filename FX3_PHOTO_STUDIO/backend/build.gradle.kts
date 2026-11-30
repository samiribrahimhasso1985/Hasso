plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { jvmToolchain(21); compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

application {
    mainClass.set("com.fx3studio.backend.MainKt")
    applicationName = "fx3-ai-backend"
}

dependencies {
    implementation(project(":ai-core"))
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.test {
    // Live provider tests only run when real keys are exported (FX3_LIVE_TESTS=1 + FX3_*_API_KEY).
    environment("FX3_LIVE_TESTS", System.getenv("FX3_LIVE_TESTS") ?: "0")
}
