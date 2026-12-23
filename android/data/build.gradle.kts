plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

android {
    namespace = "com.mazmk.speedbreaker.data"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    defaultConfig { minSdk = 29 }
    testOptions { unitTests.isIncludeAndroidResources = true }
}

// Every version of the database is kept, so that migrations can be tested.
room { schemaDirectory("$projectDir/schemas") }

dependencies {
    api(project(":core"))
    api(libs.coroutines.core)
    implementation(libs.androidx.core)
    implementation(libs.room.runtime)
    ksp(libs.room.compiler)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.test.junit)
}
