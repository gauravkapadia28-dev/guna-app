import com.android.build.api.artifact.SingleArtifact

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.chaquo.python")
}

android {
    namespace = "app.guna.tracker"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.guna.tracker"
        minSdk = 28
        targetSdk = 35
        versionCode = 3
        versionName = "1.1.0"
        ndk {
            // The target phone is arm64.
            abiFilters += listOf("arm64-v8a")
        }
    }

    // One fixed debug key, so each CI build installs over the previous one and keeps its data.
    // It is public, so releases are signed with a private key instead (tools/sign-release.sh).
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "guna-debug"
            keyPassword = "android"
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    sourceSets {
        getByName("main").java.srcDir("src/main/kotlin")
        getByName("test").java.srcDir("src/test/kotlin")
    }

    // Robolectric's screen tests read the app's manifest and resources.
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

chaquopy {
    defaultConfig {
        version = "3.13"
        pip {
            install("numpy==1.26.2")
            install("tzdata==2026.6")
        }
    }
    sourceSets {
        getByName("main") {
            srcDir("../engine/src")
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    // The @Preview annotation only.
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.health.connect:connect-client:1.1.0-alpha10")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("androidx.glance:glance-appwidget:1.1.1")
    implementation("androidx.glance:glance-material3:1.1.1")

    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // The JSON tree API only, so the serialization compiler plugin isn't needed.
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}

// Robolectric would fetch its Android image itself while the tests run, with no retry and no
// cache, so one refused download failed a whole class of tests. Gradle fetches it instead and
// the tests run offline. The version belongs to Robolectric 4.14.1 and `@Config(sdk = [34])`.
// It opens two images: the one the tests name and the newest it knows. They are versions of one
// module, so each needs its own configuration, or Gradle would keep only the newer.
val robolectricImage: Configuration by configurations.creating { isTransitive = false }
val robolectricNewestImage: Configuration by configurations.creating { isTransitive = false }
dependencies {
    robolectricImage("org.robolectric:android-all-instrumented:14-robolectric-10818077-i7@jar")
    robolectricNewestImage("org.robolectric:android-all-instrumented:15-robolectric-12650502-i7@jar")
}
val robolectricDir = layout.buildDirectory.dir("robolectric")
val copyRobolectricImage by tasks.registering(Sync::class) {
    from(robolectricImage, robolectricNewestImage)
    into(robolectricDir)
}
tasks.withType<Test>().configureEach {
    dependsOn(copyRobolectricImage)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", robolectricDir.get().asFile.path)
    // The build log is all that can be read from CI, so a failure says what went wrong.
    testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
}

// Hard rule 1: the app never declares INTERNET, and no dependency (WorkManager included) may
// leave ACCESS_NETWORK_STATE in the merged manifest. Fail the build if either is requested.
abstract class CheckNoInternet : DefaultTask() {
    @get:InputFile
    abstract val manifest: RegularFileProperty

    @TaskAction
    fun check() {
        val text = manifest.get().asFile.readText()
        val forbidden = listOf(
            "android.permission.INTERNET",
            "android.permission.ACCESS_NETWORK_STATE",
        )
        for (permission in forbidden) {
            if (text.contains(permission)) {
                throw GradleException(
                    "The merged manifest declares $permission (hard rule 1 forbids it)."
                )
            }
        }
    }
}

androidComponents {
    onVariants { variant ->
        val cap = variant.name.replaceFirstChar { it.uppercase() }
        val check = tasks.register<CheckNoInternet>("check${cap}NoInternet") {
            manifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
        }
        tasks.configureEach {
            if (name == "assemble$cap") dependsOn(check)
        }
    }
}
