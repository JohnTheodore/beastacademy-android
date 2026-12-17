plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.example.beast_academy_apk"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "com.example.beast_academy_apk"
        minSdk = 24
        targetSdk = 37
        versionCode = 22
        versionName = "0.7.15"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        // Android tests always target debug. Keep the child's package out of that path.
        debug { applicationIdSuffix = ".inputlab" }
        release {
            if (providers.gradleProperty("inputLab").orNull == "true") applicationIdSuffix = ".inputlab"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.core)
    implementation(libs.material)
    implementation(libs.androidx.webkit)
    debugImplementation(libs.androidx.activity.compose)
    debugImplementation(platform(libs.androidx.compose.bom))
    // The Compose compiler checks the runtime even for variants without composables.
    releaseCompileOnly(platform(libs.androidx.compose.bom))
    releaseCompileOnly("androidx.compose.runtime:runtime-android")
    debugImplementation(libs.androidx.compose.layout)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}
