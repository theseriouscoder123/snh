import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Pure Kotlin/JVM: no Android imports allowed here, so everything is testable without a phone.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

group = "dev.snh26" // lets the Flutter app consume this module via a Gradle composite build

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        optIn.add("kotlinx.coroutines.ExperimentalCoroutinesApi") // test APIs like advanceTimeBy
    }
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.chicory.runtime) // WebAssembly plugins (feature #5), no WASI: plugins get no system access

    testImplementation(libs.chicory.wabt) // compiles the .wat test plugins to .wasm inside the tests

    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
        showStandardStreams = true // prints the BENCH lines from tests
    }
}

// Feature #5: compiles plugins/*/plugin.wat to .wasm files bundled in the app. Run: ./gradlew :mesh-core:buildPlugins
tasks.register<JavaExec>("buildPlugins") {
    dependsOn("testClasses")
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("dev.snh26.mesh.tools.BuildPluginsKt")
    args(rootProject.file("plugins").path, rootProject.file("app/android/app/src/main/assets/plugins").path)
}
