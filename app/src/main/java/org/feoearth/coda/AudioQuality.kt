// SPDX-License-Identifier: AGPL-3.0-or-later
// Audio tier identifiers follow Coda's unified audio-quality settings.
package org.feoearth.coda

enum class AudioQuality(val wire: String, val label: String) {
    Standard("standard", "标准"),
    Higher("higher", "较高"),
    Extra("exhigh", "极高"),
    Lossless("lossless", "无损"),
    HiRes("hires", "Hi-Res"),
    Effect("jyeffect", "高清臻音"),
    Spatial("sky", "沉浸环绕声"),
    Master("jymaster", "超清母带");

    fun tiers(): List<AudioQuality> = entries.take(ordinal + 1).asReversed()

    companion object {
        fun fromWire(value: String?) = entries.firstOrNull { it.wire == value } ?: Standard
    }
}
