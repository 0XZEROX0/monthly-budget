package com.monthlybudget.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import org.json.JSONArray
import java.text.Normalizer

/**
 * Company logos for entries, like the phone's src/data/brands.ts: the same brands.json and logo
 * files are copied into this app's assets at build time (see build.gradle), and the matching
 * below mirrors brandFor() there, so a note like "LC Waikiki" or a debt like "Debt TRU" shows
 * the same logo on the watch.
 */
object Brands {
    private class Rule(val id: String, val phrase: String, val joined: String, val notIn: List<String>)

    @Volatile private var rules: List<Rule> = emptyList()
    @Volatile private var caseRules: List<Pair<String, Regex>> = emptyList()
    private val found = LruCache<String, String>(400)
    private val logos = LruCache<String, Bitmap>(40)
    private const val NONE = ""

    /** Reads brands.json once; before that (or if it's missing) no logos are shown. */
    fun init(context: Context) {
        if (rules.isNotEmpty()) return
        runCatching {
            val a = JSONArray(context.assets.open("brands.json").bufferedReader().use { it.readText() })
            val r = mutableListOf<Rule>()
            val c = mutableListOf<Pair<String, Regex>>()
            for (i in 0 until a.length()) {
                val b = a.getJSONObject(i)
                val id = b.getString("id")
                val notIn = b.optJSONArray("notIn")?.let { n -> (0 until n.length()).map { normalize(n.getString(it)) } } ?: emptyList()
                val match = b.getJSONArray("match")
                for (j in 0 until match.length()) {
                    val p = normalize(match.getString(j))
                    if (p.isNotEmpty()) r += Rule(id, p, p.replace(" ", ""), notIn)
                }
                b.optJSONArray("matchCase")?.let { m ->
                    for (j in 0 until m.length()) c += id to Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(m.getString(j)) + "(?![\\p{L}\\p{N}])")
                }
            }
            caseRules = c
            rules = r
        }
    }

    /** Same folding as normalize() in brands.ts. */
    fun normalize(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFC)
            .lowercase()
            .replace(Regex("[\\u064B-\\u0652\\u0640]"), "")
            .replace(Regex("[أإآ]"), "ا")
            .replace('ة', 'ه')
            .replace('ى', 'ي')
            .replace(Regex("['’‘`´]"), "")
            .replace("&", " and ")
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()

    /** The brand id named in [text], if any; the longest name wins. [category] keeps "Orange" juice out. */
    fun find(text: String?, category: String = ""): String? {
        if (text.isNullOrBlank() || rules.isEmpty()) return null
        val key = "$text\u0000$category"
        found.get(key)?.let { return it.ifEmpty { null } }
        val words = " ${normalize(text)} "
        val joined = words.replace(" ", "")
        val cat = normalize(category)
        var best: Rule? = null
        for (r in rules) {
            if (best != null && r.phrase.length <= best.phrase.length) continue
            val hit = words.contains(" ${r.phrase} ") || (r.joined.length >= 6 && r.phrase.contains(' ') && joined.contains(r.joined))
            if (hit && !(cat.isNotEmpty() && r.notIn.any { cat.contains(it) })) best = r
        }
        val id = best?.id ?: caseRules.firstOrNull { it.second.containsMatchIn(text) }?.first
        found.put(key, id ?: NONE)
        return id
    }

    /** For a recent entry: its title is the note, the category, or "Paid <debt>". */
    fun forTxn(t: Txn): String? = if (t.kind == "transfer" || t.icon == "⇄") null else find(t.title, t.category) ?: find(t.category)

    fun forEntry(e: Entry): String? =
        if (e.kind == "transfer") null else find(e.description, e.category) ?: find(e.category) ?: find(e.debt)

    /** The logo picture, or null if it can't be read. */
    fun logo(context: Context, id: String): Bitmap? {
        logos.get(id)?.let { return it }
        return runCatching { context.assets.open("logos/$id.webp").use { BitmapFactory.decodeStream(it) } }.getOrNull()?.also { logos.put(id, it) }
    }
}
