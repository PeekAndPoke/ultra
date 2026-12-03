@file:Suppress("PropertyName")

import Deps.Test.configureJvmTests

plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
    id("io.kotest")
    id("com.google.devtools.ksp")
    id("com.vanniktech.maven.publish")
}

val FUNKTOR_GROUP = providers.gradleProperty("FUNKTOR_GROUP").get()
val VERSION_NAME = providers.gradleProperty("VERSION_NAME").get()

group = FUNKTOR_GROUP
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

    sourceSets {
        commonMain {
            dependencies {
                api(Deps.Ktor.Common.serialization_kotlinx_json)
                api(project(":funktor:core"))
            }
        }

        commonTest {
            dependencies {
                Deps.Test {
                    commonTestDeps()
                }
            }
        }

        jsMain {
            dependencies {
            }
        }

        jsTest {
            dependencies {
                Deps.Test {
                    jsTestDeps()
                }
            }
        }

        jvmMain {
            dependencies {
                // Only the base auth plugin: funktor authenticates via `bearer()` + JwtGenerator.
                // ktor-server-auth-jwt was dropped 2026-07-31 — nothing imported its plugin API, and
                // it hauled com.auth0:java-jwt + jwks-rsa + Jackson onto every consumer's classpath.
                api(Deps.Ktor.Server.auth)
                api(Deps.Ktor.Server.sse)
            }
        }

        jvmTest {
            dependencies {
                Deps.Test { jvmTestDeps() }

                // Compile-rejection tests for the auth-rule DSL (@DslMarker scoping)
                implementation(Deps.Ksp.compiletesting_core)

                // The session check inside jwtCaller, through a real ktor pipeline
                implementation(Deps.Ktor.Server.Test.host)
            }
        }
    }
}

tasks {
    configureJvmTests()
}

mavenPublishing {
}
