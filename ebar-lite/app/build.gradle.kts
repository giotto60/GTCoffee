import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Your own machine's details live in machine.properties (git-ignored); see machine.properties.example.
val machine = Properties().apply {
    val f = rootProject.file("machine.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun machineValue(key: String, default: String) = "\"" + (machine.getProperty(key) ?: default).trim() + "\""

android {
    namespace = "com.ebarlite"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ebarlite"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
        buildConfigField("String", "MACHINE_ADDRESS", machineValue("machine.address", ""))
        buildConfigField("String", "MACHINE_BIND_CODE", machineValue("machine.bindCode", ""))
        buildConfigField("String", "HA_DEFAULT_URL", machineValue("ha.defaultUrl", "http://homeassistant.local:8123"))
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
