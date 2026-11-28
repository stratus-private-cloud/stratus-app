package dev.stratus.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.service.dreams.DreamService
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import dev.stratus.core.appContainer
import dev.stratus.core.dav.DavResource
import dev.stratus.core.media.Thumbnail
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The library as a screen saver (stratus-app#271): a Stratus's newest
 * photographs, the server's own pictures of them at the screen's width, one
 * every [SHOWN_MS] with a fade between. The next is fetched while the current
 * one is on screen. Without a timeline -- signed out, or another server --
 * it says so and shows nothing else.
 */
class StratusDream : DreamService() {

    private var scope: CoroutineScope? = null
    private lateinit var front: ImageView
    private lateinit var back: ImageView
    private lateinit var caption: TextView

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        front = picture()
        back = picture().apply { alpha = 0f }
        caption = TextView(this).apply {
            setTextColor(Color.WHITE)
            setShadowLayer(8f, 0f, 0f, Color.BLACK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            val margin = (24 * resources.displayMetrics.density).toInt()
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.START,
            ).apply { setMargins(margin, margin, margin, margin) }
        }
        setContentView(
            FrameLayout(this).apply {
                setBackgroundColor(Color.BLACK)
                addView(back)
                addView(front)
                addView(caption)
            },
        )
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        val running = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        scope = running
        running.launch { show() }
    }

    override fun onDreamingStopped() {
        scope?.cancel()
        scope = null
        super.onDreamingStopped()
    }

    private suspend fun show() {
        val container = appContainer(applicationContext)
        val slides = runCatching { container.slideshow(System.currentTimeMillis()) }.getOrNull()
        if (slides.isNullOrEmpty()) {
            caption.text = "Stratus: no photographs to show. The screen saver needs a Stratus server with photographs on it."
            return
        }
        val width = maxOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        var next = 0
        while (scope?.isActive == true) {
            val slide = slides[next % slides.size]
            next++
            val picture = withContext(Dispatchers.IO) { pictureOf(slide, width) }
            if (picture == null) {
                // A refusal or a file with no picture: on to the next, without
                // spinning through the whole list while the server says not now.
                delay(1_000)
                continue
            }
            back.setImageBitmap(picture)
            back.animate().alpha(1f).setDuration(FADE_MS).start()
            front.animate().alpha(0f).setDuration(FADE_MS).start()
            caption.text = dateOf(slide)
            front = back.also { back = front }
            delay(SHOWN_MS)
        }
    }

    private suspend fun pictureOf(slide: DavResource, width: Int): Bitmap? =
        when (val got = appContainer(applicationContext).thumbnails.of(slide, width)) {
            is Thumbnail.Picture -> BitmapFactory.decodeByteArray(got.bytes, 0, got.bytes.size)
            else -> null
        }

    private fun dateOf(slide: DavResource): String = slide.taken?.let { taken ->
        runCatching {
            LocalDateTime.parse(taken.trim().take(19)).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG))
        }.getOrNull()
    }.orEmpty()

    private fun picture() = ImageView(this).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
    }

    private companion object {
        const val SHOWN_MS = 10_000L
        const val FADE_MS = 1_000L
    }
}
