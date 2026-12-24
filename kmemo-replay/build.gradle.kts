import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin {
    jvmToolchain(17)
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
    }
}

// A command, not a library: it is attached to each release as one runnable jar, and nothing depends on it.
dependencies {
    implementation(project(":kmemo-core"))
    implementation(project(":kmemo-embedder-local"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    // The embedding model logs through SLF4J, and this says where those lines go: nowhere.
    runtimeOnly(libs.slf4j.nop)

    testImplementation(libs.kotlin.test)
}

application {
    mainClass.set("dev.kmemo.replay.MainKt")
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = TestExceptionFormat.FULL
    }
}

val replayJar = tasks.register<Jar>("replayJar") {
    group = "distribution"
    description = "Packages the replay command, its model included, as one runnable jar."
    archiveBaseName.set("kmemo-replay")
    archiveVersion.set("")
    destinationDirectory.set(rootProject.layout.buildDirectory.dir("distributions"))
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    manifest { attributes("Main-Class" to application.mainClass.get(), "Implementation-Version" to version) }
    from(sourceSets.main.get().output)
    val runtime = configurations.runtimeClasspath
    dependsOn(runtime)
    from({ runtime.get().filter { it.name.endsWith(".jar") }.map(::zipTree) })
    // A signature covers the jar it came in, and module descriptors describe one module each.
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "**/module-info.class")
}
