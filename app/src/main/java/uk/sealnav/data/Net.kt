package uk.sealnav.data

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import uk.sealnav.BuildConfig

class HttpError(val code: Int, host: String) :
    IOException(
        when (code) {
            401,
            403 -> "$host refused the key. Check it in Settings."
            429 -> "$host is busy. Try again in a moment."
            else -> "$host replied with error $code."
        }
    )

object Net {
    private val gates = HashMap<String, Semaphore>()

    /** Free community services ask for gentle use: two requests at a time per host. */
    private fun gate(host: String) = synchronized(gates) { gates.getOrPut(host) { Semaphore(2) } }

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    suspend fun get(
        url: String,
        body: String? = null,
        type: String = "application/json",
        timeoutMs: Int = 15000,
        retries: Int = 2,
        headers: Map<String, String> = emptyMap(),
        seen: (HttpURLConnection) -> Unit = {},
    ): String {
        val u = URL(url)
        return gate(u.host).withPermit {
            var wait = 600L
            var left = retries
            while (true) {
                try {
                    return@withPermit once(u, body, type, timeoutMs, headers, seen)
                } catch (e: IOException) {
                    val again = e !is HttpError || e.code == 429 || e.code >= 500
                    if (!again || left-- <= 0) throw e
                    delay(wait)
                    wait *= 2
                }
            }
            @Suppress("UNREACHABLE_CODE") ""
        }
    }

    private suspend fun once(
        u: URL,
        body: String?,
        type: String,
        timeoutMs: Int,
        headers: Map<String, String>,
        seen: (HttpURLConnection) -> Unit,
    ): String = coroutineScope {
        val c = u.openConnection() as HttpURLConnection
        var done = false
        // Blocking sockets ignore cancellation, so close the connection when the caller gives up
        val watcher =
            launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    if (!done) launchDisconnect(c)
                }
            }
        try {
            withContext(Dispatchers.IO) {
                c.connectTimeout = minOf(timeoutMs, 8000)
                c.readTimeout = timeoutMs
                c.setRequestProperty(
                    "User-Agent",
                    "Plug Pilot/${BuildConfig.VERSION_NAME} (Android)",
                )
                c.setRequestProperty("Accept-Encoding", "gzip")
                headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
                if (body != null) {
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", type)
                    c.outputStream.use { it.write(body.toByteArray()) }
                }
                val code = c.responseCode
                if (code !in 200..299) {
                    c.errorStream?.close()
                    throw HttpError(code, u.host)
                }
                seen(c)
                val raw = c.inputStream
                (if (c.contentEncoding == "gzip") GZIPInputStream(raw) else raw)
                    .bufferedReader()
                    .use { it.readText() }
                    .also { done = true }
            }
        } finally {
            watcher.cancel()
        }
    }

    private fun launchDisconnect(c: HttpURLConnection) {
        Thread { runCatching { c.disconnect() } }.start()
    }
}

fun Throwable.friendly(): String =
    when (this) {
        is HttpError -> message!!
        is java.net.UnknownHostException,
        is java.net.ConnectException -> "No internet connection."
        is java.net.SocketTimeoutException -> "The connection is too slow. Try again."
        is IOException -> "Connection problem. Try again."
        is PlanError -> message!!
        else -> "Something went wrong. Try again."
    }

class PlanError(message: String) : Exception(message)
