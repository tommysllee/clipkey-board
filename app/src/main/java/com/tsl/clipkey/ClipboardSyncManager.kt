package com.tsl.clipkey

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import java.security.MessageDigest

class ClipboardSyncManager(context: Context) {
    private val prefs = PrefsManager(context)
    private val auth = FirebaseAuth.getInstance()
    private val db = FirebaseFirestore.getInstance()
    private val handler = Handler(Looper.getMainLooper())
    private var clipsListener: ListenerRegistration? = null
    private var dictListener: ListenerRegistration? = null
    private var periodicRunnable: Runnable? = null

    companion object {
        const val CLIP_TTL_MS = 60L * 60L * 1000L // 1 hour

        fun isPermanent(item: ClipboardItem): Boolean =
            item.pinned || item.shortcut.isNotBlank()

        fun isExpired(item: ClipboardItem, now: Long = System.currentTimeMillis()): Boolean {
            if (isPermanent(item)) return false
            return item.timestamp > 0L && (now - item.timestamp) >= CLIP_TTL_MS
        }

        fun remainingMinutes(item: ClipboardItem, now: Long = System.currentTimeMillis()): Int? {
            if (isPermanent(item) || item.timestamp <= 0L) return null
            val left = CLIP_TTL_MS - (now - item.timestamp)
            if (left <= 0L) return 0
            return ((left + 59_999L) / 60_000L).toInt().coerceIn(1, 60)
        }
    }

    private val chunkSize = 200_000
    private val prunedIds = HashSet<String>()
    private val recentEntityHashes = LinkedHashMap<String, Long>()

    private fun filterAndPrune(u: String, list: List<ClipboardItem>): List<ClipboardItem> {
        val now = System.currentTimeMillis()
        val active = ArrayList<ClipboardItem>(list.size)
        for (item in list) {
            if (isExpired(item, now)) {
                if (item.id.isNotBlank() && prunedIds.add(item.id)) {
                    try {
                        clipsCol(u).document(item.id).delete()
                    } catch (_: Exception) {}
                }
            } else {
                active.add(item)
            }
        }
        if (prunedIds.size > 500) prunedIds.clear()
        return active
    }

    fun isSignedIn(): Boolean = auth.currentUser != null

    fun userEmail(): String? = auth.currentUser?.email

    fun uid(): String? = auth.currentUser?.uid

    private fun clipsCol(uid: String) = db.collection("users").document(uid).collection("clips")
    private fun dictCol(uid: String) = db.collection("users").document(uid).collection("dictionary")

    fun startListeningClips(
        onUpdate: (List<ClipboardItem>) -> Unit,
        onError: (String) -> Unit
    ) {
        val u = uid() ?: run {
            onUpdate(emptyList())
            return
        }
        clipsListener?.remove()
        clipsListener = clipsCol(u)
            .orderBy("timestamp", Query.Direction.DESCENDING)
            .addSnapshotListener { snap, err ->
                if (err != null) {
                    onError(err.localizedMessage ?: "Sync error")
                    return@addSnapshotListener
                }
                val list = snap?.documents?.mapNotNull { doc ->
                    try {
                        ClipboardItem(
                            id = doc.id,
                            text = doc.getString("text") ?: "",
                            shortcut = doc.getString("shortcut") ?: "",
                            pinned = doc.getBoolean("pinned") ?: false,
                            timestamp = doc.getLong("timestamp") ?: 0L,
                            chunkCount = (doc.getLong("chunkCount") ?: 0L).toInt(),
                            displayLength = (doc.getLong("displayLength") ?: 0L).toInt()
                        )
                    } catch (_: Exception) {
                        null
                    }
                }.orEmpty()
                onUpdate(filterAndPrune(u, list))
            }
    }

    fun startListeningDictionary(onUpdate: (List<DictEntry>) -> Unit) {
        val u = uid() ?: run {
            onUpdate(emptyList())
            return
        }
        dictListener?.remove()
        dictListener = dictCol(u)
            .orderBy("timestamp", Query.Direction.DESCENDING)
            .addSnapshotListener { snap, _ ->
                val list = snap?.documents?.mapNotNull { doc ->
                    try {
                        DictEntry(
                            id = doc.id,
                            phrase = doc.getString("phrase") ?: "",
                            shortcut = doc.getString("shortcut") ?: "",
                            lang = doc.getString("lang") ?: "all",
                            timestamp = doc.getLong("timestamp") ?: 0L
                        )
                    } catch (_: Exception) {
                        null
                    }
                }.orEmpty()
                onUpdate(list)
            }
    }

    fun startPeriodicSync(onTick: () -> Unit) {
        periodicRunnable?.let { handler.removeCallbacks(it) }
        if (!prefs.clipAutoSync5Min) return
        val r = object : Runnable {
            override fun run() {
                if (isSignedIn() && prefs.clipAutoSync5Min) {
                    onTick()
                }
                handler.postDelayed(this, 5 * 60 * 1000L)
            }
        }
        periodicRunnable = r
        handler.postDelayed(r, 5 * 60 * 1000L)
    }

    fun stopListening() {
        clipsListener?.remove()
        clipsListener = null
        dictListener?.remove()
        dictListener = null
        periodicRunnable?.let { handler.removeCallbacks(it) }
        periodicRunnable = null
    }

    fun forceFetchClips(onUpdate: (List<ClipboardItem>) -> Unit) {
        val u = uid() ?: return
        clipsCol(u).orderBy("timestamp", Query.Direction.DESCENDING).get()
            .addOnSuccessListener { snap ->
                val list = snap.documents.mapNotNull { doc ->
                    try {
                        ClipboardItem(
                            id = doc.id,
                            text = doc.getString("text") ?: "",
                            shortcut = doc.getString("shortcut") ?: "",
                            pinned = doc.getBoolean("pinned") ?: false,
                            timestamp = doc.getLong("timestamp") ?: 0L,
                            chunkCount = (doc.getLong("chunkCount") ?: 0L).toInt(),
                            displayLength = (doc.getLong("displayLength") ?: 0L).toInt()
                        )
                    } catch (_: Exception) {
                        null
                    }
                }
                onUpdate(filterAndPrune(u, list))
            }
    }

    fun pushClip(
        text: String,
        shortcut: String = "",
        force: Boolean = false,
        pinned: Boolean = false,
        updateLastHash: Boolean = true,
        onDone: ((Boolean, String?) -> Unit)? = null
    ) {
        val u = uid() ?: run {
            onDone?.invoke(false, "Belum login Google")
            return
        }
        if (text.isEmpty()) {
            onDone?.invoke(false, "Teks kosong")
            return
        }
        val hash = sha256(text)
        val now = System.currentTimeMillis()
        if (updateLastHash) {
            if (!force && hash == prefs.lastPushedHash) {
                onDone?.invoke(true, null)
                return
            }
            prefs.lastPushedHash = hash
        } else if (!force) {
            val prev = recentEntityHashes[hash]
            if (prev != null && (now - prev) < CLIP_TTL_MS) {
                onDone?.invoke(true, null)
                return
            }
        }
        recentEntityHashes[hash] = now
        if (recentEntityHashes.size > 120) {
            val it = recentEntityHashes.entries.iterator()
            if (it.hasNext()) { it.next(); it.remove() }
        }
        val docRef = clipsCol(u).document()
        val ts = now
        if (text.length <= chunkSize) {
            val data = hashMapOf(
                "text" to text,
                "shortcut" to shortcut.trim(),
                "pinned" to pinned,
                "timestamp" to ts,
                "chunkCount" to 0,
                "displayLength" to text.length
            )
            docRef.set(data)
                .addOnSuccessListener { onDone?.invoke(true, null) }
                .addOnFailureListener { onDone?.invoke(false, it.localizedMessage) }
        } else {
            val chunks = text.chunked(chunkSize)
            val data = hashMapOf(
                "text" to text.take(400),
                "shortcut" to shortcut.trim(),
                "pinned" to pinned,
                "timestamp" to ts,
                "chunkCount" to chunks.size,
                "displayLength" to text.length
            )
            docRef.set(data)
                .addOnSuccessListener {
                    val batch = db.batch()
                    chunks.forEachIndexed { idx, part ->
                        batch.set(docRef.collection("chunks").document("c_$idx"), hashMapOf("index" to idx, "data" to part))
                    }
                    batch.commit()
                        .addOnSuccessListener { onDone?.invoke(true, null) }
                        .addOnFailureListener { onDone?.invoke(false, it.localizedMessage) }
                }
                .addOnFailureListener { onDone?.invoke(false, it.localizedMessage) }
        }
    }

    fun updateClip(
        item: ClipboardItem,
        newText: String,
        newShortcut: String,
        onDone: ((Boolean, String?) -> Unit)? = null
    ) {
        val u = uid() ?: return
        val docRef = clipsCol(u).document(item.id)
        val ts = System.currentTimeMillis()
        if (newText.length <= chunkSize) {
            val data = hashMapOf(
                "text" to newText,
                "shortcut" to newShortcut.trim(),
                "pinned" to item.pinned,
                "timestamp" to ts,
                "chunkCount" to 0,
                "displayLength" to newText.length
            )
            docRef.set(data)
                .addOnSuccessListener { onDone?.invoke(true, null) }
                .addOnFailureListener { onDone?.invoke(false, it.localizedMessage) }
        } else {
            val chunks = newText.chunked(chunkSize)
            val data = hashMapOf(
                "text" to newText.take(400),
                "shortcut" to newShortcut.trim(),
                "pinned" to item.pinned,
                "timestamp" to ts,
                "chunkCount" to chunks.size,
                "displayLength" to newText.length
            )
            docRef.set(data)
                .addOnSuccessListener {
                    val batch = db.batch()
                    chunks.forEachIndexed { idx, part ->
                        batch.set(docRef.collection("chunks").document("c_$idx"), hashMapOf("index" to idx, "data" to part))
                    }
                    batch.commit()
                        .addOnSuccessListener { onDone?.invoke(true, null) }
                        .addOnFailureListener { onDone?.invoke(false, it.localizedMessage) }
                }
                .addOnFailureListener { onDone?.invoke(false, it.localizedMessage) }
        }
    }

    fun loadFullText(item: ClipboardItem, onResult: (String) -> Unit) {
        val u = uid() ?: run { onResult(item.text); return }
        if (item.chunkCount <= 0) { onResult(item.text); return }
        clipsCol(u).document(item.id).collection("chunks")
            .orderBy("index", Query.Direction.ASCENDING)
            .get()
            .addOnSuccessListener { snap ->
                val full = snap.documents.joinToString("") { it.getString("data") ?: "" }
                onResult(if (full.isNotEmpty()) full else item.text)
            }
            .addOnFailureListener { onResult(item.text) }
    }

    fun togglePin(item: ClipboardItem) {
        val u = uid() ?: return
        clipsCol(u).document(item.id).update("pinned", !item.pinned)
    }

    fun deleteItem(item: ClipboardItem) {
        val u = uid() ?: return
        clipsCol(u).document(item.id).delete()
    }

    fun saveDictEntry(entry: DictEntry, onDone: ((Boolean) -> Unit)? = null) {
        val u = uid() ?: run { onDone?.invoke(false); return }
        val ref = if (entry.id.isBlank()) dictCol(u).document() else dictCol(u).document(entry.id)
        ref.set(
            hashMapOf(
                "phrase" to entry.phrase,
                "shortcut" to entry.shortcut.trim(),
                "lang" to entry.lang,
                "timestamp" to System.currentTimeMillis()
            )
        ).addOnSuccessListener { onDone?.invoke(true) }
            .addOnFailureListener { onDone?.invoke(false) }
    }

    fun deleteDictEntry(entry: DictEntry) {
        val u = uid() ?: return
        dictCol(u).document(entry.id).delete()
    }

    private fun sha256(s: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
