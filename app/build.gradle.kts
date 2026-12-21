plugins {
    id("com.android.application") version "9.2.1"
}

android {
    namespace = "com.github.dayflower.epup"
    compileSdk = 36
    buildFeatures.buildConfig = true

    defaultConfig {
        applicationId = "com.github.dayflower.epup"
        minSdk = 28
        targetSdk = 36
        versionCode = 6
        versionName = "0.1.5"
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
