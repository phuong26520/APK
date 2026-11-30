plugins { id("com.android.application") }

android {
    namespace = "com.example.tiktokalerts"
    compileSdk = 35
    buildFeatures {
        buildConfig = true
    }
    defaultConfig {
        applicationId = "com.example.tiktokalerts"
        minSdk = 26
        targetSdk = 35
        versionCode = 25
        versionName = "2.5"
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
