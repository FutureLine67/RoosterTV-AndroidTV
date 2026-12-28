package com.nuvio.tv

import android.graphics.Color
import android.net.Uri
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

/** Overlay the loading UI once while Compose and the profile store initialize. */
internal fun ComponentActivity.showRoosterOpening() {
    val overlay = FrameLayout(this).apply {
        setBackgroundColor(Color.BLACK)
        isClickable = true
    }
    val movie = VideoView(this)
    overlay.addView(movie, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
    addContentView(overlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    val cleanup = object : DefaultLifecycleObserver, Runnable {
        private var closed = false

        override fun onStop(owner: LifecycleOwner) = run()
        override fun onDestroy(owner: LifecycleOwner) = run()

        override fun run() {
            if (closed) return
            closed = true
            lifecycle.removeObserver(this)
            overlay.removeCallbacks(this)
            movie.stopPlayback()
            (overlay.parent as? android.view.ViewGroup)?.removeView(overlay)
        }
    }
    lifecycle.addObserver(cleanup)
    overlay.postDelayed(cleanup, 6000)
    movie.setOnCompletionListener { cleanup.run() }
    movie.setOnErrorListener { _, _, _ -> cleanup.run(); true }
    overlay.setOnClickListener { cleanup.run() }
    movie.setOnClickListener { cleanup.run() }
    movie.setVideoURI(Uri.parse("android.resource://$packageName/${R.raw.rooster_tv_opening}"))
    movie.start()
}
