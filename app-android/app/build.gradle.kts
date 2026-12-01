plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val hasUnity = findProject(":unityLibrary") != null  // ver settings.gradle.kts

android {
    namespace = "pt.ipleiria.museuvirtual"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "pt.ipleiria.museuvirtual"
        minSdk = 28
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        buildConfigField("boolean", "HAS_UNITY", hasUnity.toString())
        // Servidor por omissão: 127.0.0.1 com "adb reverse tcp:8000 tcp:8000" (emulador ou telemóvel por USB);
        // por Wi-Fi muda-se na app (separador Museu 3D → Servidor).
        buildConfigField("String", "DEFAULT_SERVER", "\"http://127.0.0.1:8000\"")
        manifestPlaceholders["cleartext"] = "true"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    buildTypes {
        // shortcut: HTTP sem TLS só para o backend na rede local; release exige HTTPS (T075).
        release { manifestPlaceholders["cleartext"] = "false" }
    }
    packaging {
        jniLibs.useLegacyPackaging = hasUnity  // o Unity pede as .so extraídas (extractNativeLibs no seu manifesto)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.okhttp)
    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit)
    testImplementation(libs.org.json)  // org.json do Android é só um stub nos testes JVM
    if (hasUnity) implementation(project(":unityLibrary"))
}
