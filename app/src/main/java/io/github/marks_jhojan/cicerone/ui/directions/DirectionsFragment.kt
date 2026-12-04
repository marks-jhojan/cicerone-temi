package io.github.marks_jhojan.cicerone.ui.directions

import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.isVisible
import io.github.marks_jhojan.cicerone.R
import io.github.marks_jhojan.cicerone.content.Content
import io.github.marks_jhojan.cicerone.pack.SiteMap
import io.github.marks_jhojan.cicerone.databinding.FragmentDirectionsBinding
import io.github.marks_jhojan.cicerone.databinding.ItemDestinationBinding
import io.github.marks_jhojan.cicerone.ui.BaseFragment
import io.github.marks_jhojan.cicerone.ui.RobotStatusAware
import io.github.marks_jhojan.cicerone.ui.TopBar
import io.github.marks_jhojan.cicerone.ui.color

/**
 * Cómo llegar: el robot permanece fijo; al elegir un destino se dibuja la ruta en el croquis del
 * paquete, se listan los pasos y el robot los dice en voz alta.
 */
class DirectionsFragment : BaseFragment(), RobotStatusAware {

    private var _b: FragmentDirectionsBinding? = null
    private val b get() = _b!!
    private var topBar: TopBar? = null
    private val items = mutableMapOf<String, ItemDestinationBinding>()
    private var current: String? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        _b = FragmentDirectionsBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        topBar = TopBar(b.topBar, host).also { it.bind(showBack = true) }
        val map = Content.pack?.map
        b.provisional.setText(R.string.directions_source)
        b.map.siteMap = map

        val gap = resources.getDimensionPixelSize(R.dimen.gap_m)
        map?.destinations.orEmpty().forEachIndexed { i, d ->
            val item = ItemDestinationBinding.inflate(layoutInflater, b.destList, false)
            item.title.text = d.title
            item.subtitle.text = d.subtitle.uppercase()
            val zone = map?.zone(d.zoneId)
            item.swatch.setBackgroundColor(
                ContextCompat.getColor(requireContext(), zone?.accent?.color ?: R.color.accent_cyan)
            )
            item.card.setOnClickListener { select(d, speak = true) }
            if (i > 0) (item.root.layoutParams as LinearLayout.LayoutParams).topMargin = gap
            b.destList.addView(item.root)
            items[d.zoneId] = item
        }

        b.map.onZoneTapped = { id ->
            map?.destination(id)?.let { select(it, speak = true) }
        }

        val restored = savedInstanceState?.getString(KEY_SELECTED)
        if (restored != null) {
            map?.destination(restored)?.let { select(it, speak = false) }
        } else {
            // Abierto desde el asistente ("¿dónde queda…?"): destino ya elegido
            val args = arguments
            map?.destination(args?.getString(ARG_ZONE))?.let { select(it, speak = args?.getBoolean(ARG_SPEAK) == true) }
        }
    }

    private fun select(d: SiteMap.Destination, speak: Boolean) {
        current = d.zoneId
        b.map.selected = d
        val ctx = requireContext()
        items.forEach { (id, item) ->
            val active = id == d.zoneId
            item.card.strokeColor = ContextCompat.getColor(ctx, if (active) R.color.accent_cyan else R.color.border_subtle)
            item.card.strokeWidth = resources.getDimensionPixelSize(if (active) R.dimen.stroke_featured else R.dimen.stroke_hair)
        }
        renderSteps(d)
        if (speak) {
            host.playTap()
            host.say(d.spoken)
        }
    }

    private fun renderSteps(d: SiteMap.Destination) {
        val ctx = requireContext()
        val res = resources
        b.stepsTitle.text = getString(R.string.directions_steps_to, d.title).uppercase()
        b.steps.removeAllViews()
        val numSize = res.getDimensionPixelSize(R.dimen.icon_arrow)
        d.steps.forEachIndexed { i, step ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val num = TextView(ctx).apply {
                text = (i + 1).toString()
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_step_num)
                setTextColor(ContextCompat.getColor(ctx, R.color.accent_cyan))
                setTextSize(TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.text_label))
                typeface = ResourcesCompat.getFont(ctx, R.font.jetbrains_mono_medium)
            }
            val txt = TextView(ctx).apply {
                text = step
                setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                setTextSize(TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.text_body))
                typeface = ResourcesCompat.getFont(ctx, R.font.ibm_plex_sans_regular)
            }
            row.addView(num, LinearLayout.LayoutParams(numSize, numSize))
            row.addView(txt, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = res.getDimensionPixelSize(R.dimen.gap_m)
            })
            b.steps.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = res.getDimensionPixelSize(R.dimen.gap_s) })
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        current?.let { outState.putString(KEY_SELECTED, it) }
    }

    override fun onRobotStatus(ready: Boolean) {
        topBar?.setStatus(ready)
    }

    override fun onDestroyView() {
        b.map.onZoneTapped = null
        items.clear()
        topBar = null
        _b = null
        super.onDestroyView()
    }

    companion object {
        private const val KEY_SELECTED = "selected_zone"
        private const val ARG_ZONE = "zone"
        private const val ARG_SPEAK = "speak"

        fun newInstance(zoneId: String? = null, speak: Boolean = false) = DirectionsFragment().apply {
            arguments = androidx.core.os.bundleOf(ARG_ZONE to zoneId, ARG_SPEAK to speak)
        }
    }
}
