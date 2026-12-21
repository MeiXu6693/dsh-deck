plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}

tasks.test {
    inputs.files(rootProject.files("tools/harness/package.json", "tools/harness/package-lock.json",
        "app/src/main/assets/appine/MANIFEST.json"))
}
