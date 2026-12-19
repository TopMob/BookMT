import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.TopMob.bookmt"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.TopMob.bookmt"
        minSdk = 24
        targetSdk = 36
        versionCode = 2
        versionName = "1.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets["main"].assets.srcDir(rootProject.file(".tts-cache/assets"))
    sourceSets["androidTest"].assets.srcDir("schemas")
    androidResources { noCompress += listOf("onnx", "bin") }

    // Both UI languages must be installed for the in-app language switcher.
    bundle {
        language {
            enableSplit = false
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/DEPENDENCIES"
        }
    }
}

// Keep the Kotlin bytecode target aligned with the Java compileOptions above.
kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_11
    }
}

// Room annotation-processor arguments (top-level KSP extension).
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.incremental", "true")
}

dependencies {
    implementation(files(rootProject.file(".tts-cache/sherpa-onnx-1.13.8-slim.aar")))
    implementation(libs.onnxruntime.android)
    // AndroidX core
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.splashscreen)

    // Lifecycle
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    // Compose
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)

    // DI - Hilt
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)

    // Room
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // DataStore
    implementation(libs.androidx.datastore.preferences)

    // Coroutines
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.core)

    // Image loading (book covers)
    implementation(libs.coil.compose)

    // Archive extraction for local offline TTS model imports (.tar.bz2/.tar.gz/.tar/.zip)
    implementation(libs.commons.compress)

    // Offline PDF metadata, outline, text extraction, and password decryption
    implementation(libs.pdfbox.android) {
        // Only standard password protection is supported. PDFBox's certificate handler
        // pulls in Bouncy Castle, including network trust managers unused by BookMT.
        exclude(group = "org.bouncycastle")
    }

    // Unit testing
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.mockk)
    testImplementation(libs.room.testing)

    // Keep the tested APK and Espresso on the same transitive runtime.
    constraints {
        debugImplementation("androidx.concurrent:concurrent-futures:1.2.0")
    }

    // Instrumented testing
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)

    // Debug
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

val verifyBundledTts by tasks.registering {
    doLast {
        val model = rootProject.file(".tts-cache/assets/tts/teratts")
        val requiredFiles = listOf(
            ".ready",
            "revision.txt",
            "unicode_indexer.bin",
            "models/duration_predictor.onnx",
            "models/text_encoder.onnx",
            "models/sampler_distilled_cfg3_8step.onnx",
            "models/vocoder.onnx",
            "styles/ru_f1/style_ttl.bin",
            "styles/ru_f1/style_dp.bin",
            "styles/ru_m1/style_ttl.bin",
            "styles/ru_m1/style_dp.bin",
            "styles/ru_f2/style_ttl.bin",
            "styles/ru_f2/style_dp.bin",
            "styles/ru_m5/style_ttl.bin",
            "styles/ru_m5/style_dp.bin",
            "silero/context.onnx",
            "silero/word.onnx",
            "silero/tokens.bin",
            "silero/ngrams.bin",
            "silero/forms.bin",
            "silero/exceptions.bin",
            "silero/phrases.bin",
            "ruaccent/dictionary/accents.bin",
            "ruaccent/dictionary/yo_words.bin",
            "ruaccent/nn/nn_accent/model.onnx",
            "ruaccent/nn/nn_accent/vocab.txt",
        )
        val narrationStyles = listOf("ru_f1/f115", "ru_f2/f2ext3", "ru_m5/m512")
        check(
            requiredFiles.all { model.resolve(it).isFile && model.resolve(it).length() > 0 } &&
                narrationStyles.all { name ->
                    val folder = model.resolve("styles/$name")
                    folder.resolve("style_ttl.bin").length() == 50L * 256 * 4 &&
                        folder.resolve("style_sampler.bin").length() == 50L * 256 * 4 &&
                        folder.resolve("style_dp.bin").length() == 8L * 16 * 4
                } &&
                rootProject.file(".tts-cache/sherpa-onnx-1.13.8-slim.aar").isFile,
        ) {
            "Bundled TeraTTSv2 voices missing. Run: python tools/prepare_tts.py (development only)."
        }
    }
}
tasks.named("preBuild").configure { dependsOn(verifyBundledTts) }
