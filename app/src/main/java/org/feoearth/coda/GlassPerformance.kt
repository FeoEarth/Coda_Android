package org.feoearth.coda

internal enum class GlassMode(val title: String) {
    Auto("自动"), On("开启"), Off("关闭"),
}

internal enum class GlassTier(val title: String) {
    Translucent("半透明材质"), Haze("Haze 兼容玻璃"), Blur("Backdrop 基础模糊"),
    Reduced("Backdrop 节能玻璃"), Full("Backdrop 完整玻璃");

    val usesBackdrop get() = this >= Blur
    val usesLens get() = this >= Reduced

    fun atMost(cap: GlassTier) = minOf(this, cap)
}

internal fun glassPlatformTier(api: Int, hardware: Boolean, blur: Boolean, shader: Boolean): GlassTier = when {
    !hardware -> GlassTier.Translucent
    api < 31 || !blur -> GlassTier.Haze
    api < 33 || !shader -> GlassTier.Blur
    else -> GlassTier.Full
}

/** Samples only frames the app actually rendered. Pauses break the evidence window. */
internal class GlassPerformance(initial: GlassTier) {
    var preferred = initial
        private set
    var stable = initial
        private set
    private var since = 0L
    private var last = 0L
    private var frames = 0
    private var late = 0
    private var gpuLate = 0
    private var headroom = 0
    private var poorWindows = 0
    private var goodWindows = 0
    private var cooldownUntil = 0L

    fun restart(tier: GlassTier) {
        preferred = tier
        stable = tier
        cooldownUntil = 0L
        interrupt()
    }

    fun interrupt() {
        clearWindow()
        last = 0L
        poorWindows = 0
        goodWindows = 0
    }

    fun frame(time: Long, duration: Long, budget: Long, gpuWork: Long, cpuStall: Long, cap: GlassTier, mode: GlassMode) {
        if (mode == GlassMode.Off || budget <= 0 || duration <= 0 || preferred > cap) return
        // A slow layout or main-thread scheduling delay is weak evidence about the GPU.
        val gpuBusy = gpuWork >= budget * .72
        if (cpuStall > budget * .65 && !gpuBusy) return
        if (last != 0L && (time - last > 500L || frames > 0 && time - since > 5_000L)) interrupt()
        last = time
        if (frames == 0) since = time
        frames++
        if (duration > budget * 1.10) {
            late++
            if (gpuBusy) gpuLate++
        }
        if (duration <= budget * .78) headroom++
        if (time - since < 2_000L || frames < 60) return

        val poor = if (mode == GlassMode.On) late * 100 >= frames * 60 && gpuLate * 100 >= frames * 48
            else late * 100 >= frames * 27 && gpuLate * 100 >= frames * 16
        val good = late * 100 <= frames * 5 && headroom * 100 >= frames * 82
        poorWindows = if (poor) poorWindows + 1 else 0
        goodWindows = if (good) goodWindows + 1 else 0
        clearWindow()

        if (mode == GlassMode.Auto && goodWindows >= 2) stable = preferred
        if (time < cooldownUntil) return
        when {
            poorWindows >= 3 && preferred > GlassTier.Translucent -> {
                preferred = GlassTier.entries[preferred.ordinal - 1]
                cooldownUntil = time + 25_000L
                interrupt()
            }
            goodWindows >= 5 && preferred < cap -> {
                preferred = GlassTier.entries[preferred.ordinal + 1]
                cooldownUntil = time + 70_000L
                interrupt()
            }
        }
    }

    private fun clearWindow() {
        frames = 0
        late = 0
        gpuLate = 0
        headroom = 0
    }
}
