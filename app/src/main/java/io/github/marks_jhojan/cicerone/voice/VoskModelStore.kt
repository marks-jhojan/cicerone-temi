package io.github.marks_jhojan.cicerone.voice

import android.content.Context
import android.content.res.AssetManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.vosk.Model
import java.io.File

/**
 * Modelo de voz de Vosk en español (vosk-model-small-es-0.42).
 *
 * Gradle lo deja en assets/vosk-es (tarea downloadVoskModel). Vosk necesita leerlo desde el
 * sistema de archivos, así que al primer arranque se copia a filesDir/vosk-es (~58 MB).
 *
 * Garantías (corrección del 5 nov 2026, error «Failed to create a model» en el Temi):
 *  - Una sola preparación a la vez: el estado pasa a PREPARING en el hilo principal ANTES de
 *    lanzar la corrutina, así una segunda llamada a [load] espera en vez de copiar en paralelo
 *    sobre la misma carpeta temporal.
 *  - La copia se valida con un sello (.installed = versión|archivos|bytes) escrito al final.
 *    Si el sello no cuadra con lo que hay en disco, se recopia.
 *  - Si Vosk no puede abrir un modelo ya instalado, se borra y se recopia una vez.
 *  - Tras un ERROR, la siguiente llamada a [load] reintenta (antes quedaba en ERROR para siempre).
 */
class VoskModelStore(context: Context) {

    enum class State { IDLE, PREPARING, COPYING, LOADING, READY, MISSING, ERROR }

    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @Volatile var state: State = State.IDLE
        private set
    @Volatile var detail: String = "-"
        private set
    @Volatile var model: Model? = null
        private set

    private val waiters = mutableListOf<(Model?) -> Unit>()

    /** Carga (una sola vez) y avisa en el hilo principal. Llamar siempre desde el hilo principal. */
    fun load(onReady: (Model?) -> Unit) {
        when (state) {
            State.READY -> { onReady(model); return }
            State.MISSING -> { onReady(null); return }
            State.PREPARING, State.COPYING, State.LOADING -> { waiters += onReady; return }
            State.IDLE, State.ERROR -> waiters += onReady
        }
        state = State.PREPARING          // síncrono: cierra la carrera entre llamadas seguidas
        detail = "preparando…"
        scope.launch {
            val m = withContext(Dispatchers.IO) { runCatching { prepare() } }
                .onFailure {
                    Log.e(TAG, "Modelo Vosk no disponible", it)
                    if (state != State.MISSING) {
                        state = State.ERROR
                        detail = it.message ?: it.javaClass.simpleName
                    }
                }.getOrNull()
            model = m
            if (m != null) state = State.READY
            val list = waiters.toList()
            waiters.clear()
            list.forEach { it(m) }
        }
    }

    private fun prepare(): Model {
        val assets = app.assets
        val bundled = runCatching {
            assets.open("$ASSET_DIR/version.txt").bufferedReader().use { it.readText().trim() }
        }.getOrNull()
        if (bundled == null) {
            state = State.MISSING
            detail = "el APK no trae assets/$ASSET_DIR (compilar con la tarea downloadVoskModel)"
            error(detail)
        }
        val target = File(app.filesDir, ASSET_DIR)

        var copiedNow = false
        if (!isInstalled(target, bundled)) {
            Log.w(TAG, "Modelo ausente o incompleto en ${target.absolutePath}: ${describe(target)}")
            install(assets, bundled, target)
            copiedNow = true
        }
        return try {
            open(target, bundled)
        } catch (e: Exception) {
            if (copiedNow) throw e
            // El sello cuadraba pero Vosk no lo abre: recopiar una vez
            Log.w(TAG, "Vosk no abrió el modelo instalado (${e.message}); se recopia", e)
            install(assets, bundled, target)
            open(target, bundled)
        }
    }

    private fun open(target: File, bundled: String): Model {
        state = State.LOADING
        detail = "cargando $bundled…"
        val t0 = System.currentTimeMillis()
        val m = try {
            Model(target.absolutePath)
        } catch (e: Exception) {
            throw IllegalStateException("${e.message} · ${describe(target)}", e)
        }
        detail = "$bundled · cargado en ${System.currentTimeMillis() - t0} ms"
        Log.i(TAG, detail)
        return m
    }

    private fun install(assets: AssetManager, bundled: String, target: File) {
        state = State.COPYING
        detail = "copiando $bundled…"
        val t0 = System.currentTimeMillis()
        // Copia a una carpeta temporal y renombra: un corte a medias no deja un modelo roto
        val tmp = File(app.filesDir, "$ASSET_DIR.tmp")
        tmp.deleteRecursively()
        val stats = Stats()
        copyAssetDir(assets, ASSET_DIR, tmp, stats)
        check(File(tmp, "am/final.mdl").length() > 0) { "copia incompleta: falta am/final.mdl" }
        target.deleteRecursively()
        check(tmp.renameTo(target)) { "no se pudo renombrar ${tmp.name}" }
        // El sello va al final: si existe, la copia terminó
        File(target, STAMP).writeText("$bundled|${stats.files}|${stats.bytes}")
        Log.i(TAG, "Modelo copiado: ${stats.files} archivos, ${stats.bytes / 1024} KB en " +
                "${System.currentTimeMillis() - t0} ms")
    }

    private fun isInstalled(target: File, bundled: String): Boolean {
        val stamp = File(target, STAMP)
        if (!stamp.isFile) return false
        val parts = stamp.readText().trim().split('|')
        if (parts.size != 3 || parts[0] != bundled) return false
        val (files, bytes) = measure(target)
        return files == parts[1].toIntOrNull() && bytes == parts[2].toLongOrNull()
    }

    /** Archivos y bytes del modelo en disco, sin contar el sello. */
    private fun measure(dir: File): Pair<Int, Long> {
        var files = 0
        var bytes = 0L
        dir.walkTopDown().filter { it.isFile && it.name != STAMP }.forEach { files++; bytes += it.length() }
        return files to bytes
    }

    private fun describe(dir: File): String =
        if (!dir.exists()) "carpeta inexistente"
        else measure(dir).let { (f, b) -> "$f archivos, ${b / 1024} KB en disco" }

    private class Stats { var files = 0; var bytes = 0L }

    private fun copyAssetDir(assets: AssetManager, path: String, dest: File, stats: Stats) {
        val children = assets.list(path).orEmpty()
        if (children.isEmpty()) {
            dest.parentFile?.mkdirs()
            val n = assets.open(path).use { input -> dest.outputStream().use { input.copyTo(it) } }
            stats.files++
            stats.bytes += n
            return
        }
        dest.mkdirs()
        children.forEach { copyAssetDir(assets, "$path/$it", File(dest, it), stats) }
    }

    companion object {
        private const val TAG = "CiceroneVoice"
        private const val STAMP = ".installed"
        const val ASSET_DIR = "vosk-es"
    }
}
