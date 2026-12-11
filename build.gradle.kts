import com.android.build.api.variant.BuildConfigField

// Version-catalogue alias for the Android application plugin (versions live in gradle/libs.versions.toml).
plugins {
    alias(libs.plugins.android.application)
}

/**
 * The time of the build, shown on the About screen. A ValueSource is read afresh on every
 * build, so the date stays right even when Gradle reuses a cached configuration.
 */
abstract class BuildTimeSource : ValueSource<Long, ValueSourceParameters.None> {
    override fun obtain(): Long = System.currentTimeMillis()
}

// Standard Android settings: SDK levels, version numbers, Java level and build features.
android {
    namespace = "com.rjw.audioprofile"
    compileSdk = 37

    // minSdk 29 is Android 10. versionName is derived from versionCode, so bump only versionCode.
    defaultConfig {
        applicationId = "com.rjw.audioprofile"
        minSdk = 29
        targetSdk = 37
        versionCode = 26
        versionName = "R1.$versionCode"
    }

    // Release builds are neither minified nor obfuscated, so no keep rules are needed beyond the defaults.
    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    // viewBinding gives typed access to layout views. buildConfig is on so the generated BuildConfig
    // class exists and can carry the BUILD_TIME field added below.
    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
}

// Name the APK after the project and version name (e.g. AudioProfile-R1.26-debug.apk) instead of "app".
// Must come after the android block, which sets versionName.
base {
    archivesName = "${rootProject.name}-${android.defaultConfig.versionName}"
}

// Adds a BUILD_TIME constant to BuildConfig for every variant, taken from BuildTimeSource at build time.
androidComponents {
    val buildTime = providers.of(BuildTimeSource::class) {}
    onVariants { variant ->
        variant.buildConfigFields?.put(
            "BUILD_TIME",
            buildTime.map { BuildConfigField("long", "${it}L", "Build time, in milliseconds since the epoch") },
        )
    }
}

// AndroidX core, AppCompat, Activity and Material Components, from the version catalogue.
dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.material)
}
