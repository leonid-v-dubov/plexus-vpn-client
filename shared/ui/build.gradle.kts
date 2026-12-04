import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.plugin.compose)
}

kotlin {
    jvm()
    android {
        namespace = "ing.plexus.vpn.shared.ui"
        compileSdk {
            version = release(37) {
                minorApiLevel = 1
            }
        }
        minSdk = 26
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
        androidResources {
            enable = true
        }
    }
    sourceSets {
        commonMain {
            kotlin.srcDir("../../design/android")
            dependencies {
                implementation(project(":shared:domain"))
                implementation(project(":shared:control"))
                implementation(compose.runtime)
                implementation(compose.foundation)
                implementation(compose.material3)
                implementation("androidx.compose.material:material-icons-core:1.7.8")
                implementation(compose.ui)
                implementation(project(":platform-drivers"))
            }
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}
