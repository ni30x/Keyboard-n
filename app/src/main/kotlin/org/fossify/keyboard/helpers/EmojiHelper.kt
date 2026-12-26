package org.fossify.keyboard.helpers

import android.content.Context
import org.fossify.keyboard.R
import org.json.JSONObject
import java.io.InputStream

private val emojiCacheLock = Any()
private var cachedEmojiData: List<EmojiData>? = null
val cachedVNTelexData: HashMap<String, String> = HashMap()

/**
 * Reads the emoji list at the given [path] and returns an parsed [MutableList]. If the
 * given file path does not exist, an empty [MutableList] is returned.
 *
 * @param context The initiating view's context.
 * @param path The path to the asset file.
 */
fun parseRawEmojiSpecsFile(context: Context, path: String): MutableList<EmojiData> {
    synchronized(emojiCacheLock) {
        val cached = cachedEmojiData
        if (cached != null) {
            return cached.toMutableList()
        }

        val emojis = mutableListOf<EmojiData>()
        var emojiEditorList: MutableList<String>? = null
        var category: String? = null

        fun commitEmojiEditorList() {
            emojiEditorList?.let {
                // add only the base emoji for now, ignore the variations
                val base = it.first()
                val variants = it.drop(1)
                emojis.add(EmojiData(category ?: "none", base, variants))
            }
            emojiEditorList = null
        }

        try {
            context.assets.open(path).bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (line.startsWith("#")) {
                        // Comment line
                    } else if (line.startsWith("[")) {
                        commitEmojiEditorList()
                        category = line.replace("[", "").replace("]", "")
                    } else if (line.trim().isEmpty()) {
                        // Empty line
                        continue
                    } else {
                        if (!line.startsWith("\t")) {
                            commitEmojiEditorList()
                        }

                        // Assume it is a data line
                        val data = line.split(";")
                        if (data.size == 3) {
                            val emoji = data[0].trim()
                            if (emojiEditorList != null) {
                                emojiEditorList?.add(emoji)
                            } else {
                                emojiEditorList = mutableListOf(emoji)
                            }
                        }
                    }
                }
                commitEmojiEditorList()
            }
        } catch (_: Exception) {
            return mutableListOf()
        }

        cachedEmojiData = emojis.toList()
        return emojis
    }
}

fun parseRawJsonSpecsFile(context: Context, path: String): HashMap<String, String> {
    if (cachedVNTelexData.isNotEmpty()) {
        return cachedVNTelexData
    }

    try {
        val inputStream: InputStream = context.assets.open(path)
        val jsonString = inputStream.bufferedReader().use { it.readText() }
        val jsonData = JSONObject(jsonString)
        val rulesObj = jsonData.getJSONObject("rules")
        val ruleKeys = rulesObj.keys()
        while (ruleKeys.hasNext()) {
            val key = ruleKeys.next()
            val value = rulesObj.getString(key)
            cachedVNTelexData[key] = value
        }
    } catch (ignored: Exception) {
        return HashMap()
    }
    return cachedVNTelexData
}

data class EmojiData(
    val category: String,
    val emoji: String,
    val variants: List<String>
)

fun getCategoryIconRes(category: String): Int =
    when (category) {
        "smileys_emotion" -> R.drawable.ic_emoji_category_smileys
        "people_body" -> R.drawable.ic_emoji_category_people
        "animals_nature" -> R.drawable.ic_emoji_category_animals
        "food_drink" -> R.drawable.ic_emoji_category_food
        "travel_places" -> R.drawable.ic_emoji_category_travel
        "activities" -> R.drawable.ic_emoji_category_activities
        "objects" -> R.drawable.ic_emoji_category_objects
        "symbols" -> R.drawable.ic_emoji_category_symbols
        "flags" -> R.drawable.ic_emoji_category_flags
        else -> R.drawable.ic_clock_filled_vector
    }


fun getCategoryTitleRes(category: String) =
    when (category) {
        "smileys_emotion" -> R.string.smileys_and_emotions
        "people_body" -> R.string.people_and_body
        "animals_nature" -> R.string.animals_and_nature
        "food_drink" -> R.string.food_and_drink
        "travel_places" -> R.string.travel_and_places
        "activities" -> R.string.activities
        "objects" -> R.string.objects
        "symbols" -> R.string.symbols
        "flags" -> R.string.flags
        else -> R.string.recently_used
    }

private val emojiSearchNameCache = java.util.concurrent.ConcurrentHashMap<String, String>()

private val EMOJI_SEARCH_SYNONYMS: Map<String, List<String>> = mapOf(
    "happy" to listOf("grin", "smile", "joy", "cheer"),
    "laugh" to listOf("joy", "rolling", "grin", "smile"),
    "lol" to listOf("joy", "rolling", "laugh"),
    "love" to listOf("heart", "kiss", "affection", "hearts"),
    "heart" to listOf("heart", "love"),
    "sad" to listOf("cry", "tear", "frown", "pensive", "disappointed"),
    "cry" to listOf("tear", "sob", "loudly"),
    "angry" to listOf("anger", "pout", "rage", "steam", "mad"),
    "mad" to listOf("anger", "pout", "rage"),
    "cool" to listOf("sunglasses", "smiling"),
    "fire" to listOf("fire", "flame"),
    "lit" to listOf("fire"),
    "ok" to listOf("ok hand", "thumbs up", "check"),
    "yes" to listOf("thumbs up", "check", "ok"),
    "no" to listOf("thumbs down", "cross", "prohibited"),
    "like" to listOf("thumbs up", "heart"),
    "clap" to listOf("clapping"),
    "pray" to listOf("folded hands"),
    "thanks" to listOf("folded hands"),
    "party" to listOf("partying", "popper", "confetti", "balloon"),
    "sleep" to listOf("sleeping", "zzz", "sleepy"),
    "tired" to listOf("weary", "tired", "yawn"),
    "sick" to listOf("mask", "thermometer", "nauseated", "vomiting", "sneezing"),
    "think" to listOf("thinking"),
    "wink" to listOf("winking"),
    "kiss" to listOf("kiss", "blowing"),
    "wave" to listOf("waving"),
    "flex" to listOf("biceps"),
    "money" to listOf("dollar", "money", "banknote", "coin", "yen", "euro", "pound"),
    "music" to listOf("musical", "note", "headphones", "guitar", "microphone"),
    "food" to listOf("pizza", "burger", "taco", "cake", "apple", "bread", "coffee"),
    "car" to listOf("automobile", "car", "taxi", "bus"),
    "star" to listOf("star", "sparkles"),
    "poop" to listOf("pile of poo")
)

private fun getEmojiSearchableText(emojiData: EmojiData): String {
    val cached = emojiSearchNameCache[emojiData.emoji]
    if (cached != null) return cached

    val sb = StringBuilder()
    val raw = emojiData.emoji
    var i = 0
    while (i < raw.length) {
        val cp = raw.codePointAt(i)
        i += Character.charCount(cp)
        // Skip variation selectors & ZWJ joiners when building searchable Unicode names
        if (cp == 0xFE0F || cp == 0xFE0E || cp == 0x200D) continue
        val name = try {
            Character.getName(cp)
        } catch (_: Throwable) {
            null
        }
        if (!name.isNullOrEmpty()) {
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(name.lowercase(java.util.Locale.ROOT))
        }
    }
    if (sb.isNotEmpty()) sb.append(' ')
    sb.append(emojiData.category.replace('_', ' ').lowercase(java.util.Locale.ROOT))
    val result = sb.toString()
    emojiSearchNameCache[emojiData.emoji] = result
    return result
}

fun searchEmojis(emojis: List<EmojiData>, query: String, limit: Int = 80): List<EmojiData> {
    val normalized = query.trim().lowercase(java.util.Locale.ROOT)
    if (normalized.isEmpty()) return emptyList()

    val tokens = normalized.split(' ').filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return emptyList()

    val exactMatches = ArrayList<EmojiData>()
    val broadMatches = ArrayList<EmojiData>()

    for (emojiData in emojis) {
        if (emojiData.emoji.contains(normalized)) {
            exactMatches.add(emojiData)
            continue
        }
        val searchable = getEmojiSearchableText(emojiData)
        val matchesAllDirect = tokens.all { token -> searchable.contains(token) }
        if (matchesAllDirect) {
            exactMatches.add(emojiData)
            continue
        }
        val matchesWithSynonyms = tokens.all { token ->
            if (searchable.contains(token)) {
                true
            } else {
                val aliases = EMOJI_SEARCH_SYNONYMS[token]
                aliases?.any { alias -> searchable.contains(alias) } == true
            }
        }
        if (matchesWithSynonyms) {
            broadMatches.add(emojiData)
        }
    }

    if (exactMatches.size >= limit) return exactMatches.subList(0, limit)
    val result = ArrayList<EmojiData>(minOf(exactMatches.size + broadMatches.size, limit))
    result.addAll(exactMatches)
    val remaining = limit - result.size
    if (remaining > 0) {
        result.addAll(broadMatches.take(remaining))
    }
    return result
}

