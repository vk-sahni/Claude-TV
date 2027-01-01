import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Optional: put storeFile, storePassword, keyAlias and keyPassword in
// keystore.properties to sign releases with your own key. Without it the
// release APK is signed with this machine's debug key, which is enough to sideload.
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "dev.couchside.tv"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.couchside.tv"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "1.1"
        // Set to the address of a Couchside server to build the version people sign in to.
        // Left empty, each person uses their own API key.
        val serverUrl = (project.findProperty("couchsideServerUrl") as String?).orEmpty().trimEnd('/')
        require(serverUrl.isEmpty() || Regex("https://[A-Za-z0-9.:-]+").matches(serverUrl)) { "couchsideServerUrl must be an https address" }
        buildConfigField("String", "SERVER_URL", "\"$serverUrl\"")
    }

    signingConfigs {
        if (!keystoreProps.isEmpty) create("release") {
            storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
            storePassword = keystoreProps.getProperty("storePassword")
            keyAlias = keystoreProps.getProperty("keyAlias")
            keyPassword = keystoreProps.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            // The Anthropic SDK is very large; shrinking keeps the APK TV-sized.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    buildFeatures.buildConfig = true
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging.resources.excludes += setOf(
        "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/DEPENDENCIES", "META-INF/INDEX.LIST",
    )
    testOptions.unitTests.isIncludeAndroidResources = true
    lint.disable += "SetTextI18n"
}

kotlin { jvmToolchain(21); compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }

dependencies {
    implementation("com.anthropic:anthropic-java:3.27.0")
    implementation("io.noties.markwon:core:4.6.2")
    implementation("io.noties.markwon:ext-tables:4.6.2")
    implementation("com.google.zxing:core:3.5.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}
