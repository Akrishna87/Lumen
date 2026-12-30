package io.github.akrishna87.lumen

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.security.MessageDigest

/**
 * Finds exact duplicates: photos whose files are identical, byte for byte. Near-duplicates (a
 * resized or re-saved copy, or two shots of a burst) aren't found.
 */
object Duplicates {
    /** (id, modified time) → the file's SHA-256, so merging one set doesn't read all the others again. */
    private val hashes = HashMap<Pair<Long, Long>, String>()

    /** Sets of copies, each oldest (lowest id) first. [items] is the Library's list, so hidden photos stay out. */
    suspend fun find(context: Context, items: List<MediaItem>): List<List<MediaItem>> {
        // Only files of the same size can be identical, so only those are read.
        val candidates = items.filter { !it.isVideo && it.sizeBytes > 0 }
            .groupBy { it.sizeBytes }
            .values.filter { it.size > 1 }
        val sets = ArrayList<List<MediaItem>>()
        for (group in candidates) {
            group.groupBy { photo -> hash(context, photo) }
                .filterKeys { it != null }
                .values.filter { it.size > 1 }
                .forEach { sets += it.sortedBy { photo -> photo.id } }
        }
        return sets
    }

    /** Null when the file can't be read (say, it has just gone). */
    private suspend fun hash(context: Context, photo: MediaItem): String? {
        val key = photo.id to photo.modifiedSec
        hashes[key]?.let { return it }
        return withContext(Dispatchers.IO) {
            val sha = MessageDigest.getInstance("SHA-256")
            val read = runCatching {
                context.contentResolver.openInputStream(photo.uri)?.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        sha.update(buffer, 0, n)
                    }
                }
            }.getOrNull()
            ensureActive()
            if (read == null) null else sha.digest().joinToString("") { "%02x".format(it) }
        }?.also { hashes[key] = it }
    }
}
