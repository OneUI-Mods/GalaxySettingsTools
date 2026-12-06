import java.util.Properties

plugins { id("com.android.application") }

val signingProperties = Properties().apply {
    providers.environmentVariable("GALAXY_SETTINGS_SIGNING_PROPERTIES").orNull?.let {
        file(it).reader(Charsets.UTF_8).use(::load)
    }
}

android {
    namespace = "net.ryuya_dev.galaxysettingstools"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    buildToolsVersion = "37.0.0"
    defaultConfig {
        applicationId = "net.ryuya_dev.galaxysettingstools"
        minSdk = 35
        targetSdk = 37
        versionCode = 74
        versionName = "0.1.73"
    }
    buildFeatures { buildConfig = true }
    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    if (!signingProperties.isEmpty) {
        signingConfigs.create("distribution") {
            storeFile = file(requireNotNull(signingProperties.getProperty("storeFile")))
            storePassword = requireNotNull(signingProperties.getProperty("storePassword"))
            keyAlias = requireNotNull(signingProperties.getProperty("keyAlias"))
            keyPassword = requireNotNull(signingProperties.getProperty("keyPassword"))
        }
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("distribution")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("com.google.android.material:material:1.14.0")
    implementation("org.luckypray:dexkit:2.3.0")
    compileOnly("io.github.libxposed:api:102.0.0")
    testImplementation("junit:junit:4.13.2")
}
