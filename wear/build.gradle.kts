plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.guna.wear"
    compileSdk = 35
    defaultConfig {
        applicationId = "app.guna.tracker"
        minSdk = 30
        targetSdk = 35
        versionCode = 1
        versionName = "trial-1"
    }
    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file("app/debug.keystore")
            storePassword = "android"
            keyAlias = "guna-debug"
            keyPassword = "android"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(files("libs/samsung-health-sensor-api-1.4.1.aar"))
    testImplementation("junit:junit:4.13.2")
}
