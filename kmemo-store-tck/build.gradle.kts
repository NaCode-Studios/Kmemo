import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.dokka)
    alias(libs.plugins.maven.publish)
}

// The conformance suite for a store. It is published because `CacheStore` is a public interface: a store
// written outside this repository needs a way to find out whether it is correct, and that takes one test
// dependency:
//
//     testImplementation("io.github.nacode-studios:kmemo-store-tck:<version>")
//
// It builds for every target kmemo-core has. A store that claims iOS or Wasm is held to the contract on
// iOS and Wasm, or it serves its first wrong answer on a phone.
kotlin {
    explicitApi()
    compilerOptions {
        allWarningsAsErrors.set(true)
    }
    applyDefaultHierarchyTemplate()

    jvm {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    js {
        nodejs()
    }
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs {
        nodejs()
    }
    iosArm64()
    iosSimulatorArm64()
    iosX64()
    macosArm64()
    macosX64()
    linuxX64()
    mingwX64()

    jvmToolchain(17)

    sourceSets {
        // The suite lives in the *main* source set rather than in test, on purpose, so an adapter
        // module can subclass CacheStoreContract from its own test source set. The testing libraries
        // are therefore `api` dependencies: a subclass needs them on its compile classpath.
        commonMain.dependencies {
            api(project(":kmemo-core"))
            api(libs.kotlinx.coroutines.core)
            api(libs.kotlinx.coroutines.test)
            api(libs.kotlin.test)
        }
        // kotlin.test's annotations map to JUnit 5 on the JVM, which is what lets a Gradle JVM test
        // task discover a subclass of the contract at all.
        jvmMain.dependencies {
            api(libs.kotlin.test.junit5)
        }
    }
}

mavenPublishing {
    publishToMavenCentral(automaticRelease = true)

    configure(
        com.vanniktech.maven.publish.KotlinMultiplatform(
            javadocJar = com.vanniktech.maven.publish.JavadocJar.Dokka("dokkaGeneratePublicationHtml"),
            sourcesJar = true,
        ),
    )

    if (providers.gradleProperty("signingInMemoryKey").isPresent) {
        signAllPublications()
    }

    coordinates("io.github.nacode-studios", "kmemo-store-tck", version.toString())
    pom {
        name.set("Kmemo Store TCK")
        description.set(
            "A conformance suite for custom CacheStores in Kmemo, the semantic cache for LLM calls: " +
                "ordering, scopes, tags, expiry and concurrent writers, on the JVM, iOS, macOS, Linux, " +
                "Windows, JS and WasmJS.",
        )
        inceptionYear.set("2026")
        url.set("https://github.com/NaCode-Studios/Kmemo")
        licenses {
            license {
                name.set("The Apache License, Version 2.0")
                url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
            }
        }
        developers {
            developer {
                id.set("NaCode-Studios")
                name.set("NaCode Studios")
                url.set("https://github.com/NaCode-Studios")
            }
        }
        scm {
            url.set("https://github.com/NaCode-Studios/Kmemo")
            connection.set("scm:git:https://github.com/NaCode-Studios/Kmemo.git")
            developerConnection.set("scm:git:ssh://git@github.com/NaCode-Studios/Kmemo.git")
        }
    }
}
