plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.mazmk.speedlimit.data"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    defaultConfig { minSdk = 29 }
}

dependencies {
    api(project(":core"))
    api(libs.coroutines.core)
    implementation(libs.androidx.core)
}
