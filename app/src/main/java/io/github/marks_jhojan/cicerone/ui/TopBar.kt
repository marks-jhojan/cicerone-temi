package io.github.marks_jhojan.cicerone.ui

import androidx.core.view.isVisible
import io.github.marks_jhojan.cicerone.MainActivity
import io.github.marks_jhojan.cicerone.R
import io.github.marks_jhojan.cicerone.databinding.ViewTopBarBinding

class TopBar(private val b: ViewTopBarBinding, private val host: MainActivity) {

    /**
     * @param showSettings tuerca de Ajustes, protegida con PIN.
     * El modo técnico también se abre con 5 toques sobre el logo.
     */
    fun bind(showBack: Boolean, showSettings: Boolean = false) {
        b.btnBack.isVisible = showBack
        b.btnBack.setOnClickListener {
            host.playTap()
            host.onBackPressedDispatcher.onBackPressed()
        }
        b.btnSettings.isVisible = showSettings
        b.btnSettings.setOnClickListener {
            host.playTap()
            host.requestTechAccess()
        }
        AdminGesture.attach(b.brand.logoBox) { host.requestTechAccess() }
        setStatus(host.robot.isReady)
    }

    fun setStatus(ready: Boolean) {
        val s = b.status
        if (ready) {
            s.root.setBackgroundResource(R.drawable.bg_pill_green)
            s.statusDot.setBackgroundResource(R.drawable.dot_green)
            s.statusText.setText(R.string.status_ready)
            s.statusText.setTextColor(host.getColor(R.color.green_soft))
        } else {
            s.root.setBackgroundResource(R.drawable.bg_pill_neutral)
            s.statusDot.setBackgroundResource(R.drawable.dot_neutral)
            s.statusText.setText(R.string.status_no_robot)
            s.statusText.setTextColor(host.getColor(R.color.text_secondary))
        }
    }
}
