plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}
android {
    namespace = "com.ahmed.khatwa"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.ahmed.khatwa"
        minSdk = 29
        targetSdk = 34
        versionCode = 6
        versionName = "2.1.0"
    }
    signingConfigs {
        create("khatwa") {
            val ksPath = System.getenv("KHATWA_KEYSTORE_PATH")
            val ksPass = System.getenv("KHATWA_KEYSTORE_PASSWORD")
            if (!ksPath.isNullOrBlank() && !ksPass.isNullOrBlank()) {
                storeFile = file(ksPath); storePassword = ksPass
                keyAlias = "khatwa"; keyPassword = ksPass
            }
        }
    }
    buildTypes {
        debug {
            if (System.getenv("KHATWA_KEYSTORE_PATH") != null) signingConfig = signingConfigs.getByName("khatwa")
            // Light shrunk build like Dawaya: the unshrunk 23MB multidex debug
            // APK was rejected by ColorOS as an invalid package on the Find X5.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (System.getenv("KHATWA_KEYSTORE_PATH") != null) signingConfig = signingConfigs.getByName("khatwa")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
}
dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(composeBom); androidTestImplementation(composeBom)
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.5")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.5")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.5")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core:1.7.5")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.google.android.gms:play-services-location:21.3.0")
    val roomVersion = "2.6.1"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
