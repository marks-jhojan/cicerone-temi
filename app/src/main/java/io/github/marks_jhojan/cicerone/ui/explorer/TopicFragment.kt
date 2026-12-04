package io.github.marks_jhojan.cicerone.ui.explorer

import android.os.Bundle
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.os.bundleOf
import io.github.marks_jhojan.cicerone.R
import io.github.marks_jhojan.cicerone.content.Content
import io.github.marks_jhojan.cicerone.pack.Topic
import io.github.marks_jhojan.cicerone.databinding.FragmentTopicBinding
import io.github.marks_jhojan.cicerone.ui.BaseFragment
import io.github.marks_jhojan.cicerone.ui.RobotStatusAware
import io.github.marks_jhojan.cicerone.ui.TopBar
import io.github.marks_jhojan.cicerone.ui.color

/**
 * Detalle de un área o sección del Explorador. La locución ya se lanzó al tocar la tarjeta
 * (MainActivity.open); "Escuchar de nuevo" la repite con la misma inclinación.
 */
class TopicFragment : BaseFragment(), RobotStatusAware {

    private var _b: FragmentTopicBinding? = null
    private val b get() = _b!!
    private var topBar: TopBar? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        _b = FragmentTopicBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        topBar = TopBar(b.topBar, host).also { it.bind(showBack = true) }
        // Un tema que ya no existe (p. ej. se cambió de paquete con la pantalla abierta): volver atrás
        val t = Content.pack?.topic(requireArguments().getString(ARG_ID))
            ?: run { parentFragmentManager.popBackStack(); return }
        val accent = ContextCompat.getColor(requireContext(), t.accent.color)

        b.kicker.text = t.kicker
        b.kicker.setTextColor(accent)
        b.title.text = t.title
        b.summary.text = t.summary
        b.anim.mode = t.anim
        b.anim.accent = accent
        t.sections.forEach { addSection(it, accent) }

        b.btnListen.setOnClickListener {
            host.playTap()
            host.say(t.spoken)
        }
    }

    private fun addSection(section: Topic.Section, accent: Int) {
        val ctx = requireContext()
        val res = resources
        val gapS = res.getDimensionPixelSize(R.dimen.gap_s)
        val gapL = res.getDimensionPixelSize(R.dimen.gap_l)

        val heading = TextView(ctx).apply {
            text = section.heading.uppercase()
            setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.text_label))
            typeface = ResourcesCompat.getFont(ctx, R.font.jetbrains_mono_medium)
            letterSpacing = 0.08f
        }
        b.sections.addView(heading, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = gapL })

        section.items.forEach { item ->
            val row = TextView(ctx).apply {
                text = "▸  $item"
                setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                setTextSize(TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.text_body))
                typeface = ResourcesCompat.getFont(ctx, R.font.ibm_plex_sans_regular)
                setLineSpacing(0f, 1.3f)
            }
            // Viñeta en el color del área
            val span = android.text.SpannableString(row.text)
            span.setSpan(
                android.text.style.ForegroundColorSpan(accent), 0, 1,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            row.text = span
            b.sections.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = gapS })
        }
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
        private const val ARG_ID = "topic_id"
        fun newInstance(id: String) = TopicFragment().apply { arguments = bundleOf(ARG_ID to id) }
    }
}
