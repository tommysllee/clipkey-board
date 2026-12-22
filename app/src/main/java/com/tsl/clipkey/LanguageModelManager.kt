package com.tsl.clipkey

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Zero-lag, bilingual (ID + EN) on-device + real-time Firestore synced language model.
 * - Tracks unigrams (word frequency for prefix completion), bigrams (prev -> next),
 *   and trigrams ("prev2 prev" -> next) in fast RAM maps (< 0.05 ms per word).
 * - Loads compiled bilingual dictionary (assets/dict_bilingual.txt, 93k+ deduplicated ID+EN words
 *   with frequency weights) asynchronously on a background thread with O(1) exact lookup,
 *   first-char prefix buckets, and length-bucketed fuzzy typo correction.
 * - All disk persistence and Firestore sync run on a single background executor with debouncing.
 * - Merges multi-device updates additively using max(local, remote) so no learned words are lost.
 * - Strictly scoped under users/{uid}/language_model/main (owner-only Firestore rule).
 */
class LanguageModelManager(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = context.getSharedPreferences("clipkey_lang_model", Context.MODE_PRIVATE)
    private val auth = FirebaseAuth.getInstance()
    private val db = FirebaseFirestore.getInstance()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private val lock = Any()
    private val unigrams = HashMap<String, Int>()
    private val bigrams = HashMap<String, HashMap<String, Int>>()
    private val trigrams = HashMap<String, HashMap<String, Int>>()

    // Compiled static bilingual dictionary (loaded once off-UI-thread from assets/dict_bilingual.txt)
    @Volatile private var staticWeights: HashMap<String, Int> = HashMap()
    @Volatile private var staticByFirst: Array<Array<String>> = Array(26) { emptyArray() }
    @Volatile private var staticByLen: Array<Array<String>> = Array(25) { emptyArray() }
    @Volatile private var staticDictLoaded = false

    @Volatile private var dirtyLocal = false
    @Volatile private var dirtyCloud = false
    @Volatile private var loaded = false
    @Volatile private var applyingRemote = false
    @Volatile private var cloudUpdatedAt = 0L

    private var listener: ListenerRegistration? = null
    private var localSaveScheduled = false
    private var cloudPushScheduled = false

    private val maxUnigrams = 1500
    private val maxBigramKeys = 1000
    private val maxBigramTargets = 8
    private val maxTrigramKeys = 1000
    private val maxTrigramTargets = 5

    private val localSaveRunnable = Runnable {
        localSaveScheduled = false
        if (!dirtyLocal) return@Runnable
        dirtyLocal = false
        ioExecutor.execute { saveLocalNow() }
    }

    private val cloudPushRunnable = Runnable {
        cloudPushScheduled = false
        if (!dirtyCloud) return@Runnable
        dirtyCloud = false
        ioExecutor.execute { pushCloudNow() }
    }

    init {
        ioExecutor.execute {
            loadLocalNow()
            loadStaticDictNow()
        }
    }

    private fun loadStaticDictNow() {
        try {
            val weights = HashMap<String, Int>(100_000)
            val byFirst = Array(26) { ArrayList<String>(4096) }
            val byLen = Array(25) { ArrayList<String>(4096) }
            appContext.assets.open("dict_bilingual.txt").use { raw ->
                BufferedReader(InputStreamReader(raw, Charsets.UTF_8), 32 * 1024).use { reader ->
                        var curWeight = 100
                        var line = reader.readLine()
                        while (line != null) {
                            if (line.isNotEmpty()) {
                                if (line[0] == '@') {
                                    curWeight = line.substring(1).toIntOrNull() ?: 100
                                } else {
                                    weights[line] = curWeight
                                    val c0 = line[0]
                                    if (c0 in 'a'..'z') {
                                        byFirst[c0 - 'a'].add(line)
                                    }
                                    val len = line.length
                                    if (len in 1..24) {
                                        byLen[len].add(line)
                                    }
                                }
                            }
                            line = reader.readLine()
                        }
                    }
                }
            staticWeights = weights
            staticByFirst = Array(26) { i -> byFirst[i].toTypedArray() }
            staticByLen = Array(25) { i -> byLen[i].toTypedArray() }
            staticDictLoaded = true
        } catch (_: Throwable) {
            // Gracefully fall back to small in-code commonWords list if asset fails to open
        }
    }

    fun staticDictSize(): Int = staticWeights.size

    private fun uid(): String? = auth.currentUser?.uid

    private fun modelDoc(u: String) =
        db.collection("users").document(u).collection("language_model").document("main")

    private fun loadLocalNow() {
        val raw = prefs.getString("model_json", null)
        val ts = prefs.getLong("model_updated_at", 0L)
        if (!raw.isNullOrBlank()) {
            try {
                val obj = JSONObject(raw)
                synchronized(lock) {
                    mergeJsonIntoMapsLocked(obj)
                    if (ts > cloudUpdatedAt) cloudUpdatedAt = ts
                }
            } catch (_: Throwable) {}
        }
        loaded = true
    }

    private fun saveLocalNow() {
        val payload = synchronized(lock) {
            pruneLocked()
            serializeMapsLocked().toString()
        }
        val ts = System.currentTimeMillis()
        prefs.edit()
            .putString("model_json", payload)
            .putLong("model_updated_at", ts)
            .apply()
    }

    fun startListening(onUpdated: (() -> Unit)? = null) {
        val u = uid() ?: return
        listener?.remove()
        listener = modelDoc(u).addSnapshotListener { snap, err ->
            if (err != null || snap == null || !snap.exists()) return@addSnapshotListener
            val remoteJson = snap.getString("data") ?: return@addSnapshotListener
            val remoteTs = snap.getLong("updatedAt") ?: 0L
            if (remoteTs <= 0L || (applyingRemote && remoteTs == cloudUpdatedAt)) return@addSnapshotListener
            ioExecutor.execute {
                try {
                    val obj = JSONObject(remoteJson)
                    synchronized(lock) {
                        mergeJsonIntoMapsLocked(obj)
                        pruneLocked()
                        if (remoteTs > cloudUpdatedAt) cloudUpdatedAt = remoteTs
                    }
                    saveLocalNow()
                    onUpdated?.let { cb -> mainHandler.post { cb() } }
                } catch (_: Throwable) {}
            }
        }
    }

    fun stopListening() {
        listener?.remove()
        listener = null
    }

    fun forcePushIfDirty() {
        if (dirtyLocal) {
            dirtyLocal = false
            ioExecutor.execute { saveLocalNow() }
        }
        if (dirtyCloud && uid() != null) {
            dirtyCloud = false
            ioExecutor.execute { pushCloudNow() }
        }
    }

    fun resetAll(onDone: (() -> Unit)? = null) {
        synchronized(lock) {
            unigrams.clear()
            bigrams.clear()
            trigrams.clear()
            cloudUpdatedAt = System.currentTimeMillis()
        }
        prefs.edit().remove("model_json").remove("model_updated_at").apply()
        val u = uid()
        if (u != null) {
            ioExecutor.execute {
                try {
                    modelDoc(u).delete()
                } catch (_: Throwable) {}
                onDone?.let { cb -> mainHandler.post { cb() } }
            }
        } else {
            onDone?.invoke()
        }
    }

    fun stats(): Triple<Int, Int, Int> = synchronized(lock) {
        Triple(unigrams.size, bigrams.size, trigrams.size)
    }

    /**
     * Ultra-fast in-memory learning (< 0.05 ms). Safe to call on UI thread during typing!
     */
    fun recordWord(prev2: String, prev1: String, word: String) {
        val w = word.trim().lowercase(Locale.ROOT)
        if (w.isEmpty() || w.length > 32 || !w.any { it.isLetter() }) return
        val p1 = prev1.trim().lowercase(Locale.ROOT)
        val p2 = prev2.trim().lowercase(Locale.ROOT)

        synchronized(lock) {
            unigrams[w] = (unigrams[w] ?: 0) + 1
            if (p1.isNotEmpty() && p1.length <= 32) {
                val bm = bigrams.getOrPut(p1) { HashMap() }
                bm[w] = (bm[w] ?: 0) + 1
            }
            if (p2.isNotEmpty() && p1.isNotEmpty() && p2.length <= 32 && p1.length <= 32) {
                val tk = "$p2 $p1"
                val tm = trigrams.getOrPut(tk) { HashMap() }
                tm[w] = (tm[w] ?: 0) + 1
            }
        }
        schedulePersistence()
    }

    private fun schedulePersistence() {
        dirtyLocal = true
        if (!localSaveScheduled) {
            localSaveScheduled = true
            mainHandler.postDelayed(localSaveRunnable, 4000L)
        }
        if (uid() != null) {
            dirtyCloud = true
            if (!cloudPushScheduled) {
                cloudPushScheduled = true
                mainHandler.postDelayed(cloudPushRunnable, 8000L)
            }
        }
    }

    private fun pushCloudNow() {
        val u = uid() ?: return
        val ts = System.currentTimeMillis()
        val payload = synchronized(lock) {
            pruneLocked()
            serializeMapsLocked().toString()
        }
        if (payload.length > 800_000) return // safety guard under Firestore 1 MB limit
        applyingRemote = true
        cloudUpdatedAt = ts
        val doc = hashMapOf(
            "data" to payload,
            "updatedAt" to ts,
            "unigramCount" to unigrams.size,
            "version" to 1
        )
        modelDoc(u).set(doc, SetOptions.merge())
            .addOnCompleteListener { applyingRemote = false }
    }

    /**
     * Weighted prefix completion: learned unigrams (ID + EN + slang + names) first,
     * topped up with compiled bilingual dictionary (or staticWords fallback).
     */
    fun predictPrefix(prefix: String, staticWords: List<String>, limit: Int = 3): List<String> {
        val p = prefix.trim().lowercase(Locale.ROOT)
        if (p.isEmpty()) return emptyList()
        val learned = synchronized(lock) {
            unigrams.entries
                .asSequence()
                .filter { it.key.startsWith(p) && it.key != p }
                .sortedByDescending { it.value }
                .map { it.key }
                .take(limit)
                .toList()
        }
        if (learned.size >= limit) return learned
        val out = learned.toMutableList()
        if (staticDictLoaded) {
            val c0 = p[0]
            if (c0 in 'a'..'z') {
                val bucket = staticByFirst[c0 - 'a']
                for (w in bucket) {
                    if (w.length > p.length && w.startsWith(p) && !out.contains(w)) {
                        out.add(w)
                        if (out.size >= limit) return out
                    }
                }
            }
        }
        for (w in staticWords) {
            if (w.startsWith(p) && w != p && !out.contains(w)) {
                out.add(w)
                if (out.size >= limit) break
            }
        }
        return out
    }

    private val qwertyNeighbors: Map<Char, String> = mapOf(
        'q' to "wa", 'w' to "qase", 'e' to "wsdr", 'r' to "edft", 't' to "rfgy",
        'y' to "tghu", 'u' to "yhji", 'i' to "ujko", 'o' to "iklp", 'p' to "ol",
        'a' to "qwsz", 's' to "qwedazx", 'd' to "wersfxc", 'f' to "ertdgcv", 'g' to "rtyfhvb",
        'h' to "tyugjbn", 'j' to "yuihknm", 'k' to "uiojlm", 'l' to "iopk",
        'z' to "asx", 'x' to "zsdc", 'c' to "xdfv", 'v' to "cfgb", 'b' to "vghn",
        'n' to "bhjm", 'm' to "njk"
    )

    private fun subCost(a: Char, b: Char): Double {
        if (a == b) return 0.0
        val nb = qwertyNeighbors[a]
        return if (nb != null && nb.indexOf(b) >= 0) 0.65 else 1.4
    }

    /**
     * Fast weighted Damerau-Levenshtein distance with QWERTY-adjacent substitution discount.
     * Lets 'aji' -> 'aku'/'aju', 'sku' -> 'aku', 'aky' -> 'aku' in < 1ms.
     */
    private fun typoDistance(a: String, b: String, maxCost: Double): Double {
        val m = a.length
        val n = b.length
        if (kotlin.math.abs(m - n) > 2) return maxCost + 1.0
        val dp = Array(m + 1) { DoubleArray(n + 1) }
        for (i in 0..m) dp[i][0] = i.toDouble()
        for (j in 0..n) dp[0][j] = j.toDouble()
        for (i in 1..m) {
            var rowMin = Double.MAX_VALUE
            for (j in 1..n) {
                val cost = subCost(a[i - 1], b[j - 1])
                var v = minOf(
                    dp[i - 1][j] + 1.0,
                    dp[i][j - 1] + 1.0,
                    dp[i - 1][j - 1] + cost
                )
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    v = minOf(v, dp[i - 2][j - 2] + 0.85)
                }
                dp[i][j] = v
                if (v < rowMin) rowMin = v
            }
            if (rowMin > maxCost) return maxCost + 1.0
        }
        return dp[m][n]
    }

    private fun collapseRepeats(s: String): String {
        if (s.length <= 1) return s
        val sb = StringBuilder(s.length)
        var prev = '\u0000'
        for (ch in s) {
            if (ch != prev) {
                sb.append(ch)
                prev = ch
            }
        }
        return sb.toString()
    }

    private fun wordWeight(w: String, learnedSnapshot: Map<String, Int>, staticFallbackSet: Set<String>): Double {
        val sw = staticWeights[w]?.toDouble() ?: if (staticFallbackSet.contains(w)) 900.0 else 0.0
        val lw = (learnedSnapshot[w] ?: 0) * 180.0
        return sw + lw
    }

    /**
     * Smart unique word suggestions combining:
     * 1) Missing-space two-word splits (exact: 'akumau' -> 'aku mau'; fuzzy: 'akmau' -> 'aku mau')
     * 2) Prefix completions (learned + compiled bilingual dict, also checking repeat-collapsed form)
     * 3) QWERTY-proximity & repeat-collapsed typo correction ('sku','qku','sju','aky','aju','aji','ajy','aaku','akku','aaji' -> 'aku')
     * Guarantees zero duplicates and excludes the exact typed word.
     */
    fun predictSmart(typed: String, staticWords: List<String>, limit: Int = 3): List<String> {
        val p = typed.trim().lowercase(Locale.ROOT)
        if (p.isEmpty()) return emptyList()
        val pc = collapseRepeats(p)

        val result = mutableListOf<String>()
        val used = HashSet<String>()
        used.add(p)

        val learnedSnapshot: Map<String, Int> = synchronized(lock) { HashMap(unigrams) }
        val sWeights = staticWeights
        val fallbackSet = HashSet<String>(staticWords.size)
        for (w in staticWords) fallbackSet.add(w.trim().lowercase(Locale.ROOT))

        val isKnown: (String) -> Boolean = { w ->
            learnedSnapshot.containsKey(w) || sWeights.containsKey(w) || fallbackSet.contains(w)
        }

        // 1) Missing-space two-word split (e.g. 'akumau' -> 'aku mau', 'akmau' -> 'aku mau')
        if (p.length >= 4 && !isKnown(p)) {
            var bestSplit: String? = null
            var bestSplitScore = -1.0
            for (sp in 2..(p.length - 2)) {
                val left = p.substring(0, sp)
                val right = p.substring(sp)
                val lw = wordWeight(left, learnedSnapshot, fallbackSet)
                val rw = wordWeight(right, learnedSnapshot, fallbackSet)
                if (lw > 0.0 && rw > 0.0) {
                    val sc = lw + rw
                    if (sc > bestSplitScore) {
                        bestSplitScore = sc
                        bestSplit = "$left $right"
                    }
                }
            }
            if (bestSplit != null && used.add(bestSplit)) {
                result.add(bestSplit)
                if (result.size >= limit) return result
            } else {
                // Fuzzy 1-missing-char split (e.g. 'akmau' -> 'aku mau')
                var bestFuzzySplit: String? = null
                var bestFuzzyScore = -1.0
                for (sp in 2..(p.length - 2)) {
                    val left = p.substring(0, sp)
                    val right = p.substring(sp)
                    val rw = wordWeight(right, learnedSnapshot, fallbackSet)
                    if (rw >= 350.0) {
                        val c0 = left[0]
                        if (staticDictLoaded && c0 in 'a'..'z') {
                            val bucket = staticByFirst[c0 - 'a']
                            val targetLen = left.length + 1
                            for (cand in bucket) {
                                if (cand.length == targetLen && cand.startsWith(left)) {
                                    val lw = wordWeight(cand, learnedSnapshot, fallbackSet)
                                    val sc = lw + rw
                                    if (sc > bestFuzzyScore) {
                                        bestFuzzyScore = sc
                                        bestFuzzySplit = "$cand $right"
                                    }
                                    break // bucket is sorted descending by weight
                                }
                            }
                        } else {
                            for (cand in fallbackSet) {
                                if (cand.length == left.length + 1 && cand.startsWith(left)) {
                                    val lw = wordWeight(cand, learnedSnapshot, fallbackSet)
                                    val sc = lw + rw
                                    if (sc > bestFuzzyScore) {
                                        bestFuzzyScore = sc
                                        bestFuzzySplit = "$cand $right"
                                    }
                                }
                            }
                        }
                    }
                }
                if (bestFuzzySplit != null && used.add(bestFuzzySplit)) {
                    result.add(bestFuzzySplit)
                    if (result.size >= limit) return result
                }
            }
        }

        // 2) Prefix completions (learned unigrams sorted by frequency, then compiled bilingual dict)
        val prefixLearned = learnedSnapshot.entries
            .asSequence()
            .filter { (it.key.startsWith(p) || (pc != p && it.key.startsWith(pc))) && it.key != p }
            .sortedByDescending { it.value }
            .map { it.key }
            .take(limit)
            .toList()
        for (w in prefixLearned) {
            if (used.add(w)) {
                result.add(w)
                if (result.size >= limit) return result
            }
        }
        if (staticDictLoaded) {
            val c0 = p[0]
            if (c0 in 'a'..'z') {
                val bucket = staticByFirst[c0 - 'a']
                for (w in bucket) {
                    if ((w.length > p.length && w.startsWith(p)) || (pc != p && w.length > pc.length && w.startsWith(pc))) {
                        if (used.add(w)) {
                            result.add(w)
                            if (result.size >= limit) return result
                        }
                    }
                }
            }
        } else {
            for (w in staticWords) {
                val lw = w.lowercase(Locale.ROOT)
                if ((lw.startsWith(p) || (pc != p && lw.startsWith(pc))) && used.add(lw)) {
                    result.add(lw)
                    if (result.size >= limit) return result
                }
            }
        }
        if (p.length < 2) return result

        // 3) QWERTY-proximity + collapsed-repeat typo correction
        // Fast scan: all learned unigrams + top frequency-weighted words in matching length buckets
        val maxCost = when {
            p.length <= 2 -> 0.9
            p.length <= 4 -> 1.55
            else -> 2.2
        }
        val fuzzyCandidates = HashMap<String, Double>()

        fun evalCandidate(cand: String, freqWeight: Double) {
            if (cand.length < 2 || used.contains(cand)) return
            var d = typoDistance(p, cand, maxCost)
            if (pc != p) {
                val dc = typoDistance(pc, cand, maxCost) + 0.15
                if (dc < d) d = dc
            }
            if (d <= maxCost) {
                val score = (1.0 + kotlin.math.ln(1.0 + freqWeight)) / (d + 0.25)
                val prev = fuzzyCandidates[cand]
                if (prev == null || score > prev) fuzzyCandidates[cand] = score
            }
        }

        // Always scan all learned unigrams
        for ((w, cnt) in learnedSnapshot) {
            val baseW = sWeights[w]?.toDouble() ?: if (fallbackSet.contains(w)) 900.0 else 0.0
            evalCandidate(w, baseW + cnt * 180.0)
        }
        // Always scan core hand-curated staticWords (fast, ~159 entries)
        for (w in staticWords) {
            val lw = w.trim().lowercase(Locale.ROOT)
            val baseW = sWeights[lw]?.toDouble() ?: 920.0
            evalCandidate(lw, baseW)
        }

        // Scan length buckets from compiled bilingual dictionary (sorted descending by weight)
        if (staticDictLoaded) {
            val lenMin = maxOf(2, p.length - 1)
            val lenMax = minOf(24, p.length + 1)
            val extraMin = if (p.length >= 5) maxOf(2, p.length - 2) else lenMin
            val extraMax = if (p.length >= 5) minOf(24, p.length + 2) else lenMax
            val perBucketCap = if (p.length <= 4) 1800 else 1200
            for (len in extraMin..extraMax) {
                val bucket = staticByLen[len]
                val cap = if (len in lenMin..lenMax) perBucketCap else 400
                val limitIdx = minOf(bucket.size, cap)
                for (i in 0 until limitIdx) {
                    val cand = bucket[i]
                    val w = (sWeights[cand] ?: 100).toDouble()
                    evalCandidate(cand, w)
                }
            }
        }

        val topFuzzy = fuzzyCandidates.entries
            .sortedByDescending { it.value }
            .map { it.key }
        for (w in topFuzzy) {
            if (used.add(w)) {
                result.add(w)
                if (result.size >= limit) break
            }
        }
        return result
    }

    /**
     * Weighted next-word prediction combining trigram context (3x weight) + bigram (1x weight),
     * with natural bilingual (ID + EN) fallback so predictions stay smart even cross-language.
     */
    fun predictNextWords(prev2: String, prev1: String, activeLang: String, limit: Int = 3): List<String> {
        val p1 = prev1.trim().lowercase(Locale.ROOT)
        val p2 = prev2.trim().lowercase(Locale.ROOT)
        if (p1.isEmpty()) return emptyList()

        val scored = HashMap<String, Double>()
        synchronized(lock) {
            if (p2.isNotEmpty()) {
                trigrams["$p2 $p1"]?.forEach { (nw, cnt) ->
                    scored[nw] = (scored[nw] ?: 0.0) + cnt * 3.0
                }
            }
            bigrams[p1]?.forEach { (nw, cnt) ->
                scored[nw] = (scored[nw] ?: 0.0) + cnt * 1.0
            }
        }
        val ranked = scored.entries
            .sortedByDescending { it.value }
            .map { it.key }
            .take(limit)
            .toMutableList()

        if (ranked.size >= limit) return ranked

        val bilingualDefaults: Map<String, List<String>> = mapOf(
            // Indonesian
            "saya" to listOf("sudah", "akan", "mau"),
            "aku" to listOf("mau", "sudah", "lagi"),
            "bisa" to listOf("tolong", "langsung", "di"),
            "yang" to listOf("sudah", "lebih", "paling"),
            "untuk" to listOf("membuat", "semua", "kamu"),
            "tidak" to listOf("bisa", "ada", "perlu"),
            "sudah" to listOf("bisa", "selesai", "bagus"),
            "tolong" to listOf("bantu", "buatkan", "cek"),
            "terima" to listOf("kasih", "untuk", "ya"),
            "mau" to listOf("tanya", "beli", "makan"),
            "ini" to listOf("sudah", "sangat", "juga"),
            "di" to listOf("sana", "sini", "atas"),
            "kalau" to listOf("bisa", "sudah", "tidak"),
            "nanti" to listOf("aku", "saya", "bisa"),
            // English
            "i" to listOf("am", "will", "have"),
            "you" to listOf("can", "are", "want"),
            "the" to listOf("best", "same", "next"),
            "to" to listOf("be", "do", "make"),
            "thank" to listOf("you", "so", "for"),
            "please" to listOf("check", "send", "let"),
            "this" to listOf("is", "will", "one"),
            "it" to listOf("is", "will", "looks"),
            "for" to listOf("the", "your", "this"),
            "in" to listOf("the", "my", "this")
        )
        val fallback = bilingualDefaults[p1]
            ?: if (activeLang == "id") listOf("dan", "yang", "di") else listOf("the", "and", "to")
        for (fw in fallback) {
            if (ranked.size >= limit) break
            if (!ranked.contains(fw)) ranked.add(fw)
        }
        return ranked
    }

    private fun mergeJsonIntoMapsLocked(root: JSONObject) {
        root.optJSONObject("u")?.let { uObj ->
            val keys = uObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = uObj.optInt(k, 0)
                if (v > 0) unigrams[k] = maxOf(unigrams[k] ?: 0, v)
            }
        }
        root.optJSONObject("b")?.let { bObj ->
            val keys = bObj.keys()
            while (keys.hasNext()) {
                val prev = keys.next()
                val inner = bObj.optJSONObject(prev) ?: continue
                val map = bigrams.getOrPut(prev) { HashMap() }
                val ik = inner.keys()
                while (ik.hasNext()) {
                    val nw = ik.next()
                    val v = inner.optInt(nw, 0)
                    if (v > 0) map[nw] = maxOf(map[nw] ?: 0, v)
                }
            }
        }
        root.optJSONObject("t")?.let { tObj ->
            val keys = tObj.keys()
            while (keys.hasNext()) {
                val ctx = keys.next()
                val inner = tObj.optJSONObject(ctx) ?: continue
                val map = trigrams.getOrPut(ctx) { HashMap() }
                val ik = inner.keys()
                while (ik.hasNext()) {
                    val nw = ik.next()
                    val v = inner.optInt(nw, 0)
                    if (v > 0) map[nw] = maxOf(map[nw] ?: 0, v)
                }
            }
        }
    }

    private fun pruneLocked() {
        if (unigrams.size > maxUnigrams) {
            val top = unigrams.entries.sortedByDescending { it.value }.take(maxUnigrams)
            unigrams.clear()
            top.forEach { unigrams[it.key] = it.value }
        }
        if (bigrams.size > maxBigramKeys) {
            val topKeys = bigrams.entries
                .sortedByDescending { it.value.values.sum() }
                .take(maxBigramKeys)
            val kept = HashMap<String, HashMap<String, Int>>()
            topKeys.forEach { kept[it.key] = it.value }
            bigrams.clear()
            bigrams.putAll(kept)
        }
        bigrams.values.forEach { m ->
            if (m.size > maxBigramTargets) {
                val top = m.entries.sortedByDescending { it.value }.take(maxBigramTargets)
                m.clear()
                top.forEach { m[it.key] = it.value }
            }
        }
        if (trigrams.size > maxTrigramKeys) {
            val topKeys = trigrams.entries
                .sortedByDescending { it.value.values.sum() }
                .take(maxTrigramKeys)
            val kept = HashMap<String, HashMap<String, Int>>()
            topKeys.forEach { kept[it.key] = it.value }
            trigrams.clear()
            trigrams.putAll(kept)
        }
        trigrams.values.forEach { m ->
            if (m.size > maxTrigramTargets) {
                val top = m.entries.sortedByDescending { it.value }.take(maxTrigramTargets)
                m.clear()
                top.forEach { m[it.key] = it.value }
            }
        }
    }

    private fun serializeMapsLocked(): JSONObject {
        val root = JSONObject()
        val uObj = JSONObject()
        unigrams.forEach { (k, v) -> uObj.put(k, v) }
        root.put("u", uObj)

        val bObj = JSONObject()
        bigrams.forEach { (prev, inner) ->
            val ij = JSONObject()
            inner.forEach { (nw, v) -> ij.put(nw, v) }
            bObj.put(prev, ij)
        }
        root.put("b", bObj)

        val tObj = JSONObject()
        trigrams.forEach { (ctx, inner) ->
            val ij = JSONObject()
            inner.forEach { (nw, v) -> ij.put(nw, v) }
            tObj.put(ctx, ij)
        }
        root.put("t", tObj)
        return root
    }
}
