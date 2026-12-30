import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val hasUnity = findProject(":unityLibrary") != null  // ver settings.gradle.kts
val apiBaseUrl = ((project.findProperty("museu.apiBaseUrl") as String?) ?: "http://10.0.2.2:8000/api/v1/")
    .let { if (it.endsWith("/")) it else "$it/" }

// Conta de demonstração (T076): -Pmuseu.demoPassword ou o DEMO_PASSWORD do .env do backend. Só entra no APK de debug.
val backendEnv = Properties().apply {
    rootProject.file("../.env").takeIf { it.exists() }?.reader()?.use { load(it) }
}
fun demoSetting(property: String, env: String, default: String): String =
    ((project.findProperty(property) as String?) ?: backendEnv.getProperty(env) ?: default)
        .trim().replace("\\", "\\\\").replace("\"", "\\\"")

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
        buildConfigField("String", "API_BASE_URL", "\"$apiBaseUrl\"")
    }

    buildTypes {
        debug {
            buildConfigField("String", "DEMO_EMAIL", "\"${demoSetting("museu.demoEmail", "DEMO_EMAIL", "demo@museu.local")}\"")
            buildConfigField("String", "DEMO_PASSWORD", "\"${demoSetting("museu.demoPassword", "DEMO_PASSWORD", "")}\"")
            manifestPlaceholders["usesCleartextTraffic"] = true
        }
        release {
            buildConfigField("String", "DEMO_EMAIL", "\"\"")
            buildConfigField("String", "DEMO_PASSWORD", "\"\"")
            manifestPlaceholders["usesCleartextTraffic"] = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        jniLibs.useLegacyPackaging = hasUnity  // o Unity pede as .so extraídas (extractNativeLibs no seu manifesto)
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.retrofit)
    implementation(libs.retrofit.converter.gson)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.coil.compose)
    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    if (hasUnity) implementation(project(":unityLibrary"))
}
