package io.github.marks_jhojan.cicerone.ui.settings

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import io.github.marks_jhojan.cicerone.BuildConfig
import io.github.marks_jhojan.cicerone.MainActivity
import io.github.marks_jhojan.cicerone.R
import io.github.marks_jhojan.cicerone.config.ConfigManager
import io.github.marks_jhojan.cicerone.content.Content
import io.github.marks_jhojan.cicerone.pack.Dialogues
import io.github.marks_jhojan.cicerone.databinding.FragmentSettingsBinding
import io.github.marks_jhojan.cicerone.ui.BaseFragment
import io.github.marks_jhojan.cicerone.ui.RobotStatusAware
import io.github.marks_jhojan.cicerone.ui.TopBar
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Modo técnico · Ajustes del servidor de IA.
 * Se llega con PIN (5 toques en el logo o tuerca del menú) o por ADB (`--es open settings`).
 */
class SettingsFragment : BaseFragment(), RobotStatusAware {

    private var _b: FragmentSettingsBinding? = null
    private val b get() = _b!!
    private var topBar: TopBar? = null
    private var testJob: Job? = null

    private val config: ConfigManager get() = host.config

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        _b = FragmentSettingsBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        topBar = TopBar(b.topBar, host).also { it.bind(showBack = true) }

        if (savedInstanceState == null) loadFromConfig()

        b.sliderTimeout.addOnChangeListener { _, value, _ -> renderTimeout(value.toInt()) }
        renderTimeout(b.sliderTimeout.value.toInt())

        b.btnSave.setOnClickListener {
            host.playTap()
            save()
        }
        b.btnTest.setOnClickListener {
            host.playTap()
            testConnection()
        }
        b.btnDiagnostics.setOnClickListener { host.openDiagnostics() }
        b.btnTestVoice.setOnClickListener {
            host.playTap()
            host.say(Content.line(Dialogues.VOICE_TEST).speech, tilt = null)
        }

        renderConn(if (config.isConfigured && config.lastTestOk) ConnState.OK_SAVED else ConnState.UNKNOWN, null)
        renderInfo()
    }

    private fun loadFromConfig() {
        b.etUrl.setText(config.serverUrl)
        b.etModel.setText(config.modelName)
        b.etApiKey.setText(config.apiKey)
        b.sliderTimeout.value = config.timeoutSec.toFloat()
        b.chkAuthorized.isChecked = config.chatAuthorized
    }

    private fun save() {
        hideKeyboard()
        val url = b.etUrl.text?.toString().orEmpty()
        b.tilUrl.error = null
        b.tilPin.error = null

        if (url.isNotBlank() && !ConfigManager.isValidUrl(url)) {
            b.tilUrl.error = getString(R.string.settings_url_error)
            return
        }
        val newPin = b.etPin.text?.toString().orEmpty()
        if (newPin.isNotEmpty() && !config.setPin(newPin)) {
            b.tilPin.error = getString(R.string.settings_pin_error)
            return
        }

        val urlChanged = ConfigManager.normalizeUrl(url) != config.serverUrl
        config.serverUrl = url
        config.modelName = b.etModel.text?.toString().orEmpty()
        config.apiKey = b.etApiKey.text?.toString().orEmpty()
        config.timeoutSec = b.sliderTimeout.value.toInt()
        config.chatAuthorized = b.chkAuthorized.isChecked
        if (urlChanged) config.lastTestOk = false

        b.etPin.setText("")
        b.etModel.setText(config.modelName) // muestra los valores por defecto si quedó vacío
        b.etApiKey.setText(config.apiKey)
        Toast.makeText(requireContext(), R.string.settings_saved, Toast.LENGTH_SHORT).show()
        renderInfo()
    }

    private fun testConnection() {
        hideKeyboard()
        val url = b.etUrl.text?.toString().orEmpty()
        if (!ConfigManager.isValidUrl(url)) {
            b.tilUrl.error = getString(R.string.settings_url_error)
            renderConn(ConnState.FAIL, getString(R.string.settings_url_error))
            return
        }
        b.tilUrl.error = null
        testJob?.cancel()
        setTesting(true)
        renderConn(ConnState.TESTING, null)

        // Se prueba lo que está escrito, aunque aún no se haya guardado
        val model = b.etModel.text?.toString().orEmpty().ifBlank { ConfigManager.DEFAULT_MODEL }
        val key = b.etApiKey.text?.toString().orEmpty().ifBlank { ConfigManager.DEFAULT_API_KEY }
        testJob = viewLifecycleOwner.lifecycleScope.launch {
            val result = host.llm.testConnection(url, key, model)
            if (_b == null) return@launch
            setTesting(false)
            result.onSuccess { msg ->
                if (ConfigManager.normalizeUrl(url) == config.serverUrl) config.lastTestOk = true
                renderConn(ConnState.OK, msg)
            }.onFailure { e ->
                if (ConfigManager.normalizeUrl(url) == config.serverUrl) config.lastTestOk = false
                renderConn(ConnState.FAIL, e.message)
            }
        }
    }

    private enum class ConnState { UNKNOWN, TESTING, OK, OK_SAVED, FAIL }

    private fun renderConn(state: ConnState, detail: String?) {
        val ctx = requireContext()
        val (bg, dot, color, text) = when (state) {
            ConnState.UNKNOWN -> Quad(R.drawable.bg_pill_neutral, R.drawable.dot_neutral, R.color.text_secondary,
                getString(R.string.conn_unknown))
            ConnState.TESTING -> Quad(R.drawable.bg_pill_cyan, R.drawable.dot_cyan, R.color.cyan_soft,
                getString(R.string.conn_testing))
            ConnState.OK -> Quad(R.drawable.bg_pill_green, R.drawable.dot_green, R.color.green_soft,
                "🟢 " + getString(R.string.conn_ok) + (detail?.let { " · $it" } ?: ""))
            ConnState.OK_SAVED -> Quad(R.drawable.bg_pill_green, R.drawable.dot_green, R.color.green_soft,
                getString(R.string.conn_ok_saved))
            ConnState.FAIL -> Quad(R.drawable.bg_pill_red, R.drawable.dot_red, R.color.ruby,
                "🔴 " + getString(R.string.conn_fail) + (detail?.let { "\n$it" } ?: ""))
        }
        b.connStatus.setBackgroundResource(bg)
        b.connDot.setBackgroundResource(dot)
        b.connText.text = text
        b.connText.setTextColor(ContextCompat.getColor(ctx, color))
    }

    private data class Quad(val bg: Int, val dot: Int, val color: Int, val text: String)

    private fun setTesting(on: Boolean) {
        b.progress.isVisible = on
        b.btnTest.isEnabled = !on
        host.setBusy(on)
    }

    private fun renderTimeout(sec: Int) {
        b.timeoutLabel.text = getString(R.string.settings_timeout, sec)
    }

    private fun renderInfo() {
        b.pinWarning.isVisible = config.isDefaultPin
        val appId = BuildConfig.APPLICATION_ID
        val activity = MainActivity::class.java.name
        b.infoText.text = buildString {
            appendLine("app      : ${BuildConfig.VERSION_NAME}")
            appendLine("paquete  : $appId")
            appendLine("robot    : ${if (host.robot.isReady) "listo (onRobotReady)" else "no conectado"}")
            appendLine("servidor : ${if (config.isConfigured) config.serverUrl else "sin configurar"}")
            appendLine("asistente: ${if (config.isChatEnabled) "habilitado" else "deshabilitado"}")
            appendLine()
            appendLine("Acceso por ADB (sin PIN):")
            appendLine("adb shell am start -n $appId/$activity --es open settings")
            appendLine("adb shell am start -n $appId/$activity --es open diag")
            append("adb shell am start -n $appId/$activity --es pack <id-del-paquete>")
        }
    }

    private fun hideKeyboard() {
        val imm = requireContext().getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(b.root.windowToken, 0)
        b.root.clearFocus()
    }

    override fun onRobotStatus(ready: Boolean) {
        topBar?.setStatus(ready)
        if (_b != null) renderInfo()
    }

    override fun onDestroyView() {
        testJob?.cancel()
        host.setBusy(false)
        topBar = null
        _b = null
        super.onDestroyView()
    }
}
