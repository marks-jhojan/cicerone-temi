package io.github.marks_jhojan.cicerone.ui

import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import io.github.marks_jhojan.cicerone.R
import io.github.marks_jhojan.cicerone.pack.Accent
import io.github.marks_jhojan.cicerone.pack.Icon

/** Traducción de los nombres del paquete (acentos e íconos) a recursos de la app. */
@get:ColorRes
val Accent.color: Int
    get() = when (this) {
        Accent.CYAN -> R.color.accent_cyan
        Accent.GREEN -> R.color.accent_green
        Accent.PRIMARY -> R.color.brand_primary
        Accent.RUBY -> R.color.ruby
        Accent.NEUTRAL -> R.color.text_secondary
    }

@get:DrawableRes
val Icon.drawable: Int
    get() = when (this) {
        Icon.ROBOT -> R.drawable.ic_robot
        Icon.BRAIN -> R.drawable.ic_brain
        Icon.CHIP -> R.drawable.ic_chip
        Icon.SCHOOL -> R.drawable.ic_school
        Icon.HANDSHAKE -> R.drawable.ic_handshake
        Icon.MAP -> R.drawable.ic_map
        Icon.CHAT -> R.drawable.ic_chat
    }
