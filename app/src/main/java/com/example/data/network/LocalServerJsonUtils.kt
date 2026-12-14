package com.example.data.network

import java.net.URLDecoder

object LocalServerJsonUtils {

    fun parseQueryParams(query: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        if (query.isEmpty()) return result
        query.split("&").forEach { param ->
            val parts = param.split("=", limit = 2)
            val key = URLDecoder.decode(parts[0], "UTF-8")
            val value = if (parts.size > 1) URLDecoder.decode(parts[1], "UTF-8") else ""
            result[key] = value
        }
        return result
    }

    fun toJsonString(obj: Any?): String {
        return when (obj) {
            is Map<*, *> -> {
                val json = org.json.JSONObject()
                obj.forEach { (key, value) ->
                    if (key != null) {
                        json.put(key.toString(), toJsonElement(value))
                    }
                }
                json.toString()
            }
            is List<*> -> {
                val array = org.json.JSONArray()
                obj.forEach { item ->
                    array.put(toJsonElement(item))
                }
                array.toString()
            }
            else -> org.json.JSONObject.wrap(obj)?.toString() ?: "null"
        }
    }

    fun toJsonElement(obj: Any?): Any {
        return when (obj) {
            is Map<*, *> -> {
                val json = org.json.JSONObject()
                obj.forEach { (key, value) ->
                    if (key != null) {
                        json.put(key.toString(), toJsonElement(value))
                    }
                }
                json
            }
            is List<*> -> {
                val array = org.json.JSONArray()
                obj.forEach { item ->
                    array.put(toJsonElement(item))
                }
                array
            }
            null -> org.json.JSONObject.NULL
            else -> obj
        }
    }

    fun parseJsonToMap(jsonStr: String): Map<String, Any?> {
        if (jsonStr.trim().isEmpty()) return emptyMap()
        return try {
            val json = org.json.JSONObject(jsonStr)
            jsonToMap(json)
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun jsonToMap(json: org.json.JSONObject): Map<String, Any?> {
        val map = mutableMapOf<String, Any?>()
        val keys = json.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = json.get(key)
            map[key] = when (value) {
                is org.json.JSONObject -> jsonToMap(value)
                is org.json.JSONArray -> jsonToList(value)
                org.json.JSONObject.NULL -> null
                else -> value
            }
        }
        return map
    }

    fun jsonToList(array: org.json.JSONArray): List<Any?> {
        val list = mutableListOf<Any?>()
        for (i in 0 until array.length()) {
            val value = array.get(i)
            list.add(
                when (value) {
                    is org.json.JSONObject -> jsonToMap(value)
                    is org.json.JSONArray -> jsonToList(value)
                    org.json.JSONObject.NULL -> null
                    else -> value
                }
            )
        }
        return list
    }

    fun getMockTrending(): List<Map<String, Any?>> {
        return listOf(
            mapOf(
                "subjectId" to "11059",
                "id" to "11059",
                "title" to "The Matrix Resurrections",
                "cover" to "https://image.tmdb.org/t/p/w500/8cZ1777vX6Y1RLuSgEpY66i9d6y.jpg",
                "rating" to "6.7",
                "year" to "2021",
                "genre" to "Action, Sci-Fi",
                "subjectType" to 1,
                "isTvShow" to false,
                "description" to "Return to a world of two realities: one, everyday life; the other, what lies behind it."
            ),
            mapOf(
                "subjectId" to "12041",
                "id" to "12041",
                "title" to "Dune: Part Two",
                "cover" to "https://image.tmdb.org/t/p/w500/1pdfLvkbY9ohJlCjQH2CZjjYVvJ.jpg",
                "rating" to "8.4",
                "year" to "2024",
                "genre" to "Sci-Fi, Adventure",
                "subjectType" to 1,
                "isTvShow" to false,
                "description" to "Paul Atreides unites with Chani and the Fremen while seeking revenge against the conspirators."
            ),
            mapOf(
                "subjectId" to "13088",
                "id" to "13088",
                "title" to "Inception",
                "cover" to "https://image.tmdb.org/t/p/w500/9gk7adHYeDvHkCSEqAvQNLV5Uge.jpg",
                "rating" to "8.8",
                "year" to "2010",
                "genre" to "Action, Thriller",
                "subjectType" to 1,
                "isTvShow" to false,
                "description" to "A thief who steals corporate secrets through the use of dream-sharing technology."
            ),
            mapOf(
                "subjectId" to "14099",
                "id" to "14099",
                "title" to "Stranger Things",
                "cover" to "https://image.tmdb.org/t/p/w500/49WJfeN0moxb9IPfGn8AIqMGskD.jpg",
                "rating" to "8.7",
                "year" to "2016",
                "genre" to "Drama, Fantasy",
                "subjectType" to 2,
                "isTvShow" to true,
                "description" to "When a young boy vanishes, a small town uncovers a mystery involving secret experiments."
            )
        )
    }
}
