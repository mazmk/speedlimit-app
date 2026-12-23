plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val appVersion = rootProject.file("../VERSION").readText().trim()

android {
    namespace = "com.mazmk.speedlimit"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "com.mazmk.speedlimit"
        minSdk = 29
        targetSdk = 36
        versionName = appVersion
        versionCode = providers.gradleProperty("buildNumber").orElse("1").get().toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // The release key comes from the environment and is never stored in the repository.
    val keystore = providers.environmentVariable("SPEEDLIMIT_KEYSTORE").orNull
    signingConfigs {
        if (keystore != null) {
            create("release") {
                storeFile = file(keystore)
                storePassword = providers.environmentVariable("SPEEDLIMIT_KEYSTORE_PASSWORD").get()
                keyAlias = providers.environmentVariable("SPEEDLIMIT_KEY_ALIAS").get()
                keyPassword = storePassword
            }
        }
    }

    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("release")
        }
    }
    buildFeatures { compose = true }
    lint {
        warningsAsErrors = false
        abortOnError = true
    }
}

dependencies {
    implementation(project(":networking"))
    implementation(libs.androidx.core)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    androidTestImplementation(libs.test.runner)
    androidTestImplementation(libs.test.junit)
}
