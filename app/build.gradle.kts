import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val secrets = Properties().apply {
    val f = rootProject.file("secrets.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun secret(k: String, d: String) = secrets.getProperty(k, d)

android {
    namespace = "com.example.helpsos"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.example.helpsos"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
        buildConfigField("String", "TRUSTED", "\"${secret("TRUSTED", "")}\"")
        buildConfigField("String", "PIN", "\"${secret("PIN", "123456")}\"")
        buildConfigField("String", "LOCK_PASSWORD", "\"${secret("LOCK_PASSWORD", "000000")}\"")
        buildConfigField("String", "DB_URL", "\"${secret("DB_URL", "")}\"")
        buildConfigField("String", "DB_KEY", "\"${secret("DB_KEY", "")}\"")
        // Cloud Function base URL for the protected photo rooms / expiring viewer links.
        buildConfigField("String", "FUNCTION_URL", "\"${secret("FUNCTION_URL", "")}\"")
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("com.google.android.gms:play-services-location:21.3.0")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.fragment:fragment-ktx:1.6.2")
    // Email (SMTP) so a captured photo can be mailed to the owner's address
    implementation("com.sun.mail:android-mail:1.6.7")
    implementation("com.sun.mail:android-activation:1.6.7")
}
