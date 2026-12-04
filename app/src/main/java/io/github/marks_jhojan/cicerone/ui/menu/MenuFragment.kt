package io.github.marks_jhojan.cicerone.ui.menu

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import io.github.marks_jhojan.cicerone.content.Content
import io.github.marks_jhojan.cicerone.pack.Dialogues
import io.github.marks_jhojan.cicerone.databinding.FragmentMenuBinding
import io.github.marks_jhojan.cicerone.ui.BaseFragment
import io.github.marks_jhojan.cicerone.ui.RobotStatusAware
import io.github.marks_jhojan.cicerone.ui.TopBar
import io.github.marks_jhojan.cicerone.ui.chat.ChatFragment
import io.github.marks_jhojan.cicerone.ui.directions.DirectionsFragment
import io.github.marks_jhojan.cicerone.ui.explorer.ExplorerFragment

class MenuFragment : BaseFragment(), RobotStatusAware {

    private var _b: FragmentMenuBinding? = null
    private val b get() = _b!!
    private var topBar: TopBar? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        _b = FragmentMenuBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        // La tuerca (Ajustes del servidor, con PIN) solo se muestra en el menú principal
        topBar = TopBar(b.topBar, host).also { it.bind(showBack = false, showSettings = true) }

        b.cardExplorer.setOnClickListener {
            host.open(Content.line(Dialogues.OPEN_EXPLORER), ExplorerFragment())
        }
        b.cardMap.setOnClickListener {
            host.open(Content.line(Dialogues.OPEN_DIRECTIONS), DirectionsFragment())
        }
        b.cardChat.setOnClickListener {
            // El asistente funciona siempre (preguntas frecuentes sin servidor); la IA abierta es opcional
            host.open(Content.line(Dialogues.OPEN_CHAT), ChatFragment.newInstance())
        }
    }

    override fun onResume() {
        super.onResume()
        // El badge refleja si el modo asistente está listo
        _b?.chatBadge?.isVisible = !host.config.isChatEnabled
    }

    override fun onRobotStatus(ready: Boolean) {
        topBar?.setStatus(ready)
    }

    override fun onDestroyView() {
        topBar = null
        _b = null
        super.onDestroyView()
    }
}
