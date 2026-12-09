@file:Suppress("PropertyName")

import Deps.Test.commonTestDeps
import Deps.Test.configureJvmTests
import Deps.Test.jsTestDeps
import Deps.Test.jvmTestDeps
import Deps.Test.nativeTestDeps

plugins {
    kotlin("multiplatform")
    // For `Redacted<T>`, whose kotlinx serializer sits on the class itself — the runtime dependency
    // alone is not enough, `.serializer()` needs the compiler plugin.
    kotlin("plugin.serialization")
    id("io.kotest")
    id("com.google.devtools.ksp")
    id("com.vanniktech.maven.publish")
}

val ULTRA_GROUP = providers.gradleProperty("ULTRA_GROUP").get()
val VERSION_NAME = providers.gradleProperty("VERSION_NAME").get()

group = ULTRA_GROUP
version = VERSION_NAME

Docs {
    useEmptyJavadoc()
}

kotlin {
    js {
        compilerOptions {
            target.set("es2015")
        }

        browser {
            testTask {
            }
        }
    }

    jvmToolchain(Deps.jvmTargetVersion)

    jvm {
    }

    linuxX64()
    linuxArm64()
    macosArm64()
    mingwX64()

    sourceSets {
        commonMain {
            dependencies {
                implementation(kotlin("reflect"))

                // For `Redacted<T>`, whose kotlinx serializer must sit on the class itself. See
                // ULTRA-00169 (redacted and jackson removal).
                implementation(Deps.KotlinX.serialization_core)
                // RedactedSerializer inspects the raw JSON token before the inner serializer decodes it
                implementation(Deps.KotlinX.serialization_json)
            }
        }

        commonTest {
            dependencies {
                commonTestDeps()

                // RedactedSerializer through a real tag-based format; same version as serialization_core in Deps.kt
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-properties:1.11.0")
            }
        }

        jsMain {
            dependencies {
            }
        }

        jsTest {
            dependencies {
                jsTestDeps()
            }
        }

        jvmMain {
            dependencies {
            }
        }

        jvmTest {
            dependencies {
                jvmTestDeps()
            }
        }

        nativeMain {
            dependencies {
            }
        }

        nativeTest {
            dependencies {
                nativeTestDeps()
            }
        }
    }
}

tasks {
    getByName("compileKotlinJs").dependsOn(":compileCommonMainKotlinMetadata")

    configureJvmTests()
}

mavenPublishing {
}
