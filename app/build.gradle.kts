import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// CI passes the signing key through the environment (decoded from GitHub
// secrets). Nothing secret lives in the repository.
val keystoreFile: String? = System.getenv("KEYSTORE_FILE")?.takeIf { it.isNotBlank() && file(it).exists() }
val buildNumber: Int = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1

// The copies of Android that Robolectric runs the view tests on: Android 14 to run
// on (matches @Config(sdk = [34]) in the tests) and 15 to read resources (matches
// compileSdk). Each needs its own configuration, or Gradle would keep only the newer.
val robolectricSdkDir = layout.buildDirectory.dir("robolectric-sdks")
val robolectricSdks = tasks.register<Copy>("robolectricSdks") {
    listOf("14-robolectric-10818077-i7", "15-robolectric-12650502-i7").forEachIndexed { i, version ->
        val sdk = configurations.create("robolectricSdk$i")
        dependencies.add(sdk.name, "org.robolectric:android-all-instrumented:$version")
        sdk.isTransitive = false
        from(sdk)
    }
    into(robolectricSdkDir)
}

android {
    namespace = "io.github.mattburns.maglet"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.mattburns.maglet"
        minSdk = 26
        // Deliberately 34, not newer: from 36 Android ignores the landscape
        // lock on tablets, and later levels gate LAN access behind a new
        // permission. Raise it only together with handling for both.
        targetSdk = 34
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
    }

    signingConfigs {
        if (keystoreFile != null) {
            create("release") {
                storeFile = file(keystoreFile)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.testLogging { events("passed", "failed", "skipped") }
            it.systemProperty("maglet.previewDir", layout.buildDirectory.dir("previews").get().asFile.path)
            // Robolectric normally downloads its copy of Android by itself at test time.
            // Let Gradle fetch (and cache) it instead, and tell Robolectric where it is.
            it.dependsOn(robolectricSdks)
            it.systemProperty("robolectric.offline", "true")
            it.systemProperty("robolectric.dependency.dir", robolectricSdkDir.get().asFile.path)
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
