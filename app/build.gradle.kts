import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.healthsync"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.healthsync"
        minSdk = 28
        targetSdk = 36
        versionCode = 6
        versionName = "1.2.1"
    }
    signingConfigs {
        // CI passes a fixed key so each new APK installs over the last one.
        getByName("debug") {
            System.getenv("HEALTHSYNC_DEBUG_KEYSTORE")?.let { storeFile = file(it) }
        }
    }
    buildTypes {
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation("androidx.health.connect:connect-client:1.1.0")
    implementation("androidx.work:work-runtime-ktx:2.10.5")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
