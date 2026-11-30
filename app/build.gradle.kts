import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Build number: GitHub Actions' one, plus the 14 versions published before the
// code was opened (Android refuses to install a smaller number). 1 locally.
val buildNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()?.plus(14) ?: 1

// Signing key: never in the repository. On GitHub Actions it comes from the
// secrets (YTL_* environment variables); locally, from local.properties
// (ytl.keystore, ytl.storePassword, ytl.keyAlias, ytl.keyPassword). Without a
// key, the APK is signed with Android's usual debug key.
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun signingValue(env: String, prop: String): String? =
    System.getenv(env)?.ifEmpty { null } ?: localProps.getProperty(prop)?.ifEmpty { null }
val signingFile = signingValue("YTL_KEYSTORE", "ytl.keystore")?.let { file(it) }?.takeIf { it.exists() }

android {
    namespace = "fr.lnkhey.ytubelink"
    compileSdk = 35

    defaultConfig {
        applicationId = "fr.lnkhey.ytubelink"
        minSdk = 26
        targetSdk = 35
        versionCode = buildNumber
        versionName = "0.1.$buildNumber"
    }

    signingConfigs {
        if (signingFile != null) {
            create("ytl") {
                storeFile = signingFile
                storePassword = signingValue("YTL_KEYSTORE_PASSWORD", "ytl.storePassword")
                keyAlias = signingValue("YTL_KEY_ALIAS", "ytl.keyAlias")
                keyPassword = signingValue("YTL_KEY_PASSWORD", "ytl.keyPassword")
                storeType = "pkcs12"
            }
        }
    }

    buildTypes {
        getByName("debug") {
            if (signingFile != null) {
                signingConfig = signingConfigs.getByName("ytl")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    implementation("com.google.zxing:core:3.5.3")

    // Tests on the computer (./gradlew :app:testDebugUnitTest). Real org.json: Android's one doesn't exist off the phone.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
