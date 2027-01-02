package org.openstrap.app.integrations

import android.util.AtomicFile
import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.openstrap.app.data.catching
import java.io.File

private const val TAG = "KeptMap"

/**
 * A small map kept in a [file] of its own, a JSON row for each entry ([row] makes one, [entry] reads it back). A file
 * that can't be read counts as empty, and a change that can't be written still holds until the app closes.
 */
class KeptMap<K, V>(
    file: File,
    private val io: CoroutineDispatcher,
    private val entry: (JSONObject) -> Pair<K, V>,
    private val row: (K, V) -> JSONObject,
) {
    private val file = AtomicFile(file)
    private val name = file.name
    private val lock = Mutex()
    private val _all = MutableStateFlow<Map<K, V>?>(null)

    /** Every entry; null until it's read from the phone. */
    val all: StateFlow<Map<K, V>?> = _all.asStateFlow()

    /** What is there, read from the phone if it wasn't yet. */
    suspend fun now(): Map<K, V> = change { it }

    /** Changes it, one change at a time, and returns what it is then. */
    suspend fun change(edit: (Map<K, V>) -> Map<K, V>): Map<K, V> = lock.withLock {
        withContext(io) {
            val before = _all.value ?: load()
            val after = edit(before)
            if (after != before) catching { save(after) }.onFailure { Log.w(TAG, "$name not saved: ${it.javaClass.simpleName}") }
            _all.value = after
            after
        }
    }

    private fun load(): Map<K, V> = runCatching {
        val rows = if (file.baseFile.exists()) JSONArray(String(file.readFully(), Charsets.UTF_8)) else JSONArray()
        (0 until rows.length()).associate { entry(rows.getJSONObject(it)) }
    }.onFailure { Log.w(TAG, "$name not readable: ${it.javaClass.simpleName}") }.getOrDefault(emptyMap())

    private fun save(all: Map<K, V>) {
        file.baseFile.parentFile?.mkdirs()
        val out = file.startWrite()
        runCatching { out.write(JSONArray(all.map { (k, v) -> row(k, v) }).toString().toByteArray(Charsets.UTF_8)) }
            .onSuccess { file.finishWrite(out) }.onFailure { file.failWrite(out) }.getOrThrow()
    }
}
