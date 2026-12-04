package io.github.marks_jhojan.cicerone.ui.chat

import android.content.res.ColorStateList
import android.os.Bundle
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.os.bundleOf
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import io.github.marks_jhojan.cicerone.R
import io.github.marks_jhojan.cicerone.assistant.SpeechFixes
import io.github.marks_jhojan.cicerone.assistant.AnswerRouter
import io.github.marks_jhojan.cicerone.assistant.ChatLine
import io.github.marks_jhojan.cicerone.assistant.LocalBrain
import io.github.marks_jhojan.cicerone.content.Content
import io.github.marks_jhojan.cicerone.pack.Dialogues
import io.github.marks_jhojan.cicerone.databinding.FragmentChatBinding
import io.github.marks_jhojan.cicerone.net.LlmClient
import io.github.marks_jhojan.cicerone.ui.BaseFragment
import io.github.marks_jhojan.cicerone.ui.PackText
import io.github.marks_jhojan.cicerone.ui.RobotStatusAware
import io.github.marks_jhojan.cicerone.ui.TopBar
import io.github.marks_jhojan.cicerone.ui.VoiceAware
import io.github.marks_jhojan.cicerone.ui.explorer.TopicFragment
import io.github.marks_jhojan.cicerone.voice.SpeechInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Asistente: conversación por voz o texto con el robot.
 *
 * Flujo: el visitante toca el micrófono o dice «Hola robot» → Temi escucha y transcribe en vivo →
 * al callar, entiende la pregunta y responde en voz alta inclinando la pantalla.
 *  1. Preguntas frecuentes (ubicaciones, áreas, horario, contacto…) → [LocalBrain], sin servidor.
 *     Si es una ubicación, además abre el croquis con la ruta.
 *  2. Otras preguntas → servidor de IA, solo si hay URL válida y autorización del responsable.
 *  3. Sin servidor → respuesta amable de «fuera de alcance» del paquete (la app nunca se cierra).
 * También se puede escribir la pregunta.
 */
class ChatFragment : BaseFragment(), RobotStatusAware, VoiceAware {

    private enum class State { IDLE, LISTENING, THINKING, SPEAKING }

    private var _b: FragmentChatBinding? = null
    private val b get() = _b!!
    private var topBar: TopBar? = null
    private var askJob: Job? = null
    private var state = State.IDLE
    private var pendingAction: Runnable? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        _b = FragmentChatBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        topBar = TopBar(b.topBar, host).also { it.bind(showBack = true) }

        b.modeText.setText(if (host.config.isChatEnabled) R.string.chat_mode_llm else R.string.chat_mode_local)

        // Conversación previa (sobrevive a ir al croquis y volver)
        if (host.conversation.isEmpty()) host.conversation += ChatLine(PackText.fill(getString(R.string.chat_welcome)), fromUser = false)
        host.conversation.forEach { renderLine(it) }

        SUGGESTIONS.forEach { q ->
            val btn = MaterialButton(requireContext(), null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = q
                setAllCaps(false)
                isSingleLine = true
                setTextColor(ContextCompat.getColor(requireContext(), R.color.text_primary))
                setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.text_body_s))
                strokeColor = ContextCompat.getColorStateList(requireContext(), R.color.cyan_border)
                cornerRadius = resources.getDimensionPixelSize(R.dimen.btn_radius)
                setOnClickListener {
                    host.playTap()
                    send(q)
                }
            }
            b.suggestions.addView(btn, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = resources.getDimensionPixelSize(R.dimen.gap_s) })
        }

        b.btnMic.setOnClickListener {
            when (state) {
                State.LISTENING -> host.speech.finishDictation()
                State.THINKING -> Unit
                else -> {
                    host.playTap()
                    startListening()
                }
            }
        }
        b.btnSend.setOnClickListener {
            host.playTap()
            send(b.etQuestion.text?.toString().orEmpty())
        }
        b.etQuestion.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                send(b.etQuestion.text?.toString().orEmpty())
                true
            } else false
        }

        setState(if (host.isSpeaking) State.SPEAKING else State.IDLE)

        // Llegó por «Hola robot»: escuchar en cuanto Temi termine de hablar
        if (savedInstanceState == null && arguments?.getBoolean(ARG_LISTEN) == true) {
            arguments?.putBoolean(ARG_LISTEN, false)
            view.post { if (_b != null) startListening() }
        }
    }

    // ---------------- Voz ----------------

    override fun onWakeWord() {
        if (state == State.IDLE || state == State.SPEAKING) startListening()
    }

    override fun onSpeechState(speaking: Boolean) {
        if (_b == null) return
        if (speaking && state == State.IDLE) setState(State.SPEAKING)
        if (!speaking && state == State.SPEAKING) setState(State.IDLE)
    }

    private fun startListening() {
        if (_b == null || askJob?.isActive == true) return
        if (!host.speech.hasPermission) {
            addLine(ChatLine(getString(R.string.chat_mic_permission), fromUser = false, muted = true))
            host.requestMicPermission()
            return
        }
        hideKeyboard()
        host.robot.stopSpeaking()
        host.playListenCue()
        setState(State.LISTENING)
        b.transcript.text = ""
        // El tono de aviso dura ~150 ms: se espera para no transcribirlo
        b.root.postDelayed({
            if (_b == null || state != State.LISTENING) return@postDelayed
            host.speech.startDictation(dictationListener)
        }, CUE_DELAY_MS)
    }

    private val dictationListener = object : SpeechInput.DictationListener {
        override fun onPreparing() {
            _b?.stateText?.setText(R.string.chat_state_preparing)
        }

        override fun onListening(engine: String) {
            Log.i(TAG, "Escuchando con $engine")
            _b?.stateText?.setText(R.string.chat_state_listening)
        }

        override fun onLevel(level: Float) {
            _b?.micLevel?.level = level
        }

        override fun onPartial(text: String) {
            _b?.transcript?.text = text
        }

        override fun onFinal(text: String) {
            if (_b == null) return
            setState(State.IDLE)
            if (text.isBlank()) {
                deliver(LocalBrain.DIDNT_HEAR, question = null)
            } else {
                b.transcript.text = text
                send(text)
            }
        }

        override fun onError(message: String) {
            if (_b == null) return
            setState(State.IDLE)
            addLine(ChatLine(getString(R.string.chat_mic_error, message), fromUser = false, muted = true))
        }
    }

    // ---------------- Preguntas y respuestas ----------------

    private fun send(raw: String) {
        val q = raw.trim()
        if (q.isEmpty() || askJob?.isActive == true) return
        if (state == State.LISTENING) host.speech.cancelDictation()
        hideKeyboard()
        b.etQuestion.setText("")
        addLine(ChatLine(q, fromUser = true))

        // Lo que se clasifica va con las correcciones del dictado; en pantalla queda lo que se dijo
        val routed = SpeechFixes.apply(q)
        val local = LocalBrain.answer(routed)
        val semantic = host.semantic
        askJob = viewLifecycleOwner.lifecycleScope.launch {
            // Embeddings en segundo plano (~decenas de ms en el RK3399); si no está listo, null → reglas
            val sem = if (host.config.semanticEnabled && semantic.isReady) {
                withContext(Dispatchers.Default) { runCatching { semantic.classify(routed) }.getOrNull() }
            } else null
            if (_b == null) return@launch
            val outcome = AnswerRouter.route(local, sem, semantic.kb::answerFor, semantic.faq::answerFor)
            Log.i(
                TAG,
                "Pregunta \"$q\"${if (routed != q.lowercase()) " (corregida: \"$routed\")" else ""} → reglas: ${local?.intent ?: "-"} · semántica: ${sem?.summary() ?: semantic.state.name}" +
                    " · decide: $outcome",
            )
            when (outcome) {
                is AnswerRouter.Outcome.Reply -> deliver(outcome.answer, q)
                is AnswerRouter.Outcome.Unknown ->
                    if (host.config.isChatEnabled) askServer(q) else deliver(LocalBrain.OUT_OF_SCOPE, q)
            }
        }
    }

    private fun askServer(q: String) {
        val pending = addLine(ChatLine("…", fromUser = false))
        setState(State.THINKING)
        host.setBusy(true)
        // Historial para el modelo: solo turnos reales (sin avisos del sistema)
        val history = host.conversation.dropLast(2).filter { !it.muted }.takeLast(6).map {
            LlmClient.Turn(if (it.fromUser) "user" else "assistant", it.text)
        }
        askJob = viewLifecycleOwner.lifecycleScope.launch {
            val thinking = launch {
                delay(THINKING_DELAY_MS)
                host.say(Content.line(Dialogues.CHAT_THINKING))
            }
            val result = host.llm.ask(history, q)
            thinking.cancel()
            host.setBusy(false)
            if (_b == null) return@launch
            host.conversation.removeAt(host.conversation.lastIndex)
            b.messages.removeView(pending)
            setState(State.IDLE)
            result.onSuccess { answer ->
                deliver(LocalBrain.Answer(display = answer, intent = "llm"), q)
            }.onFailure { e ->
                addLine(ChatLine(getString(R.string.chat_error, e.message ?: ""), fromUser = false, muted = true))
                host.say(Content.line(Dialogues.CHAT_ERROR))
            }
        }
    }

    private fun deliver(a: LocalBrain.Answer, question: String?) {
        addLine(ChatLine(a.display, fromUser = false, action = a.action))
        host.say(a.speech, a.tilt)
        // Ubicaciones: además del texto, se abre el croquis con la ruta (la voz sigue sonando)
        val act = a.action
        if (act is LocalBrain.Action.ShowRoute && question != null) {
            val r = Runnable { if (_b != null && isResumed) host.showRoute(act.zoneId, speak = false) }
            pendingAction = r
            b.root.postDelayed(r, ROUTE_DELAY_MS)
        }
    }

    // ---------------- UI ----------------

    private fun setState(s: State) {
        state = s
        val b = _b ?: return
        val ctx = requireContext()
        b.stateText.setText(
            when (s) {
                State.IDLE -> R.string.chat_state_idle
                State.LISTENING -> R.string.chat_state_listening
                State.THINKING -> R.string.chat_state_thinking
                State.SPEAKING -> R.string.chat_state_speaking
            }
        )
        val listening = s == State.LISTENING
        b.btnMic.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(ctx, if (listening) R.color.ruby else R.color.accent_cyan)
        )
        b.btnMic.iconTint = ColorStateList.valueOf(
            ContextCompat.getColor(ctx, if (listening) R.color.text_primary else R.color.bg_base)
        )
        b.btnMic.alpha = if (s == State.THINKING) 0.4f else 1f
        b.micLevel.listening = listening
        b.stateText.setTextColor(ContextCompat.getColor(ctx, if (listening) R.color.ruby else R.color.text_secondary))
        if (listening) b.transcript.hint = getString(R.string.chat_done)
        if (s == State.IDLE && b.transcript.text.isNullOrBlank()) b.transcript.setText(R.string.chat_transcript_idle)
        host.setBusy(s == State.LISTENING || s == State.THINKING)
    }

    private fun addLine(line: ChatLine): View {
        host.conversation += line
        return renderLine(line)
    }

    private fun renderLine(line: ChatLine): View {
        val ctx = requireContext()
        val res = resources
        val padH = res.getDimensionPixelSize(R.dimen.gap_l)
        val padV = res.getDimensionPixelSize(R.dimen.gap_m)
        val w = b.messages.width.takeIf { it > 0 } ?: (res.displayMetrics.widthPixels * 0.55f).toInt()
        val tv = TextView(ctx).apply {
            text = line.text
            setTextColor(ContextCompat.getColor(ctx, if (line.muted) R.color.text_secondary else R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.text_body))
            typeface = ResourcesCompat.getFont(ctx, R.font.ibm_plex_sans_regular)
            setLineSpacing(0f, 1.3f)
            setPadding(padH, padV, padH, padV)
            setBackgroundResource(if (line.fromUser) R.drawable.bg_bubble_user else R.drawable.bg_bubble_bot)
            maxWidth = (w * 0.8f).toInt()
        }
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (line.fromUser) Gravity.END else Gravity.START
            addView(tv, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ))
        }
        // Acceso directo a lo que se mencionó (ruta en el croquis o tema del Explorador)
        line.action?.let { act ->
            val label = when (act) {
                is LocalBrain.Action.ShowRoute -> R.string.chat_see_route
                is LocalBrain.Action.ShowTopic -> R.string.chat_see_topic
            }
            val btn = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                setText(label)
                setAllCaps(false)
                setTextColor(ContextCompat.getColor(ctx, R.color.cyan_soft))
                setTextSize(TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.text_body_s))
                strokeColor = ContextCompat.getColorStateList(ctx, R.color.cyan_border)
                cornerRadius = res.getDimensionPixelSize(R.dimen.btn_radius)
                setOnClickListener {
                    host.playTap()
                    when (act) {
                        is LocalBrain.Action.ShowRoute -> host.showRoute(act.zoneId, speak = true)
                        is LocalBrain.Action.ShowTopic -> host.navigate(TopicFragment.newInstance(act.topicId))
                    }
                }
            }
            container.addView(btn, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = res.getDimensionPixelSize(R.dimen.gap_xs) })
        }
        b.messages.addView(container, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = res.getDimensionPixelSize(R.dimen.gap_m) })
        scrollToBottom()
        return container
    }

    private fun scrollToBottom() {
        val sv = _b?.scroll ?: return
        sv.post { sv.fullScroll(View.FOCUS_DOWN) }
    }

    private fun hideKeyboard() {
        val imm = requireContext().getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(b.root.windowToken, 0)
        b.etQuestion.clearFocus()
    }

    override fun onRobotStatus(ready: Boolean) {
        topBar?.setStatus(ready)
    }

    override fun onPause() {
        // Salir de la pantalla corta la escucha (no queda el micrófono abierto en otra pantalla)
        if (state == State.LISTENING) {
            host.speech.cancelDictation()
            setState(State.IDLE)
        }
        super.onPause()
    }

    override fun onDestroyView() {
        pendingAction?.let { b.root.removeCallbacks(it) }
        pendingAction = null
        if (askJob?.isActive == true && host.conversation.lastOrNull()?.text == "…") {
            host.conversation.removeAt(host.conversation.lastIndex)
        }
        askJob?.cancel()
        host.setBusy(false)
        topBar = null
        _b = null
        super.onDestroyView()
    }

    companion object {
        private const val TAG = "CiceroneChat"
        private const val ARG_LISTEN = "listen_now"
        private const val THINKING_DELAY_MS = 1_500L
        private const val CUE_DELAY_MS = 250L
        private const val ROUTE_DELAY_MS = 2_000L
        /** Sugerencias del paquete o, si no trae, preguntas que cualquier paquete sabe responder. */
        private val SUGGESTIONS: List<String>
            get() = Content.pack?.meta?.suggestions?.takeIf { it.isNotEmpty() }
                ?: listOf("¿Cuál es el horario?", "¿Qué puedes hacer?", "¿Qué hora es?")

        fun newInstance(listenNow: Boolean = false) = ChatFragment().apply {
            arguments = bundleOf(ARG_LISTEN to listenNow)
        }
    }
}
