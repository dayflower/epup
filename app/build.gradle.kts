plugins {
    id("com.android.application")
    id("org.jlleitschuh.gradle.ktlint")
}

android {
    namespace = "com.github.dayflower.epup"
    compileSdk = 37
    buildFeatures.buildConfig = true

    defaultConfig {
        applicationId = "com.github.dayflower.epup"
        minSdk = 28
        targetSdk = 36
        versionCode = 7
        versionName = "0.2.0"
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
