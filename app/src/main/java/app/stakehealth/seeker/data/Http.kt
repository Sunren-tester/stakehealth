package app.stakehealth.seeker.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resumeWithException
import kotlin.random.Random

/** Retry and concurrency settings shared by the HTTP clients. */
data class RetryPolicy(
    /** Attempts after the first one, for HTTP 429/5xx and network failures. */
    val maxRetries: Int = 7,
    /** Exponential backoff base when the server gives no `Retry-After`. */
    val baseDelayMs: Long = 1_000,
    /** Upper bound for any single wait (including a server-given `Retry-After`). */
    val maxDelayMs: Long = 20_000,
)

/** HTTP status failure after retries; [retryAfterMs] is set for 429. */
internal class HttpStatusException(val code: Int, val retryAfterMs: Long?) : IOException("HTTP $code")

/**
 * OkHttp wrapper: bounded concurrency, retries with backoff for 429 (honoring `Retry-After`),
 * 5xx and network errors. Exception messages never contain the request URL (it may carry an API key).
 */
internal class RetryingHttp(
    private val client: OkHttpClient,
    maxConcurrency: Int,
    private val policy: RetryPolicy,
) {
    private val permits = Semaphore(maxConcurrency.coerceAtLeast(1))

    /** HTTP requests sent (including retries). */
    val requests = AtomicInteger()

    /** HTTP 429 responses seen (including ones later retried successfully). */
    val rateLimited = AtomicInteger()

    /**
     * Executes [request] and returns the body of a 2xx response. Every attempt, retries included, first waits for
     * [pacer]; a 429 also pushes back the pacer, so parallel calls of the same method stop hitting the limit.
     */
    suspend fun fetch(request: Request, pacer: Pacer? = null): String {
        var attempt = 0
        while (true) {
            pacer?.await()
            val outcome = permits.withPermit {
                requests.incrementAndGet()
                try {
                    client.newCall(request).await().use { r ->
                        if (r.isSuccessful) {
                            Result.success(r.body?.string().orEmpty())
                        } else {
                            if (r.code == 429) rateLimited.incrementAndGet()
                            Result.failure(HttpStatusException(r.code, retryAfterMs(r)))
                        }
                    }
                } catch (e: IOException) {
                    Result.failure(e)
                }
            }
            val err = outcome.exceptionOrNull() ?: return outcome.getOrThrow()
            val retryable = err !is HttpStatusException || err.code == 429 || err.code >= 500
            if (!retryable || attempt >= policy.maxRetries) throw err
            val backoff = (policy.baseDelayMs shl attempt.coerceAtMost(10)) + Random.nextLong(policy.baseDelayMs / 4 + 1)
            val wait = ((err as? HttpStatusException)?.retryAfterMs ?: backoff).coerceIn(0, policy.maxDelayMs)
            attempt++
            if (pacer != null && err is HttpStatusException && err.code == 429) pacer.pushBack(wait) else delay(wait)
        }
    }

    private fun retryAfterMs(r: Response): Long? =
        r.header("Retry-After")?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.times(1000)
}

/** At most [calls] requests may start in any [windowMs]. */
data class RateLimit(val calls: Int, val windowMs: Long)

/** Keeps to a [RateLimit]: callers get start times in the order they ask and suspend until then. */
internal class Pacer(private val limit: RateLimit) {
    private val lock = Any()

    /** The last [RateLimit.calls] start times given out, oldest first; some may lie ahead. */
    private val starts = ArrayDeque<Long>()
    private var blockedUntil = 0L

    suspend fun await() {
        while (true) {
            val start = synchronized(lock) {
                var t = maxOf(System.currentTimeMillis(), blockedUntil, starts.lastOrNull() ?: 0)
                if (starts.size >= limit.calls) t = maxOf(t, starts.removeFirst() + limit.windowMs)
                starts.addLast(t)
                t
            }
            delay(start - System.currentTimeMillis())
            // The server may have asked for a pause meanwhile: then queue again.
            if (synchronized(lock) { start >= blockedUntil }) return
        }
    }

    /** No call starts within the next [ms] (server said "too many requests"). */
    fun pushBack(ms: Long) = synchronized(lock) { blockedUntil = maxOf(blockedUntil, System.currentTimeMillis() + ms) }
}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            cont.resume(response) { response.close() }
        }

        override fun onFailure(call: Call, e: IOException) {
            // OkHttp messages can include the URL; keep only the exception type and a URL-free reason.
            cont.resumeWithException(IOException(sanitize(e)))
        }
    })
    cont.invokeOnCancellation { runCatching { cancel() } }
}

private fun sanitize(e: IOException): String {
    val msg = e.message.orEmpty()
    val safe = if (msg.contains("://") || msg.contains('?')) "" else msg
    return listOf(e.javaClass.simpleName, safe).filter { it.isNotEmpty() }.joinToString(": ")
}

/** Scheme and host only, for diagnostics (never the path or query, which may hold a key). */
internal fun redactUrl(url: String): String =
    runCatching { java.net.URI(url).let { "${it.scheme}://${it.host}" } }.getOrDefault("<rpc>")
