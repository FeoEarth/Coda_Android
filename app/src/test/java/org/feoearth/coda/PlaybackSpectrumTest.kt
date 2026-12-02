package org.feoearth.coda

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackSpectrumTest {
    @Test
    fun silenceHasNoEnergyAndDominantTonesLandInTheirOwnBands() {
        val size = 2048
        val rate = 48_000
        val analyzer = SpectrumAnalyzer(size)
        assertEquals(List(PLAYBACK_BANDS) { 0f }, analyzer.bands(FloatArray(size), rate))
        listOf(47, 117, 281, 937, 2600, 7000).forEachIndexed { band, frequency ->
            val samples = FloatArray(size) { (sin(2 * PI * frequency * it / rate) * .25).toFloat() }
            val bands = analyzer.bands(samples, rate)
            assertEquals("Tone at ${frequency}Hz", band, bands.indices.maxBy { bands[it] })
            assertTrue(bands[band] > .3f)
        }
        assertEquals(List(PLAYBACK_BANDS) { 0f }, analyzer.bands(FloatArray(size), rate))
    }
}
