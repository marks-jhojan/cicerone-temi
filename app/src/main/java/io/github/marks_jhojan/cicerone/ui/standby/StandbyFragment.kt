package io.github.marks_jhojan.cicerone.ui.standby

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import io.github.marks_jhojan.cicerone.R
import io.github.marks_jhojan.cicerone.databinding.FragmentStandbyBinding
import io.github.marks_jhojan.cicerone.ui.AdminGesture
import io.github.marks_jhojan.cicerone.ui.BaseFragment

/** Estado raíz: rostro de Temi. Un toque en cualquier parte abre el menú con bienvenida. */
class StandbyFragment : BaseFragment() {

    private var _b: FragmentStandbyBinding? = null
    private val b get() = _b!!
    private var pulse: ObjectAnimator? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        _b = FragmentStandbyBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        b.standbyRoot.setOnClickListener { host.leaveStandby() }
        AdminGesture.attach(b.brand.logoBox) { host.requestTechAccess() }

        pulse = ObjectAnimator.ofFloat(b.cta, View.ALPHA, 0.55f, 1f).apply {
            duration = 1_200L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
    }

    override fun onDestroyView() {
        pulse?.cancel()
        pulse = null
        _b = null
        super.onDestroyView()
    }
}
