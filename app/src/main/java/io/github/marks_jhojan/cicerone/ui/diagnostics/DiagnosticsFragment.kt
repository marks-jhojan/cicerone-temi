package io.github.marks_jhojan.cicerone.ui.diagnostics

import android.os.Build
import android.os.Bundle
import android.util.DisplayMetrics
import android.util.Log
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import io.github.marks_jhojan.cicerone.BuildConfig
import io.github.marks_jhojan.cicerone.R
import io.github.marks_jhojan.cicerone.content.Content
import io.github.marks_jhojan.cicerone.pack.Dialogues
import io.github.marks_jhojan.cicerone.pack.PackResult
import io.github.marks_jhojan.cicerone.databinding.FragmentDiagnosticsBinding
import io.github.marks_jhojan.cicerone.robot.RobotController
import io.github.marks_jhojan.cicerone.ui.BaseFragment
import io.github.marks_jhojan.cicerone.ui.RobotStatusAware
import io.github.marks_jhojan.cicerone.ui.TopBar
import io.github.marks_jhojan.cicerone.voice.SpeechInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Modo técnico · diagnóstico (desde Ajustes o por ADB `--es open diag`). Smoke test del mié 21:
 * muestra en pantalla lo mismo que los comandos adb del checklist y permite probar voz y tilt.
 */
class DiagnosticsFragment : BaseFragment(), RobotStatusAware {

    private var _b: FragmentDiagnosticsBinding? = null
    private val b get() = _b!!
    private var topBar: TopBar? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        _b = FragmentDiagnosticsBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        topBar = TopBar(b.topBar, host).also { it.bind(showBack = true) }

        b.btnSpeak.setOnClickListener {
            host.playTap()
            host.say(Content.line(Dialogues.VOICE_TEST).speech, tilt = null)
        }
        b.btnRefresh.setOnClickListener {
            host.playTap()
            render()
        }
        for (angle in intArrayOf(0, 20, 25, 30, 45)) {
            val btn = MaterialButton(requireContext(), null, com.google.android.material.R.attr.materialButtonStyle).apply {
                text = getString(R.string.diag_tilt, angle)
                setAllCaps(false)
                setOnClickListener {
                    host.playTap()
                    host.robot.tilt(angle)
                    render()
                }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                resources.getDimensionPixelSize(R.dimen.btn_h)
            ).apply { marginEnd = resources.getDimensionPixelSize(R.dimen.gap_m) }
            b.tiltRow.addView(btn, lp)
        }

        buildVoiceRow()
        buildMicRow()
        buildSemanticRow()
        buildMoveRow()

        // Muestras de legibilidad a 24 y 28 px "de diseño" (proporcionales al ancho real)
        val dm = realMetrics()
        val k = dm.widthPixels / 1920f
        b.sample24.setTextSize(TypedValue.COMPLEX_UNIT_PX, 24f * k)
        b.sample28.setTextSize(TypedValue.COMPLEX_UNIT_PX, 28f * k)

        render()
    }

    private fun rowButton(row: LinearLayout, label: String, selected: Boolean = false, onClick: () -> Unit) {
        val btn = MaterialButton(requireContext(), null, com.google.android.material.R.attr.materialButtonStyle).apply {
            text = label
            setAllCaps(false)
            backgroundTintList = androidx.core.content.ContextCompat.getColorStateList(
                requireContext(), if (selected) R.color.brand_primary else R.color.bg_surface
            )
            setOnClickListener { host.playTap(); onClick() }
        }
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            resources.getDimensionPixelSize(R.dimen.btn_h)
        ).apply { marginEnd = resources.getDimensionPixelSize(R.dimen.gap_m) }
        row.addView(btn, lp)
    }

    /** Motor de dictado, prueba de micrófono y palabra de activación. */
    private fun buildMicRow() {
        val row = b.micRow
        row.removeAllViews()
        val current = host.config.sttEngine
        SpeechInput.Engine.values().forEach { e ->
            rowButton(row, "Dictado ${e.name}", selected = e == current) {
                host.config.sttEngine = e
                host.speech.engine = e
                buildMicRow()
                render()
            }
        }
        rowButton(row, if (testing) "Escuchando… (toca para terminar)" else "Probar micrófono") {
            if (testing) { host.speech.finishDictation(); return@rowButton }
            if (!host.speech.hasPermission) { host.requestMicPermission(); return@rowButton }
            testing = true
            buildMicRow()
            host.speech.startDictation(object : SpeechInput.DictationListener {
                override fun onListening(engine: String) { toast("Habla ahora ($engine)") }
                override fun onPartial(text: String) { if (_b != null) b.micPartial.text = text }
                override fun onFinal(text: String) {
                    endTest("Transcripción: «$text»")
                    classifyForTest(text)
                }
                override fun onError(message: String) { endTest("Error: $message") }
            })
        }
        val wakeOn = host.config.wakeWordEnabled
        rowButton(row, "«Hola robot» ${if (wakeOn) "ON" else "OFF"}", selected = wakeOn) {
            host.config.wakeWordEnabled = !wakeOn
            buildMicRow()
            render()
        }
    }

    private var testing = false

    /** Interruptor del asistente semántico y autoprueba de paridad con Python (golden.json). */
    private fun buildSemanticRow() {
        val row = b.semanticRow
        row.removeAllViews()
        val on = host.config.semanticEnabled
        rowButton(row, "Semántica ${if (on) "ON" else "OFF"}", selected = on) {
            host.config.semanticEnabled = !on
            if (!on) host.semantic.load { if (_b != null) render(log = false) }
            buildSemanticRow()
            render()
        }
        rowButton(row, "Autoprueba semántica") {
            b.semanticResult.text = "Autoprueba en curso…"
            viewLifecycleOwner.lifecycleScope.launch {
                val r = withContext(Dispatchers.Default) { runCatching { host.semantic.selfTest() }.getOrElse { "Error: ${it.message}" } }
                if (_b != null) b.semanticResult.text = "Autoprueba: $r"
            }
        }
    }

    private fun classifyForTest(text: String) {
        if (!host.semantic.isReady) return
        viewLifecycleOwner.lifecycleScope.launch {
            val r = withContext(Dispatchers.Default) { runCatching { host.semantic.classify(text) }.getOrNull() }
            if (_b != null && r != null) b.semanticResult.text = "Semántica: ${r.summary()}"
        }
    }

    private fun endTest(msg: String) {
        testing = false
        if (_b == null) return
        b.micPartial.text = msg
        buildMicRow()
        render()
    }

    private fun buildMoveRow() {
        val row = b.moveRow
        row.removeAllViews()
        rowButton(row, "Sígueme") { toast(host.robot.followMe()); render() }
        rowButton(row, "Detener") { toast(host.robot.stopMoving()); render() }
        rowButton(row, "Apagar «Hey temi»") { toast(host.robot.setTemiWakeupDisabled(true)); render() }
        rowButton(row, "Devolver «Hey temi»") {
            toast(host.robot.setTemiWakeupDisabled(false, force = true))
            host.config.temiWakeupPendingRestore = false
            render()
        }
    }

    private fun toast(msg: String) {
        android.widget.Toast.makeText(requireContext(), msg, android.widget.Toast.LENGTH_LONG).show()
    }

    /** Selector del motor de voz + prueba de Kiosk. Se guarda en SharedPreferences. */
    private fun buildVoiceRow() {
        val row = b.voiceRow
        row.removeAllViews()
        val current = host.config.voiceMode
        fun add(label: String, selected: Boolean, onClick: () -> Unit) {
            val btn = MaterialButton(requireContext(), null, com.google.android.material.R.attr.materialButtonStyle).apply {
                text = label
                setAllCaps(false)
                backgroundTintList = androidx.core.content.ContextCompat.getColorStateList(
                    requireContext(), if (selected) R.color.brand_primary else R.color.bg_surface
                )
                setOnClickListener { host.playTap(); onClick() }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                resources.getDimensionPixelSize(R.dimen.btn_h)
            ).apply { marginEnd = resources.getDimensionPixelSize(R.dimen.gap_m) }
            row.addView(btn, lp)
        }
        RobotController.VoiceMode.values().forEach { mode ->
            add("Voz ${mode.name}", selected = mode == current) {
                host.config.voiceMode = mode
                host.robot.voiceMode = mode
                buildVoiceRow()
                render()
            }
        }
        add("Pedir Kiosk", selected = false) {
            val r = host.robot.requestKiosk()
            android.widget.Toast.makeText(requireContext(), r, android.widget.Toast.LENGTH_LONG).show()
            render()
        }
    }

    override fun onRobotStatus(ready: Boolean) {
        topBar?.setStatus(ready)
        if (_b != null) render()
    }

    private fun render(log: Boolean = true) {
        val report = buildReport()
        b.infoText.text = report
        if (log) report.lines().forEach { Log.i(LOG_TAG, it) }
    }

    // El nivel del micrófono cambia solo: se refresca el informe cada 1,5 s mientras está visible
    private val ticker = object : Runnable {
        override fun run() {
            if (_b == null) return
            render(log = false)
            b.root.postDelayed(this, 1_500L)
        }
    }

    override fun onResume() {
        super.onResume()
        _b?.root?.postDelayed(ticker, 1_500L)
    }

    override fun onPause() {
        _b?.root?.removeCallbacks(ticker)
        if (testing) {
            host.speech.cancelDictation()
            testing = false
        }
        super.onPause()
    }

    private fun buildReport(): String {
        val dm = realMetrics()
        val cfg = resources.configuration
        val pm = requireContext().packageManager
        @Suppress("DEPRECATION")
        val temiPkgs = runCatching { pm.getInstalledPackages(0) }.getOrDefault(emptyList())
            .filter { p ->
                val n = p.packageName.lowercase()
                ("temi" in n || "teamy" in n || "roboteam" in n) && n != BuildConfig.APPLICATION_ID
            }
            .sortedBy { it.packageName }

        return buildString {
            appendLine("== PANTALLA ==")
            appendLine("resolución real   : ${dm.widthPixels} × ${dm.heightPixels} px")
            appendLine("densityDpi        : ${dm.densityDpi}  (density ${dm.density})")
            appendLine("ancho / sw        : ${cfg.screenWidthDp} dp / ${cfg.smallestScreenWidthDp} dp")
            appendLine("bucket de dimens  : ${getString(R.string.dimens_bucket)}")
            appendLine("fontScale         : ${cfg.fontScale}")
            appendLine()
            appendLine("== SISTEMA ==")
            appendLine("Android API       : ${Build.VERSION.SDK_INT} (${Build.VERSION.RELEASE})")
            appendLine("modelo            : ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("app               : ${BuildConfig.VERSION_NAME} · Temi SDK 1.134.1")
            appendLine()
            appendLine("== ROBOT ==")
            appendLine("onRobotReady      : ${host.robot.isReady}")
            appendLine("último tilt       : ${host.robot.lastTilt ?: "-"}")
            appendLine("modo de voz       : ${host.robot.voiceMode}${if (host.robot.temiVoiceFailed) " (Temi falló → Android)" else ""}")
            appendLine("motor última frase: ${host.robot.lastEngine}")
            appendLine("TTS Android       : ${host.robot.androidTtsInfo}")
            appendLine("último estado TTS : ${host.robot.lastTtsStatus}")
            appendLine("último error SDK  : ${host.robot.lastSdkError}")
            appendLine("app Kiosk         : ${host.robot.isSelectedKiosk() ?: "-"}")
            appendLine()
            appendLine("== VOZ → TEXTO (micrófono) ==")
            val sp = host.speech
            appendLine("permiso micrófono : ${if (sp.hasPermission) "concedido" else "NO (adb shell pm grant ${BuildConfig.APPLICATION_ID} android.permission.RECORD_AUDIO)"}")
            appendLine("modelo Vosk       : ${host.voskModels.state} · ${host.voskModels.detail}")
            appendLine("reconocedor Android: ${if (sp.androidAvailable) "disponible" else "no instalado"}")
            appendLine("motor de dictado  : ${sp.engine} · último usado: ${sp.lastEngineUsed}")
            appendLine("micrófono         : ${sp.micStatus} · pico 3 s: ${"%.2f".format(sp.recentPeak)}${if (sp.micStatus.startsWith("abierto") && sp.recentPeak < 0.005f) " (¿mudo? otro proceso puede tener el micrófono)" else ""}")
            appendLine("«Hola robot»      : ${if (host.config.wakeWordEnabled) "activo" else "apagado"} · detecciones: ${sp.wakeCount}")
            appendLine("última transcripción: ${sp.lastTranscript}")
            appendLine("último error voz  : ${sp.lastError}")
            appendLine("«Hey temi» launcher: ${when (host.robot.isTemiWakeupDisabled()) { true -> "apagado"; false -> "activo"; null -> "-" }}${if (host.robot.wakeupDisabledByUs) " (lo apagó esta app)" else ""}")
            val am = requireContext().getSystemService(android.media.AudioManager::class.java)
            if (am != null) {
                val m = android.media.AudioManager.STREAM_MUSIC
                appendLine("volumen MUSIC     : ${am.getStreamVolume(m)} / ${am.getStreamMaxVolume(m)}")
            }
            appendLine()
            appendLine("== PAQUETE DE CONTENIDO ==")
            appendLine("elegido           : ${host.config.packId}")
            when (val s = Content.status) {
                is PackResult.Ok -> {
                    val m = s.pack.meta
                    appendLine("estado            : OK · ${m.name} v${m.version}")
                    appendLine("contenido         : ${s.pack.facts.size} datos · ${s.pack.topics.size} temas · " +
                        "${s.pack.map?.destinations?.size ?: 0} destinos")
                    s.warnings.forEach { appendLine("aviso             : $it") }
                }
                is PackResult.Invalid -> {
                    appendLine("estado            : NO CARGÓ (${s.errors.size} errores)")
                    s.errors.forEach { appendLine("error             : $it") }
                }
                null -> appendLine("estado            : sin cargar")
            }
            appendLine()
            val sem = host.semantic
            appendLine("== ASISTENTE SEMÁNTICO ==")
            appendLine("activo            : ${if (host.config.semanticEnabled) "sí" else "no (solo reglas)"}")
            appendLine("estado            : ${sem.state} · ${sem.detail}")
            appendLine("intenciones       : v${sem.kb.version} · ${sem.kb.intents.size} intenciones · ${sem.kbSource}")
            appendLine("umbral / margen   : τ ${sem.kb.tau} · δ ${sem.kb.delta}")
            if (sem.kb.warnings.isNotEmpty()) appendLine("avisos de la base : ${sem.kb.warnings.joinToString("; ")}")
            appendLine("última pregunta   : ${sem.lastResult?.summary() ?: "-"}")
            appendLine()
            appendLine("== PAQUETES TEMI (launcher) ==")
            if (temiPkgs.isEmpty()) appendLine("ninguno (¿no es un Temi?)")
            temiPkgs.forEach { p ->
                appendLine("${p.packageName}  v${p.versionName}  (${PackageInfoCompat.getLongVersionCode(p)})")
            }
            appendLine()
            appendLine("== ÚLTIMOS TOQUES (duración y fin del gesto) ==")
            val touches = host.recentTouches
            if (touches.isEmpty()) appendLine("sin registros")
            touches.forEach { appendLine(it) }
        }.trimEnd()
    }

    private fun realMetrics(): DisplayMetrics = DisplayMetrics().also {
        @Suppress("DEPRECATION")
        requireActivity().windowManager.defaultDisplay.getRealMetrics(it)
    }

    override fun onDestroyView() {
        b.root.removeCallbacks(ticker)
        topBar = null
        _b = null
        super.onDestroyView()
    }

    private companion object {
        const val LOG_TAG = "CiceroneDiag"
    }
}
