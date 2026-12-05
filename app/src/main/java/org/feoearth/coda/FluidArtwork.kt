package org.feoearth.coda

import android.content.Context
import android.database.ContentObserver
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

@Composable
internal fun FluidArtwork(trackId: String?, url: String?, animate: Boolean, playing: Boolean) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val mode = LocalFluidBackgroundSettings.current?.mode ?: FluidBackgroundMode.Auto
    val power = rememberFluidPower()
    val reduced = rememberPlayerReduceMotion() || mode == FluidBackgroundMode.Off
    val targetDark = if (isSystemInDarkTheme()) 1f else 0f
    val contrast = rememberFluidContrast(context)
    val refresh = rememberFluidRefreshRate()
    val scene = remember { FluidScene(targetDark) }

    val loaded by produceState<FluidTexture?>(null, context, url) {
        value = if (url == null) null else try {
            FluidTexture.load(context, url)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: RuntimeException) {
            Log.w("FluidArtwork", "Cover preparation failed", error)
            null
        }
    }

    val shader by produceState<FluidRenderer?>(null, context) {
        if (Build.VERSION.SDK_INT >= 33) value = withContext(Dispatchers.Default) {
            try {
                AgslFluidRenderer(context)
            } catch (error: RuntimeException) {
                Log.w("FluidArtwork", "Using Canvas because AGSL did not initialize", error)
                null
            }
        }
    }
    val ceiling = when {
        power.lowPower || power.overheated || mode == FluidBackgroundMode.Low -> FluidQuality.Lite
        shader != null -> FluidQuality.Shader
        else -> FluidQuality.Mesh
    }
    SideEffect {
        scene.setTrack(trackId)
        scene.setCover(loaded, fade = !reduced && !power.critical)
        if (reduced || power.critical) scene.setStatic(targetDark)
    }
    LaunchedEffect(scene, lifecycle, animate, playing, ceiling, mode, reduced, power.critical, targetDark, contrast, refresh, loaded, trackId) {
        if (loaded == null || !animate || reduced || power.critical) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val source = PlaybackSpectrumSource
            if (playing && source.readers.incrementAndGet() == 1) source.invalidate()
            try {
                val budget = (1_000_000_000L / refresh.coerceAtLeast(1f)).toLong()
                var last = 0L
                var continueFrames = true
                while (continueFrames) {
                    withFrameNanos { now ->
                        if (last == 0L) scene.assessment.resume(now)
                        val interval = if (last == 0L) 0L else now - last
                        last = now
                        val dt = (interval / 1_000_000_000f).coerceIn(0f, .1f)
                        if (playing && scene.previous == null) {
                            scene.assessment.frame(now, interval, budget, ceiling,
                                preferQuality = mode == FluidBackgroundMode.High)
                        }
                        val peaks = if (playing) source.takePeaks(now, trackId) else null
                        val levels = if (playing) source.levels(now, trackId) else null
                        scene.motion.advance(dt, levels, peaks?.bass ?: 0f, peaks?.melody ?: 0f, flowing = playing)
                        scene.step(dt, targetDark)
                        continueFrames = playing || scene.previous != null || !scene.motion.atRest ||
                            abs(scene.dark - targetDark) > .001f
                    }
                }
            } finally {
                if (playing && source.readers.decrementAndGet() == 0) source.invalidate()
            }
        }
    }

    Spacer(Modifier.fillMaxSize().drawWithCache {
        val fallback = Brush.radialGradient(listOf(Color(0xFF4A475D), Color(0xFF22202B)),
            center = Offset(size.width * .44f, size.height * .39f), radius = size.maxDimension.coerceAtLeast(1f) * .86f)
        onDrawBehind {
            scene.drawVersion
            val cover = scene.current
            if (cover == null) drawRect(fallback)
            else if (size.minDimension > 0f) {
                scene.draw(drawContext.canvas.nativeCanvas, size.width, size.height, cover, shader, ceiling, contrast)
            }
        }
    })
}

private class FluidScene(initialDark: Float) {
    val motion = FluidMotion()
    val assessment = FluidFrameQuality()
    private val mesh by lazy { CanvasFluidRenderer(16) }
    private val lite by lazy { CanvasFluidRenderer(7, lite = true) }
    private var shaderFailed = false
    private var trackId: String? = null
    var current: FluidTexture? = null
        private set
    var previous: FluidTexture? = null
        private set
    private var requested: FluidTexture? = null
    private var seconds = .6f
    var dark = initialDark
        private set
    var drawVersion by mutableIntStateOf(0)
        private set

    fun setTrack(id: String?) {
        if (trackId == id) return
        trackId = id
        motion.silence()
        drawVersion++
    }

    fun setCover(texture: FluidTexture?, fade: Boolean) {
        if (requested === texture) return
        requested = texture
        // Finish the current dissolve before switching to the latest queued cover.
        if (previous != null && fade) return
        replaceCover(texture, fade)
    }

    private fun replaceCover(texture: FluidTexture?, fade: Boolean) {
        val old = current
        current = texture
        previous = if (fade && texture != null && texture !== old) old else null
        seconds = if (previous == null) .6f else 0f
        drawVersion++
    }

    fun setStatic(targetDark: Float) {
        if (dark == targetDark && previous == null && requested === current && motion.atRest) return
        motion.silence()
        dark = targetDark
        replaceCover(requested, fade = false)
    }

    fun step(dt: Float, targetDark: Float) {
        dark += (targetDark - dark) * fluidResponse(dt, .25f)
        if (previous != null) {
            seconds += dt
            if (seconds >= .6f) {
                previous = null
                if (requested !== current) replaceCover(requested, fade = true)
            }
        }
        drawVersion++
    }

    fun draw(canvas: android.graphics.Canvas, width: Float, height: Float, cover: FluidTexture, shader: FluidRenderer?,
        ceiling: FluidQuality, contrast: Boolean) {
        val tier = minOf(assessment.preferred, ceiling)
        val blend = fluidSmooth(0f, .6f, seconds)
        if (tier == FluidQuality.Shader && shader != null && !shaderFailed && canvas.isHardwareAccelerated) {
            try {
                shader.draw(canvas, width, height, cover, previous, blend, motion, dark, contrast)
                return
            } catch (error: RuntimeException) {
                shaderFailed = true
                Log.w("FluidArtwork", "Using Canvas after shader draw failure", error)
            }
        }
        val renderer = if (tier == FluidQuality.Lite) lite else mesh
        renderer.draw(canvas, width, height, cover, previous, blend, motion, dark, contrast)
    }
}

@Composable
private fun rememberFluidRefreshRate(): Float {
    val view = LocalView.current
    val manager = remember(view) { view.context.getSystemService(DisplayManager::class.java) }
    var refresh by remember(view) { mutableFloatStateOf(view.display?.refreshRate ?: 60f) }
    DisposableEffect(view, manager) {
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                view.display?.takeIf { it.displayId == displayId }?.let { refresh = it.refreshRate }
            }
        }
        manager.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        onDispose { manager.unregisterDisplayListener(listener) }
    }
    return refresh
}

@Composable
private fun rememberFluidContrast(context: Context): Boolean {
    val resolver = context.contentResolver
    val setting = "high_text_contrast_enabled"
    fun current() = Settings.Secure.getInt(resolver, setting, 0) != 0
    var enabled by remember(resolver) { mutableStateOf(current()) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { enabled = current() }
        }
        resolver.registerContentObserver(Settings.Secure.getUriFor(setting), false, observer)
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return enabled
}
