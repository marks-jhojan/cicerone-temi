package io.github.marks_jhojan.cicerone.ui

import androidx.fragment.app.Fragment
import io.github.marks_jhojan.cicerone.MainActivity

/** Pantallas que muestran el estado del robot en la barra superior. */
interface RobotStatusAware {
    fun onRobotStatus(ready: Boolean)
}

/** Pantallas que reaccionan a la voz: «Hola robot» y el inicio/fin de las locuciones de Temi. */
interface VoiceAware {
    /** Se detectó «Hola robot» con esta pantalla al frente. */
    fun onWakeWord()
    fun onSpeechState(speaking: Boolean) {}
}

abstract class BaseFragment : Fragment() {
    protected val host: MainActivity get() = requireActivity() as MainActivity

    /** Rellena los marcadores {robot}/{lugar} de los textos (ver [PackText]) cuando la vista ya existe. */
    override fun onStart() {
        super.onStart()
        view?.let(PackText::apply)
    }
}
