package io.github.marks_jhojan.cicerone.ui.explorer

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import io.github.marks_jhojan.cicerone.R
import io.github.marks_jhojan.cicerone.content.Content
import io.github.marks_jhojan.cicerone.pack.Topic
import io.github.marks_jhojan.cicerone.databinding.FragmentExplorerBinding
import io.github.marks_jhojan.cicerone.databinding.ItemTopicCardBinding
import io.github.marks_jhojan.cicerone.databinding.ItemTopicRowBinding
import io.github.marks_jhojan.cicerone.ui.BaseFragment
import io.github.marks_jhojan.cicerone.ui.RobotStatusAware
import io.github.marks_jhojan.cicerone.ui.TopBar
import io.github.marks_jhojan.cicerone.ui.color
import io.github.marks_jhojan.cicerone.ui.drawable

/** Explorador: los temas del paquete. Los de grupo «area» como tarjetas; los «extra», como filas debajo. */
class ExplorerFragment : BaseFragment(), RobotStatusAware {

    private var _b: FragmentExplorerBinding? = null
    private val b get() = _b!!
    private var topBar: TopBar? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        _b = FragmentExplorerBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        topBar = TopBar(b.topBar, host).also { it.bind(showBack = true) }
        val topics = Content.pack?.topics.orEmpty()
        addCards(b.rowAreas, topics.filter { it.group == Topic.Group.AREA })
        addRows(b.rowMore, topics.filter { it.group == Topic.Group.EXTRA })
    }

    /**
     * Los temas extra van como filas compactas: en el Temi (960 dp de alto útil) dos filas de
     * tarjetas completas no caben y recortaban título y meta de las áreas.
     */
    private fun addRows(row: LinearLayout, topics: List<Topic>) {
        val gap = resources.getDimensionPixelSize(R.dimen.gap_xl)
        val ctx = requireContext()
        topics.forEachIndexed { i, t ->
            val c = ItemTopicRowBinding.inflate(layoutInflater, row, false)
            val accent = ContextCompat.getColor(ctx, t.accent.color)
            c.kicker.text = t.kicker
            c.title.text = t.title
            c.icon.setImageResource(t.icon.drawable)
            c.icon.setColorFilter(accent)
            c.iconBox.setBackgroundResource(iconBoxFor(t.accent.color))
            c.card.contentDescription = t.title
            c.card.setOnClickListener { host.open(t.spoken, TopicFragment.newInstance(t.id)) }
            if (i > 0) (c.root.layoutParams as LinearLayout.LayoutParams).marginStart = gap
            row.addView(c.root)
        }
    }

    private fun addCards(row: LinearLayout, topics: List<Topic>) {
        val gap = resources.getDimensionPixelSize(R.dimen.gap_xl)
        topics.forEachIndexed { i, t ->
            val card = ItemTopicCardBinding.inflate(layoutInflater, row, false)
            bindCard(card, t)
            if (i > 0) (card.root.layoutParams as LinearLayout.LayoutParams).marginStart = gap
            row.addView(card.root)
        }
    }

    private fun bindCard(c: ItemTopicCardBinding, t: Topic) {
        val ctx = requireContext()
        val accent = ContextCompat.getColor(ctx, t.accent.color)
        c.kicker.text = t.kicker
        c.title.text = t.title
        c.meta.text = t.meta
        c.icon.setImageResource(t.icon.drawable)
        c.icon.setColorFilter(accent)
        c.iconBox.setBackgroundResource(iconBoxFor(t.accent.color))
        c.anim.mode = t.anim
        c.anim.accent = accent
        c.card.strokeColor = if (t.accent.color == R.color.brand_primary) accent
        else ContextCompat.getColor(ctx, R.color.border_subtle)
        c.card.contentDescription = t.title
        c.card.setOnClickListener { host.open(t.spoken, TopicFragment.newInstance(t.id)) }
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
        fun iconBoxFor(color: Int): Int = when (color) {
            R.color.accent_cyan -> R.drawable.bg_icon_box_cyan
            R.color.accent_green -> R.drawable.bg_icon_box_green
            R.color.ruby -> R.drawable.bg_icon_box_ruby
            else -> R.drawable.bg_icon_box_red
        }
    }
}
