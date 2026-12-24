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
    }
}

// The tests here publish figures too, and hand them over the same way the ones in kmemo-core do.
kotlin.sourceSets.test {
    kotlin.srcDir(rootProject.file("kmemo-core/src/jvmTest/kotlin/dev/kmemo/figures"))
}

// A runnable demo, not a published library.
dependencies {
    implementation(project(":kmemo-core"))
    implementation(project(":kmemo-embedder-local"))
    // What the samples in the README use, which are compiled here.
    implementation(project(":kmemo-micrometer"))
    implementation(project(":kmemo-slf4j"))
    // The optional persistent store (KMEMO_REDIS_URL); the demo keeps its entries in memory without it.
    implementation(project(":kmemo-store-redis"))
    implementation(libs.kotlinx.coroutines.core)

    // Quiet on purpose: the demo's output is the point of it.
    runtimeOnly(libs.slf4j.nop)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
    // The guard conformance suite. One dependency is the whole cost of measuring a custom guard, which
    // is the question M27 set out to answer, and this module is here to prove the answer from outside
    // kmemo-core, the way a third party would.
    testImplementation(project(":kmemo-guard-tck"))
    // M40: an evaluation suite is the workload a semantic cache is best at, and the claim is measured
    // here rather than asserted. Test-only, in the examples module, because nothing in the library
    // depends on Dokimos and the finding is that nothing should.
    testImplementation(libs.dokimos.kotlin)
    // M42 reads the retrieval corpus that tools/rag-corpus/fetch.py writes.
    testImplementation(libs.kotlinx.serialization.json)
}

application {
    mainClass.set("dev.kmemo.examples.DemoKt")
}

tasks.test {
    useJUnitPlatform()
    // The retrieval corpus is fetched, never committed: the licence stays with the dataset. The test
    // finds it here, skips with a sentence when it is absent, and fails when `-PragCorpusRequired=true`
    // says absence is not acceptable, which is what CI passes.
    systemProperty(
        "kmemo.ragCorpus",
        rootProject.layout.buildDirectory.file("rag-corpus/squad-dev.json").get().asFile.path,
    )
    systemProperty(
        "kmemo.ragCorpus.required",
        providers.gradleProperty("ragCorpusRequired").getOrElse("false"),
    )
    systemProperty("kmemo.version", version.toString())
    systemProperty("kmemo.updateGuardSpec", providers.gradleProperty("updateGuardSpec").getOrElse("false"))
    // Read by path, which Gradle cannot see: without these a corpus fetched again, or a document edited,
    // would leave the previous result standing in the build cache.
    inputs.files(rootProject.layout.buildDirectory.file("rag-corpus/squad-dev.json"))
        .withPropertyName("retrievalCorpus")
        .withPathSensitivity(PathSensitivity.NONE)
        .optional()
    inputs.files(rootProject.files("README.md", "examples/README.md", "docs/MEASUREMENTS.md", "docs/figures.json"))
        .withPropertyName("publishedDocuments")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(layout.buildDirectory.dir("figures")).withPropertyName("measuredFigures").optional()
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = TestExceptionFormat.FULL
    }
}
