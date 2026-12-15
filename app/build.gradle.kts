plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
// Firebase (push): solo se activa si pones google-services.json dentro de la carpeta app/
if (file("google-services.json").exists()) { apply(plugin = "com.google.gms.google-services") }

android {
    namespace = "com.sunnyhome.app"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.sunnyhome.app"
        minSdk = 26
        targetSdk = 34
        // Cada compilación en GitHub sube el número solo: así Android siempre acepta instalarla encima de la anterior.
        versionCode = (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0) + 100
        versionName = "2.1"
        // >>> Pon aquí la dirección de tu Cloudflare Pages (con https:// y / al final).
        // Si lo dejas vacío, la app usa el index.html que viene dentro del APK.
        buildConfigField("String", "WEB_URL", "\"https://sunnyhome.alvarezriosdavidsantiago.workers.dev/\"")
    }
    buildFeatures { buildConfig = true }
    // Firma fija: con app/sunnyhome.keystore todas las versiones llevan la MISMA firma y se actualizan sin desinstalar.
    signingConfigs {
        create("sunny") {
            val ks = file("sunnyhome.keystore")
            if (ks.exists()) {
                storeFile = ks
                storePassword = "sunnyhome"
                keyAlias = "sunnyhome"
                keyPassword = "sunnyhome"
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            // Con sunnyhome.keystore: firma fija (actualiza sin desinstalar). Sin él: clave debug (cambia en cada compilación).
            signingConfig = if (file("sunnyhome.keystore").exists()) signingConfigs.getByName("sunny") else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.webkit:webkit:1.11.0")
    implementation(platform("com.google.firebase:firebase-bom:33.1.2"))
    implementation("com.google.firebase:firebase-messaging")
}
