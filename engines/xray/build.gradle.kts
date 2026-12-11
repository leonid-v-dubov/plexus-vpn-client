import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
}

kotlin {
    jvm()
    android {
        namespace = "ing.plexus.vpn.engine.xray"
        compileSdk {
            version = release(37) {
                minorApiLevel = 1
            }
        }
        minSdk = 26
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }
    sourceSets {
        commonMain.dependencies {
            implementation(project(":shared:control"))
        }
        androidMain.dependencies {
            // Spike: -Pplexus.gocoreAar=<path> swaps the official libXray.aar for the
            // combined gocore runtime (libXray + amneziawg-go + vkturn) built from
            // engines/gocore; both expose the identical libXray Java API.
            implementation(files(providers.gradleProperty("plexus.gocoreAar").orNull ?: "libs/libXray.aar"))
        }
    }
}
