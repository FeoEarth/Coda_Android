// SPDX-License-Identifier: AGPL-3.0-or-later
package org.feoearth.coda

import org.json.JSONArray
import org.json.JSONObject

internal data class SearchKeyword(val text: String, val collection: CatalogEntry? = null, val track: Track? = null)

internal object SearchKeywords {
    fun load(provider: MusicProvider, keyword: String): List<SearchKeyword> {
        val query = keyword.trim()
        if (query.length > 150) return emptyList()
        val words = when (provider) {
            MusicProvider.Netease -> Netease.searchKeywords(query).map { SearchKeyword(it) }
            MusicProvider.QQ -> QQMusic.searchKeywords(query).map { SearchKeyword(it) }
            MusicProvider.Kugou -> Kugou.searchKeywords(query).map { SearchKeyword(it) }
            MusicProvider.Bodian -> Bodian.searchKeywords(query).map { SearchKeyword(it) }
            MusicProvider.Qishui -> Qishui.searchKeywords(query)
        }
        return select(words, query)
    }

    fun select(words: List<SearchKeyword>, query: String): List<SearchKeyword> = words.asSequence()
        .map { it.copy(text = it.text.trim()) }
        .filter { it.text.isNotEmpty() && (it.text != query || it.collection != null || it.track != null) }
        .distinctBy(SearchKeyword::text)
        .take(8)
        .toList()

    fun netease(body: JSONObject, queryIsBlank: Boolean): List<String> {
        if (queryIsBlank) return listOfNotNull(body.optJSONObject("data")?.string("realkeyword", "showKeyword"))
        val result = body.optJSONObject("result") ?: return emptyList()
        return CatalogKind.entries.flatMap { kind ->
            result.optJSONArray(kind.responseKey).objects().mapNotNull { it.string("name") }
        }
    }

    fun qq(body: JSONObject, queryIsBlank: Boolean): List<String> = if (queryIsBlank) {
        body.optJSONArray("vec_hotkey").objects().mapNotNull { it.string("query") }
    } else {
        body.optJSONArray("items").objects().filter { it.optInt("type", -1) == 0 }
            .mapNotNull { it.string("hint") }
    }

    fun kugou(body: JSONObject, queryIsBlank: Boolean): List<String> = if (queryIsBlank) {
        body.optJSONObject("data")?.optJSONArray("list")?.optJSONObject(0)?.optJSONArray("keywords")
            .objects().mapNotNull { it.string("keyword")?.let(::cleanKugou) }
    } else buildList {
        visitObjects(body) { it.string("HintInfo", "hintinfo")?.let { hint -> add(cleanKugou(hint)) } != null }
    }

    private fun cleanKugou(word: String): String = word.replace(htmlTag, "")
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace(audioExtension, "")
        .replace(whitespace, " ").trim()

    private val htmlTag = Regex("<[^>]+>")
    private val audioExtension = Regex("[.](mp3|flac|m4a|aac|ogg|wav)$", RegexOption.IGNORE_CASE)
    private val whitespace = Regex("\\s+")

    fun bodian(body: JSONObject, queryIsBlank: Boolean): List<String> = if (queryIsBlank) {
        body.optJSONArray("hotWord").objects().sortedBy { it.optInt("sort") }.mapNotNull { it.string("key") }
    } else body.optJSONArray("resultList").objects().mapNotNull { it.string("relword") }

    fun visitObjects(
        value: Any?, depth: Int = 0, onText: (String) -> Unit = {}, consume: (JSONObject) -> Boolean,
    ) {
        if (depth >= 6) return
        when (value) {
            is String -> onText(value)
            is JSONArray -> for (index in 0 until value.length()) visitObjects(value.opt(index), depth + 1, onText, consume)
            is JSONObject -> if (!consume(value)) {
                value.keys().asSequence().filterNot { it in serviceMetadata }.sorted().forEach {
                    val child = value.opt(it)
                    if (child is JSONObject || child is JSONArray) visitObjects(child, depth + 1, onText, consume)
                }
            }
        }
    }

    private val serviceMetadata = setOf("status_info", "log_pb", "extra")
}
