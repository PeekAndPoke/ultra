@file:Suppress("PropertyName")

import Deps.Test.configureJvmTests

plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
    id("com.google.devtools.ksp") version Deps.Ksp.version
    id("io.kotest")
    id("com.vanniktech.maven.publish")
}

val FUNKTOR_GROUP = providers.gradleProperty("FUNKTOR_GROUP").get()
val VERSION_NAME = providers.gradleProperty("VERSION_NAME").get()

group = FUNKTOR_GROUP
version = VERSION_NAME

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
                implementation(Deps.KotlinX.serialization_core)
                implementation(Deps.KotlinX.serialization_json)

                implementation(project(":ultra:common"))
                // `api` (not `implementation`): UserId appears in this module's PUBLISHED API —
                // AuthSetPasswordRequest.userId, AuthState.Data.Session.tokenUserId, AuthRecord.ownerId,
                // AuthRecordStorage/SessionStore/AuthRealm.refreshToken — so consumers must see the type.
                api(project(":ultra:security"))
                implementation(project(":ultra:slumber"))

                implementation(project(":kraft:core"))

                // `api` (not `implementation`): the email-template extension point is in this
                // module's PUBLISHED API — AccountActivationEmailTemplate extends
                // LocalizedEmailTemplate, AuthEmailTemplates.default takes an EmailLayout, and the
                // renderer maps are typed in Email. An app subclassing a template must see them.
                api(project(":funktor:messaging"))
                implementation(project(":funktor:rest"))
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
                implementation(project(":kraft:semanticui"))
                // `api`: FunktorAuthSession is a ktor client plugin an app installs on its HttpClient
                api(Deps.Ktor.Client.core)
                // NOTE: `:kraft:addons:jwtdecode` was dropped here. Claims are decoded by
                // `jwtClaims.kt`, which is synchronous; the addon loads `jwt-decode` through a
                // dynamic import behind an AddonRegistry and so cannot be used from the synchronous
                // `AuthState.readJwt`. Keeping the dependency shipped that npm package into every
                // downstream JS bundle for nothing.
            }
        }

        jsTest {
            dependencies {
                Deps.Test {
                    jsTestDeps()
                }
                // Real browser rendering (TestBed.preact) of the auth pages, against a ktor MockEngine as the
                // server: the server is the one thing a browser test cannot run.
                implementation(project(":kraft:testing"))
                implementation(Deps.Ktor.Client.mock)
            }
        }

        jvmMain {
            dependencies {
                implementation(Deps.Ktor.Client.core)
                implementation(Deps.Ktor.Client.content_negotiation)
                implementation(Deps.Ktor.Common.serialization_kotlinx_json)

                implementation(Deps.KotlinX.html)

                // `api` (not `implementation`): Locale is in this module's PUBLISHED API —
                // AuthRealm.defaultLanguage — so realms implementing the interface must see the type.
                // Declared here rather than leaned on transitively through funktor:messaging, because
                // this module names the type itself.
                api(project(":ultra:i18n"))

                implementation(Deps.JavaLibs.Google.api_client)

                implementation(project(":funktor:core"))
                implementation(project(":karango:core"))
                implementation(project(":monko:core"))
            }
        }

        jvmTest {
            dependencies {
                Deps.Test { jvmTestDeps() }
            }
        }
    }
}

dependencies {
    add("kspJvm", project(":karango:ksp"))
    add("kspJvmTest", project(":karango:ksp"))
    add("kspJvm", project(":monko:ksp"))
    add("kspJvmTest", project(":monko:ksp"))
}

tasks {
    configureJvmTests()
}
