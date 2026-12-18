import java.util.Properties

plugins {
    // AGP 9 compiles Kotlin itself (built-in Kotlin), so there is no
    // org.jetbrains.kotlin.android plugin; the Compose compiler plugin's
    // version pins the Kotlin toolchain.
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.keytrace"
    // Current AndroidX (Compose 1.12, core 1.19) requires compiling against 37.
    // Runtime behaviour follows targetSdk, not this.
    compileSdk = 37

    defaultConfig {
        applicationId = "com.keytrace"
        minSdk = 24
        targetSdk = 36
        versionCode = 5
        versionName = "1.3.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    // NOTE: unitTests.isReturnDefaultValues used to be true here. It was
    // removed deliberately: silently returning defaults for un-mocked
    // framework calls hides real failures in future tests. Tests must provide
    // fakes (see SwipeDictionaryTest.DummyContext) instead.

    testOptions {
        unitTests {
            // Robolectric Compose tests inflate the app's real resources and
            // manifest from the debug variant (J1).
            isIncludeAndroidResources = true
        }
    }

    val keystorePropsFile = rootProject.file("keystore.properties").takeIf { it.exists() }
        ?: rootProject.file("app/keystore.properties").takeIf { it.exists() }

    val keystoreProps = Properties().apply {
        if (keystorePropsFile != null) {
            keystorePropsFile.inputStream().use { stream ->
                load(stream)
            }
        }
    }

    // Store path is resolved once, up front, so the guard below can tell the
    // difference between "no keystore configured" and "configured but broken".
    val storeFilePath: String? = keystoreProps.getProperty("storeFile")
    val resolvedStoreFile: File? = storeFilePath?.let { path ->
        val direct = file(path)
        if (direct.exists()) direct else rootProject.file(path).takeIf { it.exists() }
    }
    val missingCredentials: List<String> =
        listOf("storePassword", "keyAlias", "keyPassword")
            .filter { keystoreProps.getProperty(it).isNullOrBlank() }

    signingConfigs {
        if (resolvedStoreFile != null && missingCredentials.isEmpty()) {
            create("release") {
                storeFile = resolvedStoreFile
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    // ---- Release signing guard --------------------------------------------
    //
    // assembleRelease used to print BUILD SUCCESSFUL while emitting an UNSIGNED
    // APK whenever keystore.properties was missing -- which is exactly how an
    // unsigned release once got as far as a passing verification run. A release
    // that cannot be signed is a failed build, not a quiet fallback.
    //
    // Escape hatch for deliberately unsigned local builds:
    //     ./gradlew assembleRelease -PallowUnsignedRelease
    // It only covers a *missing* keystore.properties. A file that is present but
    // broken always fails, because that is a misconfiguration and never intent.
    val allowUnsignedRelease = providers.gradleProperty("allowUnsignedRelease").isPresent
    // Inspect the resolved task graph rather than raw CLI task names so
    // lifecycle tasks (`build`, `assemble`, `bundle`) and Gradle abbreviations
    // (`aR`, `bR`, `pR`) are all caught. Match only release output/install
    // tasks (`*Release`, `*ReleaseBundle`, `*ReleaseUniversalApk`), not
    // `packageReleaseResources` or `bundleReleaseResources` which
    // `lintVitalRelease` pulls in during CI unit/lint runs.
    val releaseTaskPattern =
        Regex("^(assemble|bundle|package|install).*Release(Bundle|UniversalApk)?$")

    gradle.taskGraph.whenReady {
        val requestedReleaseTask = allTasks.any { task ->
            task.project == project && releaseTaskPattern.matches(task.name)
        }
        if (!requestedReleaseTask) return@whenReady

        val hint = "Recover it from your password manager, or mint a new one with " +
            "keytool -genkeypair -keystore app/release.keystore -storetype PKCS12 " +
            "-alias composekeyboard -keyalg RSA -keysize 4096 -validity 10000"

        when {
            keystorePropsFile == null && allowUnsignedRelease ->
                logger.warn(
                    "WARNING: no keystore.properties; building an UNSIGNED release " +
                        "because -PallowUnsignedRelease was passed. Do not distribute this APK."
                )

            keystorePropsFile == null -> throw GradleException(
                "Release build requested but no keystore.properties was found at " +
                    "${rootProject.file("keystore.properties")} (or app/keystore.properties).\n" +
                    "$hint\nOr pass -PallowUnsignedRelease to build an unsigned APK on purpose."
            )

            storeFilePath.isNullOrBlank() -> throw GradleException(
                "${keystorePropsFile.path} has no storeFile= entry. See keystore.properties.example."
            )

            resolvedStoreFile == null -> throw GradleException(
                "${keystorePropsFile.path} points at storeFile=$storeFilePath, which does not " +
                    "exist (looked in ${project.projectDir} and ${rootProject.projectDir}).\n$hint"
            )

            missingCredentials.isNotEmpty() -> throw GradleException(
                "${keystorePropsFile.path} is missing or has blank: " +
                    "${missingCredentials.joinToString(", ")}. See keystore.properties.example."
            )
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.findByName("release")
        }
    }

    // Single universal APK.
    //
    // ABI splits were removed deliberately. whisper-android ships arm64-v8a
    // only, so armeabi-v7a/x86/x86_64 splits came out byte-identical
    // (~4.3 MB, one shared native library per ABI) — three redundant artifacts
    // for zero benefit.
    // Worse, AGP 8's variant API offers no per-ABI versionCode override, so
    // every split shipped versionCode=3 and Play rejects multi-APK releases
    // with duplicate version codes ("Play handles ordering server-side" is
    // not true; distinct versionCodes are a hard requirement). If splits ever
    // return they need distinct versionCodes via the androidComponents
    // versionCode-override API, plus a universal fallback with the lowest code.
    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "x86_64", "arm64-v8a")
            isUniversalApk = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation("com.github.k2-fsa.sherpa-onnx:sherpa-onnx:v2.0.4")

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.espresso.core)
}

// APKs come out as composekeyboard-<buildType>.apk. AGP 9 removed the legacy
// applicationVariants API that used to rename outputs; archivesName is the
// supported way.
base {
    archivesName.set("keytrace")
}

// Kotlin bytecode matches compileOptions (Java 17); built-in Kotlin derives
// it from there, stated here so a toolchain change cannot drift it silently.
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// Per-ABI version codes for the split APKs. Play and F-Droid both reject
// multi-APK releases with duplicate version codes, so every ABI gets its own:
// base*1000 + 1 (armeabi-v7a), +2 (x86_64), +3 (arm64-v8a — highest, so
// capable devices prefer it). The base follows defaultConfig's versionCode.
androidComponents {
    onVariants(selector().all()) { variant ->
        variant.outputs.forEach { output ->
            val abi = output.filters
                .firstOrNull {
                    it.filterType == com.android.build.api.variant.FilterConfiguration.FilterType.ABI
                }
                ?.identifier
            val bump = when (abi) {
                "armeabi-v7a" -> 1
                "x86_64" -> 2
                "arm64-v8a" -> 3
                else -> 0
            }
            val base = output.versionCode.orNull ?: 5
            output.versionCode.set(base * 1000 + bump)
        }
    }
}
