import java.util.Properties

plugins {
    id("com.android.application")
    kotlin("plugin.compose")
    alias(libs.plugins.google.services)
}

val localProperties = Properties()
val localPropertiesFile = rootProject.file("local.properties")
if (localPropertiesFile.exists()) {
    localPropertiesFile.inputStream().use { localProperties.load(it) }
}

fun signingValue(environmentName: String, propertyName: String): String? =
    System.getenv(environmentName)?.takeIf { it.isNotBlank() }
        ?: localProperties.getProperty(propertyName)?.takeIf { it.isNotBlank() }

val uploadStoreFile = signingValue("PLEXUS_VPN_UPLOAD_STORE_FILE", "plexus.vpn.uploadStoreFile")
val uploadStorePassword = signingValue("PLEXUS_VPN_UPLOAD_STORE_PASSWORD", "plexus.vpn.uploadStorePassword")
val uploadKeyAlias = signingValue("PLEXUS_VPN_UPLOAD_KEY_ALIAS", "plexus.vpn.uploadKeyAlias")
val uploadKeyPassword = signingValue("PLEXUS_VPN_UPLOAD_KEY_PASSWORD", "plexus.vpn.uploadKeyPassword")
val gocoreAar = providers.gradleProperty("plexus.gocoreAar").orNull
val vkturnAar = providers.gradleProperty("plexus.vkturnAar").orNull

android {
    namespace = "ing.plexus.vpn"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "ing.plexus.vpn"
        minSdk = 29
        targetSdk = 36
        versionCode = 33
        versionName = "0.3.29"
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("play") {
            dimension = "distribution"
        }
        create("full") {
            dimension = "distribution"
            versionNameSuffix = "-full"
        }
    }

    signingConfigs {
        if (!uploadStoreFile.isNullOrBlank() && !uploadStorePassword.isNullOrBlank() && !uploadKeyAlias.isNullOrBlank() && !uploadKeyPassword.isNullOrBlank()) {
            create("upload") {
                storeFile = file(uploadStoreFile)
                storePassword = uploadStorePassword
                keyAlias = uploadKeyAlias
                keyPassword = uploadKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            if (gocoreAar != null) {
                // Combined-runtime builds install beside the production app instead of
                // colliding with its release signature.
                applicationIdSuffix = ".gocore"
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.findByName("upload")
        }
    }

    bundle {
        language {
            enableSplit = false
        }
    }

    splits {
        abi {
            // The direct-distribution ("full") flavor ships as APKs from the website:
            // a universal APK carries a ~33 MB native xray core per ABI, so it is split
            // per architecture to keep the metered download small. The play flavor is
            // distributed as an AAB, where Play performs its own ABI delivery.
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.11.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.fragment:fragment:1.9.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation(libs.kotlinx.serialization.json)
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("androidx.credentials:credentials:1.5.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.5.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)
    implementation(project(":shared:domain"))
    implementation(project(":shared:subscription"))
    implementation(project(":shared:api"))
    implementation(project(":shared:control"))
    implementation(project(":shared:config"))
    implementation(project(":shared:ui"))
    implementation(project(":platform-drivers"))
    implementation(project(":engines:xray"))
    testImplementation("junit:junit:4.13.2")
    implementation(files(gocoreAar ?: "../engines/xray/libs/libXray.aar"))
    // Optional private harvester artifact: builds without -Pplexus.vkturnAar
    // physically lack the credential-harvest implementation and degrade the
    // relayed vkturn carrier to a clean connect failure.
    if (vkturnAar != null) {
        implementation(files(vkturnAar))
    }
}

if (gocoreAar != null) {
    // google-services.json has no client for the suffixed side-by-side package, so its
    // Firebase resources are not generated; release pushes are unavailable there.
    tasks.matching { it.name.startsWith("process") && it.name.endsWith("DebugGoogleServices") }
        .configureEach { enabled = false }
}
