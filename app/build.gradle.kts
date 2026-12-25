import java.security.SecureRandom
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val signing = Properties().apply { rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }

android {
    namespace = "uk.sealnav"
    compileSdk = 36
    defaultConfig {
        applicationId = "uk.sealnav"
        minSdk = 29
        targetSdk = 36
        versionCode = 111
        versionName = "1.1.1"
        // Address of the community report server. Empty: reports stay on this phone.
        buildConfigField("String", "HIGHWAYS_KEY", "\"${providers.gradleProperty("highwaysKey").getOrElse("")}\"")
        buildConfigField("String", "HIGHWAYS_URL", "\"${providers.gradleProperty("highwaysUrl").getOrElse("https://api.data.nationalhighways.co.uk")}\"")
        // Stored scrambled with a key made fresh for each build, so the address cannot be found by searching the app's text.
        val reportsUrl = providers.gradleProperty("reportsUrl").getOrElse("").toByteArray()
        val scramble = ByteArray(16).also { SecureRandom().nextBytes(it) }
        fun bytes(b: ByteArray) = b.joinToString(",", "new byte[]{", "}")
        buildConfigField("byte[]", "REPORTS_KEY", bytes(scramble))
        buildConfigField("byte[]", "REPORTS_URL", bytes(ByteArray(reportsUrl.size) { (reportsUrl[it].toInt() xor scramble[it % 16].toInt()).toByte() }))
    }
    signingConfigs {
        if (signing.isNotEmpty()) create("release") {
            storeFile = rootProject.file(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }
    buildTypes {
        // Runs the car screens inside the Android Automotive emulator. Never shipped.
        create("cartest") { initWith(getByName("debug")); matchingFallbacks += "debug" }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
            ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    testOptions { unitTests { isIncludeAndroidResources = true; isReturnDefaultValues = true; all { it.systemProperty("live", if (providers.gradleProperty("live").isPresent) "1" else "0"); it.testLogging { showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }; it.maxParallelForks = 3 } } }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.12.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.car.app:app:1.7.0")
    debugImplementation("androidx.car.app:app-projected:1.7.0")
    releaseImplementation("androidx.car.app:app-projected:1.7.0")
    "cartestImplementation"("androidx.car.app:app-automotive:1.7.0")
    implementation("org.maplibre.gl:android-sdk:13.8.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("androidx.car.app:app-testing:1.7.0")
    testImplementation("org.robolectric:robolectric:4.16")
}

// The policy shown in the app is the same file that goes on the web
val privacyAsset = tasks.register<Copy>("privacyAsset") { from(rootProject.file("store/privacy-policy.html")); into(layout.projectDirectory.dir("src/main/assets")); rename { "privacy.html" } }
tasks.named("preBuild") { dependsOn(privacyAsset) }
