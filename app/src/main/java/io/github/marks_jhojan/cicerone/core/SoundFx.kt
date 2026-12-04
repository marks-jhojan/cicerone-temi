package io.github.marks_jhojan.cicerone.core

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool

/**
 * Sonido de toque. Usa res/raw/tap.ogg si existe (se agrega el jue 22);
 * mientras tanto, el clic del sistema.
 */
class SoundFx(context: Context) {

    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var pool: SoundPool? = null
    private var soundId = 0
    private var loaded = false

    init {
        @SuppressLint("DiscouragedApi")
        val res = context.resources.getIdentifier("tap", "raw", context.packageName)
        if (res != 0) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            pool = SoundPool.Builder().setMaxStreams(2).setAudioAttributes(attrs).build().also { p ->
                p.setOnLoadCompleteListener { _, _, status -> loaded = status == 0 }
                soundId = p.load(context, res, 1)
            }
        }
    }

    fun tap() {
        val p = pool
        if (p != null && loaded) {
            p.play(soundId, 0.6f, 0.6f, 1, 0, 1f)
        } else {
            audio.playSoundEffect(AudioManager.FX_KEY_CLICK, 0.6f)
        }
    }

    fun release() {
        pool?.release()
        pool = null
    }
}
