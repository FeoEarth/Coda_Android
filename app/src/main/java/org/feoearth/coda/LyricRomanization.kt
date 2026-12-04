// SPDX-License-Identifier: AGPL-3.0-or-later
package org.feoearth.coda

import java.text.Normalizer

/** Keep provider readings first. Without a dictionary, only transcribe unambiguous kana. */
internal object LyricRomanization {
    private val kanaCode = Regex("[ぁ-ゖァ-ヺｦ-ﾟ]")
    private val katakana = Regex("[ァ-ヶ]")
    private val basic = mapOf(
        'あ' to "a", 'い' to "i", 'う' to "u", 'え' to "e", 'お' to "o",
        'か' to "ka", 'き' to "ki", 'く' to "ku", 'け' to "ke", 'こ' to "ko",
        'さ' to "sa", 'し' to "shi", 'す' to "su", 'せ' to "se", 'そ' to "so",
        'た' to "ta", 'ち' to "chi", 'つ' to "tsu", 'て' to "te", 'と' to "to",
        'な' to "na", 'に' to "ni", 'ぬ' to "nu", 'ね' to "ne", 'の' to "no",
        'は' to "ha", 'ひ' to "hi", 'ふ' to "fu", 'へ' to "he", 'ほ' to "ho",
        'ま' to "ma", 'み' to "mi", 'む' to "mu", 'め' to "me", 'も' to "mo",
        'や' to "ya", 'ゆ' to "yu", 'よ' to "yo",
        'ら' to "ra", 'り' to "ri", 'る' to "ru", 'れ' to "re", 'ろ' to "ro",
        'わ' to "wa", 'ゐ' to "wi", 'ゑ' to "we", 'を' to "o", 'ん' to "n",
        'が' to "ga", 'ぎ' to "gi", 'ぐ' to "gu", 'げ' to "ge", 'ご' to "go",
        'ざ' to "za", 'じ' to "ji", 'ず' to "zu", 'ぜ' to "ze", 'ぞ' to "zo",
        'だ' to "da", 'ぢ' to "ji", 'づ' to "zu", 'で' to "de", 'ど' to "do",
        'ば' to "ba", 'び' to "bi", 'ぶ' to "bu", 'べ' to "be", 'ぼ' to "bo",
        'ぱ' to "pa", 'ぴ' to "pi", 'ぷ' to "pu", 'ぺ' to "pe", 'ぽ' to "po",
        'ぁ' to "a", 'ぃ' to "i", 'ぅ' to "u", 'ぇ' to "e", 'ぉ' to "o", 'ゔ' to "vu",
    )
    private val contracted = buildMap {
        val prefixes = mapOf('き' to "ky", 'し' to "sh", 'ち' to "ch", 'に' to "ny", 'ひ' to "hy",
            'み' to "my", 'り' to "ry", 'ぎ' to "gy", 'じ' to "j", 'び' to "by", 'ぴ' to "py")
        for ((kana, latin) in prefixes) for ((small, vowel) in mapOf('ゃ' to 'a', 'ゅ' to 'u', 'ょ' to 'o')) {
            put("$kana$small", "$latin$vowel")
        }
        putAll(mapOf("ふぁ" to "fa", "ふぃ" to "fi", "ふぇ" to "fe", "ふぉ" to "fo",
            "てぃ" to "ti", "でぃ" to "di", "しぇ" to "she", "じぇ" to "je", "ちぇ" to "che",
            "うぃ" to "wi", "うぇ" to "we", "うぉ" to "wo", "とぅ" to "tu", "どぅ" to "du"))
    }

    fun isJapanese(lines: List<String>): Boolean {
        val nonblank = lines.filter(String::isNotBlank)
        val kana = nonblank.count(kanaCode::containsMatchIn)
        return kana >= 3 || (kana > 0 && kana * 5 >= nonblank.size)
    }

    fun kana(text: String): String? {
        if (!kanaCode.containsMatchIn(text) ||
            text.codePoints().anyMatch { Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN }) return null
        val input = katakana.replace(Normalizer.normalize(text, Normalizer.Form.NFKC)) {
            (it.value.single().code - 0x60).toChar().toString()
        }
        val result = StringBuilder()
        var cursor = 0
        var doubled = false
        while (cursor < input.length) {
            val unit = input[cursor]
            val pair = input.substring(cursor, (cursor + 2).coerceAtMost(input.length))
            val combined = contracted[pair]
            val term = combined ?: basic[unit]
            when {
                term != null -> {
                    if (doubled) result.append(if (term.startsWith("ch")) 't' else term.first())
                    result.append(term)
                    if (unit == 'ん' && input.getOrNull(cursor + 1)?.let { it in "あいうえおやゆよ" } == true) result.append('\'')
                    doubled = false
                }
                unit == 'っ' -> doubled = true
                unit == 'ー' -> result.lastOrNull()?.takeIf { it in "aiueo" }?.let(result::append)
                unit in 'ぁ'..'ゖ' -> return null
                else -> {
                    result.append(unit)
                    doubled = false
                }
            }
            cursor += if (combined == null) 1 else 2
        }
        return result.toString().takeIf { it.isNotBlank() && it != text }
    }
}
