import java.net.URI

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

val supabaseUrl = providers.gradleProperty("SUPABASE_URL").orElse("").get()
val supabaseKey = providers.gradleProperty("SUPABASE_PUBLISHABLE_KEY").orElse("").get()
val apiUrl = providers.gradleProperty("API_BASE_URL").orElse("").get()
val debugUrl = apiUrl.ifBlank { "http://localhost:8000" }
val releaseUrl = apiUrl.takeIf { it.startsWith("https://") }.orEmpty()

fun isOrigin(value: String, schemes: Set<String>): Boolean = runCatching {
    val uri = URI(value)
    uri.scheme in schemes && uri.host != null && uri.userInfo == null &&
        uri.rawQuery == null && uri.rawFragment == null && uri.path in listOf("", "/")
}.getOrDefault(false)

require(supabaseUrl.isBlank() || isOrigin(supabaseUrl, setOf("https"))) { "Use a Supabase HTTPS origin." }
require(supabaseKey.isBlank() || supabaseKey.matches(Regex("sb_publishable_[A-Za-z0-9_-]+"))) {
    "Use only the Supabase publishable key."
}
require(isOrigin(debugUrl, setOf("https")) ||
    (isOrigin(debugUrl, setOf("http")) && URI(debugUrl).host == "localhost")) {
    "Use an HTTPS API origin or localhost HTTP for the debug build."
}

android {
    namespace = "org.eldercompanion.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.eldercompanion.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "org.eldercompanion.app.TransportSmoke"
        buildConfigField("String", "SUPABASE_URL", "\"$supabaseUrl\"")
        buildConfigField("String", "SUPABASE_PUBLISHABLE_KEY", "\"$supabaseKey\"")
    }

    buildTypes {
        debug { buildConfigField("String", "API_BASE_URL", "\"$debugUrl\"") }
        release { buildConfigField("String", "API_BASE_URL", "\"$releaseUrl\"") }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    bundle {
        language { enableSplit = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.mlkit.digital.ink)
    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}
