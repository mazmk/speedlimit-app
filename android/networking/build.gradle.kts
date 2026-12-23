plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.mazmk.speedbreaker.networking"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    ndkVersion = "28.2.13676358"
    defaultConfig {
        minSdk = 29
        externalNativeBuild { cmake { arguments += "-DANDROID_STL=c++_static" } }
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        consumerProguardFiles("consumer-rules.pro")
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }
}

dependencies {
    api(project(":core"))
    api(project(":data"))
    implementation(libs.coroutines.android)
    implementation(libs.androidx.core)
    implementation(libs.lifecycle.service)
}
