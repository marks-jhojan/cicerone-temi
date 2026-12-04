package io.github.marks_jhojan.cicerone

import io.github.marks_jhojan.cicerone.net.Weather
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.commit
import io.github.marks_jhojan.cicerone.assistant.ChatLine
import io.github.marks_jhojan.cicerone.config.ConfigManager
import io.github.marks_jhojan.cicerone.content.Content
import io.github.marks_jhojan.cicerone.content.Script
import io.github.marks_jhojan.cicerone.core.IdleTimer
import io.github.marks_jhojan.cicerone.core.SoundFx
import io.github.marks_jhojan.cicerone.databinding.ActivityMainBinding
import io.github.marks_jhojan.cicerone.net.LlmClient
import io.github.marks_jhojan.cicerone.pack.PackRepository
import io.github.marks_jhojan.cicerone.pack.PackResult
import io.github.marks_jhojan.cicerone.pack.Spoken
import io.github.marks_jhojan.cicerone.assistant.LocalBrain
import io.github.marks_jhojan.cicerone.robot.RobotController
import io.github.marks_jhojan.cicerone.semantic.SemanticBrain
import io.github.marks_jhojan.cicerone.ui.PinDialog
import io.github.marks_jhojan.cicerone.ui.RobotStatusAware
import io.github.marks_jhojan.cicerone.ui.VoiceAware
import io.github.marks_jhojan.cicerone.ui.chat.ChatFragment
import io.github.marks_jhojan.cicerone.ui.directions.DirectionsFragment
import io.github.marks_jhojan.cicerone.ui.diagnostics.DiagnosticsFragment
import io.github.marks_jhojan.cicerone.ui.menu.MenuFragment
import io.github.marks_jhojan.cicerone.ui.settings.SettingsFragment
import io.github.marks_jhojan.cicerone.ui.standby.StandbyFragment
import io.github.marks_jhojan.cicerone.voice.SpeechInput
import io.github.marks_jhojan.cicerone.voice.VoskModelStore

/**
 * Activity única. Centraliza lo que no debe duplicarse por pantalla:
 * ciclo de vida del SDK, temporizador de inactividad, subtítulos, navegación y acceso técnico.
 */
class MainActivity : AppCompatActivity(), RobotController.Listener {

    private lateinit var binding: ActivityMainBinding
    lateinit var robot: RobotController
        private set
    lateinit var config: ConfigManager
        private set
    lateinit var llm: LlmClient
        private set
    private lateinit var idleTimer: IdleTimer
    private lateinit var sound: SoundFx

    /** Micrófono: «Hola robot» + dictado (28 oct). */
    lateinit var speech: SpeechInput
        private set
    lateinit var voskModels: VoskModelStore
        private set

    /** Asistente semántico local (embeddings ONNX, 10 nov). Se carga en segundo plano. */
    lateinit var semantic: SemanticBrain
        private set
    private var tone: ToneGenerator? = null

    /** Conversación con el asistente; se borra al volver a reposo (nuevo visitante). */
    val conversation = mutableListOf<ChatLine>()

    val isSpeaking: Boolean get() = speaking
    private var resumed = false
    private val resumeWake = Runnable { updateWakeWord() }

    // La inactividad se pausa mientras Temi habla o mientras se espera al servidor
    private var speaking = false
    private var busy = false

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    // Registro de los últimos toques (duración y cómo terminaron) para el modo técnico
    private var touchDownAt = 0L
    private val touchLog = ArrayDeque<String>()
    val recentTouches: List<String> get() = touchLog.toList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        config = ConfigManager(this)
        // Cambio de paquete por ADB: --es pack <id> (se guarda y se usa desde este arranque)
        intent?.getStringExtra(EXTRA_PACK)?.let { config.packId = it; intent.removeExtra(EXTRA_PACK) }
        // Contenido: paquete `core` + el paquete elegido en Ajustes (assets/packs). Si no carga, la app
        // arranca igual y Diagnósticos muestra los errores.
        Content.set(PackRepository.load(config.packId) { path ->
            runCatching { assets.open(path).bufferedReader().use { it.readText() } }.getOrNull()
        })
        when (val s = Content.status) {
            is PackResult.Ok -> s.warnings.forEach { Log.w(PACK_TAG, it) }
            is PackResult.Invalid -> Log.e(PACK_TAG, "Paquete «${config.packId}» inválido: ${s.errors.joinToString("; ")}")
            null -> Unit
        }
        llm = LlmClient(config)
        semantic = SemanticBrain(this)
        robot = RobotController(applicationContext).also {
            it.listener = this
            it.voiceMode = config.voiceMode
            // Frases fijas del guion + respuestas de texto de la base JSON y de las preguntas frecuentes
            it.precache((Script.FIXED_LINES + semantic.kb.speechLines + semantic.faq.speechLines).distinct())
        }
        idleTimer = IdleTimer(IDLE_TIMEOUT_MS) { goToStandby() }
        sound = SoundFx(this)
        voskModels = VoskModelStore(this)
        speech = SpeechInput(this, voskModels).also { it.engine = config.sttEngine }
        tone = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 70) }.getOrNull()
        // El modelo de voz se prepara en segundo plano desde el arranque (la 1.ª vez copia ~50 MB)
        voskModels.load { updateWakeWord() }
        if (config.semanticEnabled) semantic.load()
        // Clima del lugar del paquete para «¿qué clima hace?» (Open-Meteo; sin internet, el robot lo dice)
        Content.pack?.meta?.place?.let { Weather.init(it.latitude, it.longitude) }
        LocalBrain.weather = Weather
        handler.postDelayed(weatherTick, Weather.REFRESH_MS)
        if (!speech.hasPermission) requestMicPermission()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (supportFragmentManager.backStackEntryCount > 0) {
                    supportFragmentManager.popBackStack()
                } else if (currentFragment() !is StandbyFragment) {
                    goToStandby()
                }
            }
        })

        // El temporizador de inactividad corre solo en pantallas de visitante
        supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentResumed(fm: FragmentManager, f: Fragment) {
                    if (f.parentFragment != null) return
                    if (f is StandbyFragment || f is DiagnosticsFragment || f is SettingsFragment) idleTimer.stop()
                    else if (!idleTimer.isRunning) idleTimer.start()
                    updateWakeWord()
                }
            },
            false
        )

        if (savedInstanceState == null) {
            showRoot(StandbyFragment())
            handleLaunchIntent(intent)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // Otro paquete con la app abierta: se recrea la Activity para cargarlo desde cero
        if (intent.getStringExtra(EXTRA_PACK) != null) {
            recreate()
            return
        }
        handleLaunchIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        robot.start(this)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        enterImmersive()
        updateWakeWord()
        applyTemiWakeup()
    }

    override fun onPause() {
        resumed = false
        speech.cancelDictation()
        updateWakeWord()
        applyTemiWakeup()
        super.onPause()
    }

    override fun onStop() {
        robot.stop()
        super.onStop()
    }

    private val weatherTick: Runnable = object : Runnable {
        override fun run() {
            Weather.refresh()
            handler.postDelayed(this, Weather.REFRESH_MS)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(weatherTick)
        idleTimer.stop()
        speech.release()
        tone?.release()
        robot.release()
        sound.release()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enterImmersive()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                idleTimer.kick()
                touchDownAt = SystemClock.uptimeMillis()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val ms = SystemClock.uptimeMillis() - touchDownAt
                val how = if (ev.actionMasked == MotionEvent.ACTION_UP) "UP" else "CANCEL"
                val line = "toque ${ms} ms → $how (${ev.x.toInt()}, ${ev.y.toInt()})"
                touchLog.addLast(line)
                while (touchLog.size > TOUCH_LOG_SIZE) touchLog.removeFirst()
                Log.d(TOUCH_TAG, line)
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    // ---------- Acciones que usan las pantallas ----------

    fun playTap() = sound.tap()

    /** Orden del guion: sonido → inclinación → locución. */
    fun say(text: String, tilt: Int?) {
        tilt?.let { robot.tilt(it) }
        robot.speak(text)
    }

    fun say(line: Spoken) = say(line.speech, line.tilt)

    /** Toque en una opción: sonido + guion + navegación. */
    fun open(line: Spoken, destination: Fragment) {
        playTap()
        say(line.speech, line.tilt)
        navigate(destination)
    }

    fun leaveStandby() {
        playTap()
        showRoot(MenuFragment())
        say(Content.randomGreeting(), Content.greetingTilt)
    }

    fun goToStandby() {
        robot.stopSpeaking()
        speech.cancelDictation()
        robot.tilt(Content.standbyTilt)
        conversation.clear()
        showRoot(StandbyFragment())
    }

    // ---------- Voz: «Hola robot» ----------

    /** Tono corto que avisa "ya te escucho". */
    fun playListenCue() {
        runCatching { tone?.startTone(ToneGenerator.TONE_PROP_ACK, 150) }
    }

    fun requestMicPermission() {
        ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            val ok = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
            Log.i(RobotController.TAG, "Permiso de micrófono: ${if (ok) "concedido" else "denegado"}")
            updateWakeWord()
        }
    }

    /**
     * «Hola robot» escucha solo en pantallas de visitante, con la app al frente, mientras Temi no
     * habla (si no, se oiría a sí mismo) y fuera del dictado. Se llama ante cualquier cambio de estado.
     */
    fun updateWakeWord() {
        handler.removeCallbacks(resumeWake)
        val f = currentFragment()
        val visitorScreen = f != null && f !is SettingsFragment && f !is DiagnosticsFragment
        val should = config.wakeWordEnabled && resumed && visitorScreen && !speaking && speech.hasPermission
        if (should) speech.startWakeWord(::onWakeWord) else speech.stopWakeWord()
    }

    private fun onWakeWord() {
        Log.i(RobotController.TAG, "«Hola robot»")
        idleTimer.kick()
        robot.tilt(Content.greetingTilt)
        when (val f = currentFragment()) {
            is VoiceAware -> f.onWakeWord()
            is StandbyFragment -> {
                showRoot(MenuFragment())
                navigate(ChatFragment.newInstance(listenNow = true))
            }
            else -> navigate(ChatFragment.newInstance(listenNow = true))
        }
    }

    /**
     * «Hey temi» del launcher: apagado mientras la app está al frente y «Hola robot» activo; se devuelve
     * al salir (por diseño: nunca queda deshabilitado). Solo lo permite el SDK a la app Kiosk.
     */
    private fun applyTemiWakeup() {
        if (!robot.isReady) return
        val foreground = resumed && config.wakeWordEnabled
        if (foreground) {
            val r = robot.setTemiWakeupDisabled(true)
            if (robot.wakeupDisabledByUs) config.temiWakeupPendingRestore = true
            Log.i(RobotController.TAG, "Hey temi → apagar: $r")
        } else if (robot.wakeupDisabledByUs || config.temiWakeupPendingRestore) {
            val r = robot.setTemiWakeupDisabled(false, force = true)
            config.temiWakeupPendingRestore = false
            Log.i(RobotController.TAG, "Hey temi → devolver: $r")
        }
    }

    /** Abre Cómo llegar con el destino elegido (desde el asistente). */
    fun showRoute(zoneId: String, speak: Boolean) {
        navigate(DirectionsFragment.newInstance(zoneId, speak))
    }

    /** Pantallas que esperan al servidor: congela la vuelta a reposo. */
    fun setBusy(value: Boolean) {
        busy = value
        updateIdlePause()
    }

    // ---------- Acceso técnico ----------

    /** Logo (5 toques) o tuerca → PIN → Ajustes. */
    fun requestTechAccess() {
        val f = currentFragment()
        if (f is SettingsFragment || f is DiagnosticsFragment) return
        PinDialog(this, config) { openSettings() }.show()
    }

    fun openSettings() {
        if (currentFragment() is SettingsFragment) return
        navigate(SettingsFragment())
    }

    fun openDiagnostics() {
        if (currentFragment() is DiagnosticsFragment) return
        playTap()
        navigate(DiagnosticsFragment())
    }

    /**
     * Acceso por ADB, sin tocar la pantalla (no pide PIN: ADB ya es acceso privilegiado):
     *   adb shell am start -n <applicationId>/io.github.marks_jhojan.cicerone.MainActivity --es open settings
     *   ... --es open diag
     *   ... --es pack museo-demo        (cambia el paquete de contenido)
     */
    private fun handleLaunchIntent(intent: Intent?) {
        val target = intent?.getStringExtra(EXTRA_OPEN) ?: return
        intent.removeExtra(EXTRA_OPEN) // no repetir al recrear la Activity
        Log.i(RobotController.TAG, "Intent técnico: open=$target")
        when (target.lowercase()) {
            "settings", "ajustes", "tech" -> openSettings()
            "diag", "diagnostics", "diagnostico" -> openDiagnostics()
        }
    }

    // ---------- RobotController.Listener ----------

    override fun onRobotReadyChanged(ready: Boolean) {
        (currentFragment() as? RobotStatusAware)?.onRobotStatus(ready)
        if (ready) {
            // Si la app se cerró de golpe con el «Hey temi» apagado, se devuelve antes de nada
            if (config.temiWakeupPendingRestore && !robot.wakeupDisabledByUs) {
                Log.i(RobotController.TAG, "Hey temi pendiente de devolver: ${robot.setTemiWakeupDisabled(false, force = true)}")
                config.temiWakeupPendingRestore = false
            }
            applyTemiWakeup()
        }
    }

    override fun onSpeechStarted(text: String) {
        binding.subtitleText.text = text
        binding.subtitleBar.isVisible = true
        binding.voiceBars.active = true
        speaking = true
        updateIdlePause()
        updateWakeWord()
        (currentFragment() as? VoiceAware)?.onSpeechState(true)
    }

    override fun onSpeechFinished() {
        binding.voiceBars.active = false
        binding.subtitleBar.isVisible = false
        speaking = false
        updateIdlePause()
        (currentFragment() as? VoiceAware)?.onSpeechState(false)
        // Se espera un instante: la cola del audio de Temi no debe disparar «Hola robot»
        handler.postDelayed(resumeWake, WAKE_RESUME_DELAY_MS)
    }

    private fun updateIdlePause() = idleTimer.setPaused(speaking || busy)

    // ---------- Navegación ----------

    private fun currentFragment(): Fragment? =
        supportFragmentManager.findFragmentById(R.id.fragmentContainer)

    /**
     * Pantalla raíz pendiente: si la app pasó a segundo plano (p. ej. el launcher de Temi encima), el
     * FragmentManager ya guardó su estado y cualquier transacción lanza IllegalStateException. Pasaba con
     * el temporizador de reposo (crash del 12 nov 2026, MainActivity.showRoot ← goToStandby ← IdleTimer).
     * Se aplica al volver, en onPostResume.
     */
    private var pendingRoot: Fragment? = null

    override fun onPostResume() {
        super.onPostResume()
        pendingRoot?.let {
            pendingRoot = null
            showRoot(it)
        }
    }

    private fun showRoot(fragment: Fragment) {
        if (supportFragmentManager.isStateSaved) {
            pendingRoot = fragment
            return
        }
        supportFragmentManager.popBackStack(null, FragmentManager.POP_BACK_STACK_INCLUSIVE)
        supportFragmentManager.commit {
            setReorderingAllowed(true)
            setCustomAnimations(android.R.anim.fade_in, android.R.anim.fade_out)
            replace(R.id.fragmentContainer, fragment)
        }
    }

    fun navigate(fragment: Fragment) {
        supportFragmentManager.commit {
            setReorderingAllowed(true)
            setCustomAnimations(
                android.R.anim.fade_in, android.R.anim.fade_out,
                android.R.anim.fade_in, android.R.anim.fade_out
            )
            replace(R.id.fragmentContainer, fragment)
            addToBackStack(null)
        }
    }

    private fun enterImmersive() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, binding.root).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    companion object {
        const val IDLE_TIMEOUT_MS = 45_000L
        private const val REQ_MIC = 41
        private const val WAKE_RESUME_DELAY_MS = 500L
        const val EXTRA_OPEN = "open"
        const val EXTRA_PACK = "pack"
        private const val TOUCH_TAG = "CiceroneTouch"
        private const val PACK_TAG = "CiceronePack"
        private const val TOUCH_LOG_SIZE = 8
    }
}
