package org.feoearth.coda

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.util.Half
import android.util.LruCache
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt

internal class FluidTexture(val raw: Bitmap, val canvas: Bitmap, val feathered: Bitmap, val motif: Bitmap) {
    val width get() = raw.width
    val height get() = raw.height

    companion object {
        private val cache = object : LruCache<String, FluidTexture>(8 * 1024 * 1024) {
            override fun sizeOf(key: String, value: FluidTexture) =
                value.raw.allocationByteCount + value.canvas.allocationByteCount +
                    value.feathered.allocationByteCount + value.motif.allocationByteCount
        }

        suspend fun load(context: Context, url: String): FluidTexture? {
            cache.get(url)?.let { return it }
            val request = ImageRequest.Builder(context).data(coverUrl(url, 384))
                .size(320).precision(Precision.INEXACT).allowHardware(false).build()
            val decoded = context.imageLoader.execute(request).image?.toBitmap() ?: return null
            return withContext(Dispatchers.Default) {
                cache.get(url) ?: prepare(decoded).also { cache.put(url, it) }
            }
        }

        private fun prepare(source: Bitmap): FluidTexture {
            val scale = minOf(1f, 320f / maxOf(source.width, source.height))
            val w = (source.width * scale).roundToInt().coerceAtLeast(1)
            val h = (source.height * scale).roundToInt().coerceAtLeast(1)
            val bitmap = Bitmap.createScaledBitmap(source, w, h, true)
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val layer = FloatArray(w * h * 3)
            val scratch = FloatArray(layer.size)
            for (i in pixels.indices) {
                val pixel = pixels[i]
                val alpha = (pixel ushr 24) / 255f
                layer[i * 3] = linear[(pixel shr 16) and 255] * alpha
                layer[i * 3 + 1] = linear[(pixel shr 8) and 255] * alpha
                layer[i * 3 + 2] = linear[pixel and 255] * alpha
            }
            blur(layer, scratch, w, h, horizontal = true)
            blur(scratch, layer, w, h, horizontal = false)
            val half = ByteBuffer.allocateDirect(w * h * 8).order(ByteOrder.nativeOrder())
            val edge = IntArray(pixels.size)
            val motif = IntArray(pixels.size)
            for (i in pixels.indices) {
                val r = srgb(layer[i * 3])
                val g = srgb(layer[i * 3 + 1])
                val b = srgb(layer[i * 3 + 2])
                putHalfPixel(half, r, g, b)
                val color = (byte(r) shl 16) or (byte(g) shl 8) or byte(b)
                pixels[i] = (255 shl 24) or color
                val x = (i % w + .5f) / w
                val y = (i / w + .5f) / h
                val marginX = minOf(x, 1f - x)
                val marginY = minOf(y, 1f - y)
                edge[i] = (byte(fluidSmooth(0f, .24f, minOf(marginX, marginY))) shl 24) or color
                motif[i] = (byte(fluidSmooth(0f, .18f, marginX) * fluidSmooth(0f, .18f, marginY)) shl 24) or color
            }
            // Half-float matches the upstream blur upload. Canvas uses pre-feathered
            // 8-bit siblings to avoid a per-frame mask pass on API 26–32.
            val raw = Bitmap.createBitmap(w, h, Bitmap.Config.RGBA_F16, false, ColorSpace.get(ColorSpace.Named.SRGB))
            half.rewind()
            raw.copyPixelsFromBuffer(half)
            return FluidTexture(raw, Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888),
                Bitmap.createBitmap(edge, w, h, Bitmap.Config.ARGB_8888),
                Bitmap.createBitmap(motif, w, h, Bitmap.Config.ARGB_8888))
        }

        // RGBA_F16 consumes the raw encoding of each half-float channel.
        @SuppressLint("HalfFloat")
        private fun putHalfPixel(buffer: ByteBuffer, r: Float, g: Float, b: Float) {
            buffer.putShort(Half.toHalf(r))
            buffer.putShort(Half.toHalf(g))
            buffer.putShort(Half.toHalf(b))
            buffer.putShort(Half.toHalf(1f))
        }

        private fun blur(input: FloatArray, output: FloatArray, w: Int, h: Int, horizontal: Boolean) {
            for (y in 0 until h) for (x in 0 until w) {
                val index = (y * w + x) * 3
                var r = 0f
                var g = 0f
                var b = 0f
                for (i in gaussian.indices) {
                    val step = i - gaussian.size / 2
                    val sx = if (horizontal) (x + step).coerceIn(0, w - 1) else x
                    val sy = if (horizontal) y else (y + step).coerceIn(0, h - 1)
                    val at = (sy * w + sx) * 3
                    val weight = gaussian[i]
                    r += input[at] * weight
                    g += input[at + 1] * weight
                    b += input[at + 2] * weight
                }
                output[index] = r
                output[index + 1] = g
                output[index + 2] = b
            }
        }

        private val gaussian = FloatArray(85) { exp(-((it - 42f) / 14f).pow(2) / 2f) }.let { values ->
            val sum = values.sum()
            FloatArray(values.size) { values[it] / sum }
        }
        private val linear = FloatArray(256) {
            val s = it / 255f
            if (s <= .04045f) s / 12.92f else ((s + .055f) / 1.055f).pow(2.4f)
        }
        private fun srgb(x: Float) = if (x <= .0031308f) 12.92f * x else 1.055f * x.pow(1f / 2.4f) - .055f
        private fun byte(value: Float) = (value.coerceIn(0f, 1f) * 255f).roundToInt()
    }
}

internal fun fluidSmooth(start: Float, end: Float, value: Float): Float {
    val x = ((value - start) / (end - start)).coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}
