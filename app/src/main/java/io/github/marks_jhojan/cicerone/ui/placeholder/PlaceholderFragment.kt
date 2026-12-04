package io.github.marks_jhojan.cicerone.ui.placeholder

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.os.bundleOf
import io.github.marks_jhojan.cicerone.databinding.FragmentPlaceholderBinding
import io.github.marks_jhojan.cicerone.ui.BaseFragment
import io.github.marks_jhojan.cicerone.ui.RobotStatusAware
import io.github.marks_jhojan.cicerone.ui.TopBar

/** Pantalla temporal para que la navegación completa funcione desde el día 1. */
class PlaceholderFragment : BaseFragment(), RobotStatusAware {

    private var _b: FragmentPlaceholderBinding? = null
    private val b get() = _b!!
    private var topBar: TopBar? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        _b = FragmentPlaceholderBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        topBar = TopBar(b.topBar, host).also { it.bind(showBack = true) }
        b.title.text = requireArguments().getString(ARG_TITLE).orEmpty()
    }

    override fun onRobotStatus(ready: Boolean) {
        topBar?.setStatus(ready)
    }

    override fun onDestroyView() {
        topBar = null
        _b = null
        super.onDestroyView()
    }

    companion object {
        private const val ARG_TITLE = "title"
        fun newInstance(title: String) = PlaceholderFragment().apply {
            arguments = bundleOf(ARG_TITLE to title)
        }
    }
}
