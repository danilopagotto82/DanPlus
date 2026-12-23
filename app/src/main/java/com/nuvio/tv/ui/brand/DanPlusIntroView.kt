package com.nuvio.tv.ui.brand

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Choreographer
import android.view.SurfaceHolder
import android.view.SurfaceView
import com.nuvio.tv.R
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

internal object DanPlusIntroTimeline {
    const val AudioStartMs = 450L
    const val SweepStartMs = 605L
    const val SweepEndMs = 1_190L
    const val GlintStartMs = 1_220L
    const val GlintEndMs = 1_660L
    const val HoldMs = 1_880L
    const val ExitMs = 560L
    const val SeasonalAudioDurationMs = 2_250L
    const val SeasonalSoundHoldMs = AudioStartMs + 45L + SeasonalAudioDurationMs
    const val SurfaceRetryMs = 750L

    fun shouldRetrySurface(elapsedFailureMs: Long): Boolean =
        elapsedFailureMs in 0L until SurfaceRetryMs

    fun holdMs(seasonalTheme: String?, soundEnabled: Boolean): Long =
        if (soundEnabled && SignatureEditions.resolve(seasonalTheme)?.sound != null) SeasonalSoundHoldMs else HoldMs

    fun ease(progress: Float): Float {
        val t = progress.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

/** DAN+ entry surface. Home owns navigation and the decision to reveal. */
@SuppressLint("ViewConstructor")
internal class DanPlusIntroView(
    context: Context,
    private val reducedMotion: Boolean,
    private val onStarted: () -> Unit,
    private val onAudioCue: () -> Unit,
    private val onFailed: () -> Unit,
    private val seasonalTheme: String? = null,
    private val soundEnabled: Boolean = true
) : SurfaceView(context), SurfaceHolder.Callback {
    private val main = Handler(Looper.getMainLooper())
    private var renderer: Renderer? = null
    private var requestedWidth = 0
    private var requestedHeight = 0

    init {
        setZOrderOnTop(true)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        holder.addCallback(this)
        isFocusable = false
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w > 0 && h > 0) {
            val scale = minOf(1f, 1280f / w, 720f / h)
            val bufferWidth = (w * scale).roundToInt().coerceAtLeast(1)
            val bufferHeight = (h * scale).roundToInt().coerceAtLeast(1)
            if (bufferWidth != requestedWidth || bufferHeight != requestedHeight) {
                renderer?.close()
                renderer = null
                requestedWidth = bufferWidth
                requestedHeight = bufferHeight
                // Set the capped size before starting a worker against this surface.
                holder.setFixedSize(bufferWidth, bufferHeight)
            }
        }
        super.onSizeChanged(w, h, oldw, oldh)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        // surfaceChanged delivers the actual buffer geometry after creation.
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (width <= 0 || height <= 0 ||
            width != requestedWidth || height != requestedHeight) return
        if (renderer == null) {
            renderer = Renderer(holder)
        } else {
            renderer?.invalidate()
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        renderer?.close()
        renderer = null
    }

    fun exit(durationMs: Long, done: () -> Unit) {
        renderer?.exit(durationMs, done) ?: done()
    }

    private inner class Renderer(private val target: SurfaceHolder) : Choreographer.FrameCallback {
        private val thread = HandlerThread("DanPlusIntro").apply { start() }
        private val handler = Handler(thread.looper)
        private lateinit var clock: Choreographer
        private var scene: Scene? = null
        private var startedAt = -1L
        private var surfaceFailureSince = -1L
        private var exitAt = -1L
        private var exitDuration = 0L
        private var exitDone: (() -> Unit)? = null
        private var audioCued = false
        private var scheduled = false
        private var finished = false
        private val drawLock = ReentrantLock()
        @Volatile private var closed = false

        init {
            handler.post {
                if (closed) return@post
                clock = Choreographer.getInstance()
                val prepared = runCatching { Scene(context, seasonalTheme) }
                scene = prepared.getOrNull()
                if (scene == null) {
                    fail("prepare:" + prepared.exceptionOrNull()?.javaClass?.simpleName.orEmpty())
                } else {
                    schedule()
                }
            }
        }

        fun invalidate() { handler.post { schedule() } }

        fun exit(durationMs: Long, done: () -> Unit) {
            handler.post {
                if (finished || closed || startedAt < 0L) {
                    finished = true
                    main.post { done() }
                    return@post
                }
                exitDuration = durationMs
                exitDone = done
                schedule()
            }
        }

        fun close() {
            closed = true
            if (drawLock.tryLock(250L, TimeUnit.MILLISECONDS)) drawLock.unlock()
            handler.post {
                if (::clock.isInitialized) clock.removeFrameCallback(this)
                scene = null
                exitDone?.let { main.post { it() } }
                exitDone = null
                thread.quitSafely()
            }
        }

        private fun schedule() {
            if (!::clock.isInitialized || scheduled || closed || finished) return
            scheduled = true
            clock.postFrameCallback(this)
        }

        override fun doFrame(frameTimeNanos: Long) {
            scheduled = false
            if (closed || finished) return
            val art = scene ?: return
            val now = frameTimeNanos / 1_000_000L
            if (!target.surface.isValid) {
                recoverSurface(now, "surface_not_ready")
                return
            }
            val elapsed = if (startedAt < 0L) 0L else now - startedAt
            if (exitDone != null && exitAt < 0L) exitAt = now
            val exitProgress = when {
                exitAt < 0L -> 0f
                exitDuration <= 0L -> 1f
                else -> (now - exitAt).toFloat() / exitDuration
            }
            val alpha = 1f - DanPlusIntroTimeline.ease(exitProgress)
            val rendered = try {
                drawLock.lock()
                if (closed) return
                runCatching {
                    val surface = target.surface
                    val canvas = surface.lockHardwareCanvas()
                    try {
                        art.draw(canvas, if (reducedMotion) DanPlusIntroTimeline.HoldMs else elapsed, alpha)
                    } finally {
                        surface.unlockCanvasAndPost(canvas)
                    }
                }
            } finally {
                drawLock.unlock()
            }
            if (rendered.isFailure) {
                val error = rendered.exceptionOrNull()
                if (error is IllegalStateException || error is IllegalArgumentException) {
                    recoverSurface(now, "draw:" + error.javaClass.simpleName)
                } else {
                    fail("draw:" + error?.javaClass?.simpleName.orEmpty())
                }
                return
            }
            surfaceFailureSince = -1L
            if (startedAt < 0L) {
                startedAt = now
                main.post { if (!closed) onStarted() }
                Log.d("DanPlusIntro", "first_frame_posted")
            }
            if (!reducedMotion && exitDone == null && !audioCued && elapsed >= DanPlusIntroTimeline.AudioStartMs) {
                audioCued = true
                if (elapsed <= DanPlusIntroTimeline.AudioStartMs + 45L) {
                    main.post { if (!closed) onAudioCue() }
                }
            }
            if (exitProgress >= 1f) {
                finished = true
                exitDone?.let { main.post { it() } }
                exitDone = null
            } else if (exitAt >= 0L || (!reducedMotion && elapsed < DanPlusIntroTimeline.holdMs(seasonalTheme, soundEnabled))) {
                schedule()
            }
        }

        private fun recoverSurface(now: Long, reason: String) {
            if (surfaceFailureSince < 0L) surfaceFailureSince = now
            if (DanPlusIntroTimeline.shouldRetrySurface(now - surfaceFailureSince)) {
                schedule()
            } else {
                fail(reason)
            }
        }

        private fun fail(reason: String) {
            Log.w("DanPlusIntro", "renderer_fallback:" + reason)
            finished = true
            main.post { if (!closed) onFailed() }
            exitDone?.let { main.post { it() } }
            exitDone = null
        }
    }

    private class Scene(context: Context, private val seasonalTheme: String?) {
        private val resources = context.resources
        private val artwork = SignatureEditions.resolve(seasonalTheme)
        // A failed seasonal decode must go through the same-theme fallback,
        // not silently render the previous original logo.
        private val edition = artwork?.complete?.let { id ->
            val image = requireNotNull(BitmapFactory.decodeResource(resources, id,
                BitmapFactory.Options().apply { inSampleSize = 2 }))
            require(kotlin.math.abs(image.width - 3 * image.height) <= 2)
            image
        }
        private val logo: Bitmap = edition ?: requireNotNull(BitmapFactory.decodeResource(
            resources, SignatureEditions.introDrawable(seasonalTheme),
            BitmapFactory.Options().apply { inSampleSize = 2 }
        ))
        private val mask by lazy {
            BitmapShader(
                requireNotNull(BitmapFactory.decodeResource(resources, R.drawable.danplus_intro_crown_mask)),
                Shader.TileMode.CLAMP, Shader.TileMode.CLAMP
            )
        }
        private val backdrop = Paint().apply {
            shader = RadialGradient(640f, 340f, 742f, SeasonalIntroPolicy.background(seasonalTheme),
                floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)
        }
        private val seasonalPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val seasonalColors = SeasonalIntroPolicy.colors(seasonalTheme)
        private val cueColor = seasonalColors.firstOrNull() ?: Color.TRANSPARENT
        private val secondCueColor = seasonalColors.getOrNull(1) ?: cueColor
        private val leftCueGlow = RadialGradient(110f, 360f, 100f, cueColor, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        private val rightCueGlow = RadialGradient(1170f, 360f, 100f, secondCueColor, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        private val lowFog = LinearGradient(0f, 540f, 0f, 720f, Color.TRANSPARENT, secondCueColor, Shader.TileMode.CLAMP)
        private val logoPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val logoRect = RectF(224f, 221.333f, 1056f, 498.667f)
        private val sweep = LinearGradient(-65f, 0f, 40f, 70f,
            intArrayOf(Color.TRANSPARENT, 0x35FFE1A4, 0xEBFFF3CE.toInt(), 0x65FFCC68, Color.TRANSPARENT),
            floatArrayOf(0f, .50f, .58f, .68f, 1f), Shader.TileMode.CLAMP)
        private val sweepMatrix = Matrix()
        private val sweepPaint by lazy {
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = ComposeShader(mask, sweep, PorterDuff.Mode.SRC_IN)
            }
        }
        init {
            if (edition == null) sweepPaint
        }
        private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(0f, 0f, 25f, intArrayOf(0xFFFFF8DF.toInt(), 0xAAFFEBBC.toInt(), 0x38FFD182, 0x00FFCC70),
                floatArrayOf(0f, .15f, .44f, 1f), Shader.TileMode.CLAMP)
        }
        private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFF5D9.toInt() }
        private val star = Path().apply {
            moveTo(0f, -17f)
            quadTo(1f, -2f, 11f, 0f)
            quadTo(1f, 1f, 0f, 16f)
            quadTo(-1f, 1f, -11f, 0f)
            quadTo(-1f, -2f, 0f, -17f)
            close()
        }


        // Approved seasonal accents are composited BEHIND the complete wordmark.
        // No new surface, timer, asset lookup or audio engine is created.
        private fun drawSeasonalAccents(canvas: Canvas, theme: String, elapsed: Long, exitAlpha: Float) {
            if (seasonalColors.isEmpty()) return
            val audioElapsed = elapsed - DanPlusIntroTimeline.AudioStartMs
            val progress = (audioElapsed / DanPlusIntroTimeline.SeasonalAudioDurationMs.toFloat()).coerceIn(0f, 1f)
            val pulse = SeasonalIntroPolicy.cuePulse(theme, audioElapsed)
            val reveal = DanPlusIntroTimeline.ease(elapsed / 380f) * exitAlpha
            val strength = (.48f + .52f * pulse) * reveal
            seasonalPaint.shader = null
            seasonalPaint.style = Paint.Style.FILL
            for (i in 0 until SeasonalIntroPolicy.PARTICLE_COUNT) {
                val x = SeasonalIntroPolicy.x(i)
                val seedY = (31 + i * 67 % 626).toFloat()
                val radius = 1.6f + (i % 5) * .65f
                seasonalPaint.color = seasonalColors[i % seasonalColors.size]
                seasonalPaint.alpha = ((38 + i % 4 * 18) * strength).roundToInt().coerceIn(0, 255)
                when (theme) {
                    "christmas" -> {
                        val y = (seedY + 66f * progress) % 700f + 10f
                        canvas.drawCircle(x + sin((progress * 3 + i).toDouble()).toFloat() * 9f, y, radius, seasonalPaint)
                    }
                    "new_year" -> {
                        val y = 700f - (seedY + progress * 120f) % 680f
                        seasonalPaint.style = Paint.Style.STROKE
                        seasonalPaint.strokeWidth = 1.2f
                        canvas.drawCircle(x, y, radius * 1.7f, seasonalPaint)
                        seasonalPaint.style = Paint.Style.FILL
                    }
                    "carnival_br" -> {
                        val y = (seedY + progress * 75f) % 690f + 10f
                        seasonalPaint.style = Paint.Style.STROKE
                        seasonalPaint.strokeWidth = 2.2f
                        canvas.drawArc(x - 13f, y - 8f, x + 13f, y + 12f,
                            i * 43f + progress * 65f, 112f, false, seasonalPaint)
                        seasonalPaint.style = Paint.Style.FILL
                    }
                    "easter" -> {
                        val y = (seedY + progress * 44f) % 690f + 10f
                        canvas.drawOval(x - radius, y - radius * 1.5f, x + radius, y + radius * 1.5f, seasonalPaint)
                    }
                    "festa_junina" -> {
                        val y = 710f - (seedY * .53f + progress * 130f) % 350f
                        canvas.drawCircle(x + sin((progress * 5 + i).toDouble()).toFloat() * 12f, y, radius * .84f, seasonalPaint)
                    }
                    "valentines_br" -> {
                        val y = (seedY + progress * 38f) % 690f + 10f
                        canvas.drawCircle(x, y, radius * 1.35f, seasonalPaint)
                    }
                    "halloween" -> {
                        val y = 570f + (i * 29 % 125)
                        canvas.drawOval(x - 14f, y - 3f, x + 14f, y + 3f, seasonalPaint)
                    }
                }
            }
            // Local, subtle cue highlights outside the central artwork safe rectangle.
            // Gradients soften the edge; their alpha is capped even at a full cue.
            if (pulse > 0f) {
                seasonalPaint.style = Paint.Style.FILL
                seasonalPaint.shader = leftCueGlow
                seasonalPaint.alpha = (pulse * reveal * 88f).roundToInt().coerceIn(0, 88)
                canvas.drawCircle(110f, 360f, 100f, seasonalPaint)
                seasonalPaint.shader = rightCueGlow
                canvas.drawCircle(1170f, 360f, 100f, seasonalPaint)
            }
            if (theme == "halloween") {
                seasonalPaint.shader = lowFog
                seasonalPaint.alpha = ((48f + 27f * pulse) * reveal).roundToInt().coerceIn(0, 75)
                canvas.drawRect(0f, 540f, 1280f, 720f, seasonalPaint)
            }
            seasonalPaint.shader = null
            seasonalPaint.style = Paint.Style.FILL
        }

        fun draw(canvas: Canvas, elapsed: Long, exitAlpha: Float) {
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            if (exitAlpha <= 0f) return
            val save = canvas.save()
            canvas.scale(canvas.width / 1280f, canvas.height / 720f)
            backdrop.alpha = (255 * exitAlpha).roundToInt()
            canvas.drawRect(0f, 0f, 1280f, 720f, backdrop)
            if (edition != null && seasonalTheme != null) {
                drawSeasonalAccents(canvas, seasonalTheme, elapsed, exitAlpha)
            }
            if (edition == null && seasonalTheme != "christmas" && seasonalColors.isNotEmpty()) {
                val progress = (elapsed.toFloat() / DanPlusIntroTimeline.HoldMs).coerceIn(0f, 1f)
                val opacity = DanPlusIntroTimeline.ease(progress * 3f) * exitAlpha
                for (i in 0 until SeasonalIntroPolicy.PARTICLE_COUNT) {
                    val x = SeasonalIntroPolicy.x(i)
                    val y = SeasonalIntroPolicy.y(i, progress)
                    seasonalPaint.color = seasonalColors[i % seasonalColors.size]
                    seasonalPaint.alpha = (opacity * (75 + (i % 4) * 35)).roundToInt()
                    canvas.drawCircle(x, y, 2f + i % 3, seasonalPaint)
                }
            }
            val alpha = exitAlpha * DanPlusIntroTimeline.ease(elapsed / 490f)
            logoPaint.alpha = (alpha * 255).roundToInt()
            canvas.drawBitmap(logo, null, logoRect, logoPaint)
            if (edition == null && elapsed in DanPlusIntroTimeline.SweepStartMs until DanPlusIntroTimeline.SweepEndMs) {
                val progress = (elapsed - DanPlusIntroTimeline.SweepStartMs) / 585f
                val crownSave = canvas.save()
                canvas.translate(logoRect.left, logoRect.top)
                canvas.scale(832f / 2172f, 832f / 2172f)
                sweepMatrix.setTranslate(36f + 546f * progress, 0f)
                sweep.setLocalMatrix(sweepMatrix)
                sweepPaint.alpha = (sin(PI * progress) * .91 * alpha * 255).roundToInt()
                canvas.drawRect(0f, 0f, 543f, 399f, sweepPaint)
                canvas.restoreToCount(crownSave)
            }
            if (edition == null && elapsed in DanPlusIntroTimeline.GlintStartMs until DanPlusIntroTimeline.GlintEndMs) {
                val t = elapsed - DanPlusIntroTimeline.GlintStartMs
                val intensity = DanPlusIntroTimeline.ease(t / 48f) *
                    (1f - DanPlusIntroTimeline.ease((t - 48L) / 392f))
                val glintSave = canvas.save()
                canvas.translate(logoRect.left + 832f * 493f / 2172f, logoRect.top + 832f * 155f / 2172f)
                glow.alpha = (intensity * alpha * 255).roundToInt()
                canvas.drawCircle(0f, 0f, 25f, glow)
                canvas.rotate(-10.3f)
                starPaint.alpha = glow.alpha
                canvas.drawPath(star, starPaint)
                canvas.restoreToCount(glintSave)
            }
            canvas.restoreToCount(save)
        }
    }
}
