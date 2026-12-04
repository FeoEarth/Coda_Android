// SPDX-License-Identifier: AGPL-3.0-or-later
package org.feoearth.coda

import java.text.Normalizer
import java.util.Locale

internal object LyricTextIdentity {
    private val characters by lazy { dictionary("TSCharacters") }
    private val phrases by lazy { dictionary("TSPhrases").entries.groupBy { it.key.first() }
        .mapValues { (_, values) -> values.sortedByDescending { it.key.length } } }

    private fun dictionary(name: String): Map<String, String> =
        javaClass.getResourceAsStream("/lyrics/$name.txt")?.bufferedReader(Charsets.UTF_8)?.useLines { rows ->
            rows.filter { '\t' in it && !it.startsWith('#') }.associate {
                val key = it.substringBefore('\t')
                // OpenCC lists alternatives in priority order.
                key to it.substringAfter('\t').substringBefore(' ')
            }
        }.orEmpty()

    fun simplified(text: String): String {
        if (text.none { it.code >= 0x2e80 }) return text
        return buildString(text.length) {
            var index = 0
            while (index < text.length) {
                val phrase = phrases[text[index]]?.firstOrNull { text.startsWith(it.key, index) }
                if (phrase != null) {
                    append(phrase.value)
                    index += phrase.key.length
                } else {
                    val point = text.codePointAt(index)
                    val unit = String(Character.toChars(point))
                    append(characters[unit] ?: unit)
                    index += unit.length
                }
            }
        }
    }

    fun key(text: String): String = buildString {
        val folded = Normalizer.normalize(simplified(text).lowercase(Locale.ROOT), Normalizer.Form.NFKD)
        folded.codePoints().forEachOrdered { if (Character.isLetterOrDigit(it)) appendCodePoint(it) }
    }

    fun artist(name: String): String = key(chineseArtist(name))

    fun chineseArtist(name: String): String = simplified(name.map { shinjitai[it] ?: it }.joinToString(""))

    // Alternate Japanese spellings present in Chinese music catalogs, as in Coda.
    private val shinjitai = mapOf(
        '譲' to '让', '沢' to '泽', '浜' to '滨', '広' to '广', '歩' to '步', '竜' to '龙', '桜' to '樱',
        '恵' to '惠', '斎' to '斋', '斉' to '齐', '辺' to '边', '邉' to '边', '渕' to '渊', '栄' to '荣',
        '亜' to '亚', '円' to '圆', '駅' to '驿', '嶋' to '岛', '嶌' to '岛', '徳' to '德', '瀬' to '濑',
        '滝' to '泷', '鉄' to '铁', '塚' to '冢', '剣' to '剑', '薫' to '薰', '黒' to '黑', '涼' to '凉',
        '霊' to '灵', '聡' to '聪', '伝' to '传', '継' to '继', '続' to '续', '対' to '对', '単' to '单',
        '戦' to '战', '鶴' to '鹤', '亀' to '龟', '髙' to '高', '﨑' to '崎', '実' to '实', '穂' to '穗',
        '県' to '县', '険' to '险', '検' to '检', '験' to '验', '楽' to '乐', '気' to '气', '帰' to '归',
        '団' to '团', '様' to '样', '経' to '经', '総' to '总', '読' to '读', '顕' to '显', '芸' to '艺',
    )
}
