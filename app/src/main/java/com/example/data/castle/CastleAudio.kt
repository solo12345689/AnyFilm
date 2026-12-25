/*
 * Portions of CastleAudio, CastleHlsAudio, CastlePlayback and CastleAudioTest
 * are adapted under the following license.
 *
 * MIT License
 *
 * Copyright (c) 2026 SNSR (CineVault)
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

package com.example.data.castle

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject

/** A selection belongs to this getVideo2 response, never to another season or a cached detail. */
data class CastleAudio(
    val id: String,
    val language: String?,
    val embeddedIndex: Int?,
    val embeddedCount: Int,
    val individual: Boolean,
    val audioUrl: String? = null
) {
    /** Keep the original positions, including unsupported tracks. Never override a conflicting tag. */
    fun choose(languages: List<String?>, supported: (Int) -> Boolean = { true }): Int? {
        val tags = languages.map(::audioTag)
        if (language != null) {
            tags.indices.firstOrNull { tags[it] == language && supported(it) }?.let { return it }
        }
        if (tags.size == 1 && tags[0] == null && supported(0) &&
            (individual || audioUrl != null || (embeddedCount == 1 && embeddedIndex == 0))) return 0
        return embeddedIndex?.takeIf {
            !individual && audioUrl == null && tags.size == embeddedCount &&
                it in tags.indices && tags[it] == null && supported(it)
        }
    }

    companion object {
        val ids = mapOf(
            "english" to "1003", "hindi" to "1018", "tamil" to "1033", "telugu" to "1037",
            "malayalam" to "1039", "kannada" to "1035", "marathi" to "1038", "punjabi" to "1063",
            "bengali" to "1041", "japanese" to "1004", "korean" to "1005", "chinese" to "1002"
        )

        fun resolve(tracks: JSONArray?, resource: String): CastleAudio? {
            val entries = (0 until (tracks?.length() ?: 0)).mapNotNull { tracks?.optJSONObject(it) }
            val key = resource.trim()
            if (key.isEmpty()) return null
            val match = entries.firstOrNull { it.optString("languageId").trim() == key }
                ?: entries.firstOrNull {
                    it.optString("languageName").trim().equals(key, true) ||
                        it.optString("abbreviate").trim().equals(key, true)
                }
            if (entries.isNotEmpty() && match == null) return null
            val id = match?.optString("languageId")?.trim()?.takeIf { it.isNotBlank() && it != "null" }
                ?: key.takeIf { it.all(Char::isDigit) } ?: ids[key.lowercase()] ?: return null
            val tag = audioTag(match?.optString("languageName"))
                ?: audioTag(ids.entries.firstOrNull { it.value == id }?.key)
                ?: audioTag(match?.optString("abbreviate"))
            val embedded = entries.filterNot { it.optBoolean("existIndividualVideo") }
            val indices = embedded.map { it.optInt("index", -1) }
            val position = embedded.indexOf(match)
            val index = when {
                position < 0 -> null
                indices.all { it == -1 } -> position
                indices.sorted() == embedded.indices.toList() -> indices[position]
                indices.sorted() == (1..embedded.size).toList() -> indices[position] - 1
                else -> null
            }
            return CastleAudio(id, tag, index, embedded.size, match?.optBoolean("existIndividualVideo") == true,
                match?.audioUrl())
        }
    }
}

internal fun audioTag(value: String?): String? {
    val tag = value?.trim()?.lowercase()?.substringBefore('-')?.substringBefore('_')?.substringBefore(' ')
    return when (tag) {
        "hindi", "hin", "हिंदी", "हिन्दी" -> "hi"
        "english", "eng" -> "en"
        "malayalam", "mal", "മലയാളം" -> "ml"
        "tamil", "tam", "தமிழ்" -> "ta"
        "telugu", "tel", "తెలుగు" -> "te"
        "kannada", "kan", "ಕನ್ನಡ" -> "kn"
        "marathi", "mar" -> "mr"
        "punjabi", "pan" -> "pa"
        "bengali", "ben" -> "bn"
        "japanese", "jpn" -> "ja"
        "korean", "kor" -> "ko"
        "chinese", "chi", "zho" -> "zh"
        "und", "mul", "null" -> null
        else -> tag?.takeIf { it.length in 2..3 }
    }
}

internal fun JSONObject.audioUrl(): String? =
    optString("audioUrl").trim().takeIf { it.toHttpUrlOrNull() != null }
