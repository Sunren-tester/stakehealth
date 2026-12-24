package app.stakehealth.seeker.data

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Keeps raw API answers so a report can be rebuilt without a network. Keys are hashed; values are JSON texts. */
interface ResponseCache {
    /** Saved answer for [key] in [scope], or null. Never throws. */
    fun get(scope: String, key: String): String?
    fun put(scope: String, key: String, text: String)
}

/**
 * Files in the app's private storage (`allowBackup` is off): `<dir>/<hash(scope)>/<hash(key)>.gz`. Only answers are
 * stored; the RPC URL, which may hold an API key, is part of the hash and never written. When the total exceeds
 * [maxBytes], the files not used for the longest time are deleted.
 */
class FileResponseCache(private val dir: File, private val maxBytes: Long = 20L * 1024 * 1024) : ResponseCache {
    private var writtenSinceTrim = Long.MAX_VALUE / 2 // trim on the first write

    override fun get(scope: String, key: String): String? {
        val f = file(scope, key)
        return try {
            if (!f.isFile) return null
            val text = GZIPInputStream(f.inputStream()).use { it.readBytes().toString(Charsets.UTF_8) }
            f.setLastModified(System.currentTimeMillis())
            text
        } catch (e: IOException) {
            f.delete() // truncated or damaged
            null
        }
    }

    override fun put(scope: String, key: String, text: String) {
        val f = file(scope, key)
        try {
            f.parentFile?.mkdirs()
            // Written aside and renamed, so a reader never sees half a file.
            val tmp = File.createTempFile("answer", ".tmp", f.parentFile)
            GZIPOutputStream(tmp.outputStream()).use { it.write(text.toByteArray(Charsets.UTF_8)) }
            if (!tmp.renameTo(f)) tmp.delete()
            trimIfNeeded(f.length())
        } catch (_: IOException) {
            // Storage full or gone: the app works without a cache.
        }
    }

    @Synchronized private fun trimIfNeeded(written: Long) {
        writtenSinceTrim += written
        if (writtenSinceTrim < maxBytes / 10) return
        writtenSinceTrim = 0
        val files = dir.walkTopDown().filter { it.isFile }.sortedByDescending { it.lastModified() }.toList()
        var total = 0L
        for (f in files) {
            total += f.length()
            if (total > maxBytes) f.delete()
        }
    }

    private fun file(scope: String, key: String) = File(File(dir, hash(scope)), hash(key) + ".gz")

    private fun hash(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).take(16).joinToString("") { "%02x".format(it) }
}

/** Scope for answers that can never change (closed epochs, confirmed transactions): shared by all addresses. */
const val SCOPE_FINAL = "final"

/**
 * How a client uses the cache for one checked address. Online: every answer is saved, and final answers are reused.
 * [offline]: nothing is sent; only saved answers are used.
 */
class CacheUse(private val cache: ResponseCache, private val scope: String, val offline: Boolean) {
    fun read(key: String, final: Boolean): String? = if (final) cache.get(SCOPE_FINAL, key) else if (offline) cache.get(scope, key) else null
    fun save(key: String, text: String, final: Boolean) = cache.put(if (final) SCOPE_FINAL else scope, key, text)
}

/** Reason used when an answer is missing while offline. */
const val NOT_CACHED = "not saved on this phone"
