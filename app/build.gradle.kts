plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val buildNumber = (project.findProperty("verCode") as String?)?.toIntOrNull() ?: 1

android {
    namespace = "com.sunny.talkingmona"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.sunny.monatalk"
        minSdk = 26
        targetSdk = 34
        versionCode = buildNumber
        versionName = "1.$buildNumber"
    }
    signingConfigs {
        create("mona") {
            storeFile = rootProject.file("mona.keystore")
            storePassword = "monamona"
            keyAlias = "mona"
            keyPassword = "monamona"
            enableV1Signing = true
            enableV2Signing = true
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("mona")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core:1.13.1")
}
