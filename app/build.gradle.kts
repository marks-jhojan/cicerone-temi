import java.net.URI

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "io.github.marks_jhojan.cicerone"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.marks_jhojan.cicerone"
        minSdk = 23
        // Temi exige targetSdk 28 para sus servicios del sistema
        targetSdk = 28
        versionCode = 200
        versionName = "2.0.0-dev"

        // Temi V3 es arm64 (RK3399). x86_64 solo para el emulador. Reduce el APK (libvosk por ABI).
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    androidResources {
        // El modelo ONNX (~120 MB) ya está cuantizado: comprimirlo solo alarga la copia del primer arranque
        noCompress += "onnx"
    }

    lint {
        // targetSdk 28 es un requisito del robot, no un descuido
        disable += setOf("ExpiredTargetSdkVersion", "OldTargetApi")
        abortOnError = false
    }
}

dependencies {
    implementation(libs.temi.sdk)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.fragment.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)

    // Servidor de IA (Ajustes / Chat, lun 26 - mar 27)
    implementation(libs.okhttp)
    implementation(libs.gson)

    // Animaciones de las 3 áreas (jue 22)
    implementation(libs.lottie)

    // Voz → texto offline: palabra de activación «Hola robot» y dictado (mié 28 oct)
    implementation(libs.vosk.android) {
        artifact { type = "aar" }
        isTransitive = false
    }
    implementation(libs.jna) { artifact { type = "aar" } }

    // Búsqueda semántica 100 % local (Fase B, 10 nov): Sentence Transformers exportado a ONNX INT8
    implementation(libs.onnxruntime.android)

    testImplementation(libs.junit)
}

// ---------------------------------------------------------------------------------------------
// Recursos que se descargan una sola vez en la máquina que compila (no viven en Git).
// ---------------------------------------------------------------------------------------------

/**
 * Modelo de reconocimiento de voz en español (Vosk small, ~39 MB, licencia Apache 2.0).
 * Se descomprime en assets/vosk-es; en el robot se copia a almacenamiento interno al primer arranque.
 */
val voskModelName = "vosk-model-small-es-0.42"
val voskAssetsDir = file("src/main/assets/vosk-es")
val downloadVoskModel by tasks.registering {
    group = "cicerone"
    description = "Descarga y descomprime $voskModelName en src/main/assets/vosk-es"
    val marker = File(voskAssetsDir, "am/final.mdl")
    outputs.dir(voskAssetsDir)
    onlyIf { !marker.exists() }
    doLast {
        val zip = layout.buildDirectory.file("downloads/$voskModelName.zip").get().asFile
        zip.parentFile.mkdirs()
        if (!zip.exists() || zip.length() < 1_000_000) {
            logger.lifecycle("Descargando $voskModelName …")
            URI("https://alphacephei.com/vosk/models/$voskModelName.zip").toURL().openStream().use { input ->
                zip.outputStream().use { input.copyTo(it) }
            }
        }
        project.delete(voskAssetsDir)
        project.copy {
            from(project.zipTree(zip))
            into(voskAssetsDir)
            includeEmptyDirs = false
            // Quita la carpeta raíz del zip (vosk-model-small-es-0.42/…)
            eachFile { relativePath = RelativePath(true, *relativePath.segments.drop(1).toTypedArray()) }
        }
        check(marker.exists()) { "El modelo Vosk no quedó en $voskAssetsDir" }
        // Versión del modelo: la app re-copia el modelo al robot si cambia
        File(voskAssetsDir, "version.txt").writeText(voskModelName)
    }
}

/**
 * Modelo semántico (paraphrase-multilingual-MiniLM-L12-v2 en ONNX INT8, ~113 MB, Apache 2.0) y su
 * tokenizador. Pesan más de lo que GitHub acepta en Git, así que viven en un Release del repo.
 * Si no se pueden descargar (sin internet), la app compila igual: el asistente responde solo con
 * reglas y Diagnósticos lo indica. Alternativa: python tools/export_model.py
 */
val semanticModelUrl = "https://github.com/marks-jhojan/cicerone-temi/releases/download/model-v1/cicerone-semantic-model.zip"
val semanticAssetsDir = file("src/main/assets/semantic")
val downloadSemanticModel by tasks.registering {
    group = "cicerone"
    description = "Descarga model.onnx y tokenizer.json del Release model-v1 en src/main/assets/semantic"
    val model = File(semanticAssetsDir, "model.onnx")
    val tokenizer = File(semanticAssetsDir, "tokenizer.json")
    onlyIf { !model.exists() || !tokenizer.exists() }
    doLast {
        val zip = layout.buildDirectory.file("downloads/cicerone-semantic-model.zip").get().asFile
        zip.parentFile.mkdirs()
        try {
            if (!zip.exists() || zip.length() < 1_000_000) {
                logger.lifecycle("Descargando el modelo semántico …")
                URI(semanticModelUrl).toURL().openStream().use { input -> zip.outputStream().use { input.copyTo(it) } }
            }
            project.copy {
                from(project.zipTree(zip)) { include("model.onnx", "tokenizer.json") }
                into(semanticAssetsDir)
            }
        } catch (e: Exception) {
            logger.warn("No se pudo descargar el modelo semántico ($e). La app funcionará solo con reglas; " +
                "descárgalo a mano del Release model-v1 o corre tools/export_model.py.")
        }
    }
}

tasks.named("preBuild") { dependsOn(downloadVoskModel, downloadSemanticModel) }

// Las pruebas unitarias corren en cada APK de debug: si el paquete de ejemplo deja de validar o una
// pregunta frecuente deja de reconocerse, el APK no se genera.
afterEvaluate {
    tasks.named("assembleDebug") { dependsOn("testDebugUnitTest") }
}
