package com.pannulabs.smarttrade

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class Candle(val t: Long, val o: Double, val h: Double, val l: Double, val c: Double)

/**
 * Candles for the position chart, straight from Binance's public USDT-M futures market data (no API key; the
 * phone's own IP, so the engine's rate limits are never touched). Demo trades read Binance Demo, live and paper
 * trades read live Binance. Fetched only when a chart is opened, cached per coin in memory; a reopened chart only
 * asks for the newest candles.
 */
object Candles {
    const val INTERVAL = "6h"
    const val INTERVAL_MS = 21_600_000L
    private const val LIVE_REST = "https://fapi.binance.com"
    private const val DEMO_REST = "https://demo-fapi.binance.com"
    const val LIVE_WS = "wss://fstream.binance.com/ws/"
    const val DEMO_WS = "wss://fstream.binancefuture.com/ws/"
    private const val DAY = 86_400_000L
    private const val PAGE = 1500

    val http: OkHttpClient by lazy {
        OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(7, TimeUnit.SECONDS).pingInterval(20, TimeUnit.SECONDS).build()
    }

    /** Set when this network could not reach Binance: for a while charts go straight to the engine. */
    @Volatile private var blockedUntil = 0L
    fun directBlocked() = System.currentTimeMillis() < blockedUntil
    fun markBlocked() { blockedUntil = System.currentTimeMillis() + 5 * 60_000L }

    /** Candles from the engine's "candles" command: {"candles": [[t, o, h, l, c], ...], "live": bool}. */
    fun parseEngine(o: JSONObject): List<Candle> {
        val a = o.optJSONArray("candles") ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val k = a.optJSONArray(i) ?: return@mapNotNull null
            Candle(k.getLong(0), k.getDouble(1), k.getDouble(2), k.getDouble(3), k.getDouble(4))
        }
    }

    private class Entry(val candles: List<Candle>, val fromMs: Long)
    private val cache = HashMap<String, Entry>()
    private fun key(symbol: String, demo: Boolean) = (if (demo) "demo|" else "live|") + symbol

    /** First candle to load: 7 days before the entry, and at least 20 days of history. */
    fun startFor(openedMs: Long, nowMs: Long): Long {
        val minStart = nowMs - 20 * DAY
        val s = if (openedMs > 0) minOf(openedMs - 7 * DAY, minStart) else minStart
        return s / INTERVAL_MS * INTERVAL_MS
    }

    suspend fun load(symbol: String, demo: Boolean, openedMs: Long): List<Candle> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val start = startFor(openedMs, now)
        val hit = synchronized(cache) { cache[key(symbol, demo)] }
        val list: MutableList<Candle>
        val from: Long
        if (hit != null && hit.fromMs <= start && hit.candles.isNotEmpty()) {
            list = hit.candles.toMutableList()
            fetch(symbol, demo, list.last().t, now).forEach { merge(list, it) }      // usually 1-2 candles
            from = hit.fromMs
        } else {
            list = fetch(symbol, demo, start, now).toMutableList()
            from = start
        }
        synchronized(cache) { cache[key(symbol, demo)] = Entry(list.toList(), from) }
        list
    }

    /** Keep the cache current with candles from the live stream. */
    fun remember(symbol: String, demo: Boolean, c: Candle) = synchronized(cache) {
        val e = cache[key(symbol, demo)] ?: return@synchronized
        val l = e.candles.toMutableList()
        merge(l, c)
        cache[key(symbol, demo)] = Entry(l, e.fromMs)
    }

    /** Demo trades read Binance Demo; if it is slow, fails or has no candles for the coin, live Binance is used. */
    private fun fetch(symbol: String, demo: Boolean, startMs: Long, endMs: Long): List<Candle> {
        if (demo) {
            val got = try { fetchFrom(DEMO_REST, symbol, startMs, endMs) } catch (e: IOException) { emptyList() }
            if (got.isNotEmpty()) return got
        }
        return fetchFrom(LIVE_REST, symbol, startMs, endMs)
    }

    private fun fetchFrom(base: String, symbol: String, startMs: Long, endMs: Long): List<Candle> {
        val out = ArrayList<Candle>()
        var cur = startMs
        var pages = 0
        while (cur <= endMs && pages++ < 8) {
            val url = "$base/fapi/v1/klines?symbol=$symbol&interval=$INTERVAL&startTime=$cur&limit=$PAGE"
            val body = http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                if (!r.isSuccessful) throw IOException("Binance HTTP ${r.code}")
                r.body?.string() ?: "[]"
            }
            val got = parseKlines(body)
            if (got.isEmpty()) break
            out += got
            cur = got.last().t + INTERVAL_MS
            if (got.size < PAGE) break
        }
        return out
    }

    /** Binance REST klines: [[openTime, "open", "high", "low", "close", ...], ...] */
    fun parseKlines(json: String): List<Candle> {
        val a = JSONArray(json)
        return (0 until a.length()).map { i ->
            val k = a.getJSONArray(i)
            Candle(k.getLong(0), k.getString(1).toDouble(), k.getString(2).toDouble(), k.getString(3).toDouble(),
                k.getString(4).toDouble())
        }
    }

    /** Binance kline stream message: {"e":"kline", ..., "k":{"t":..,"o":"..","h":"..","l":"..","c":"..",...}} */
    fun parseStream(json: String): Candle? {
        val k = JSONObject(json).optJSONObject("k") ?: return null
        return Candle(k.getLong("t"), k.getString("o").toDouble(), k.getString("h").toDouble(),
            k.getString("l").toDouble(), k.getString("c").toDouble())
    }

    /** Replace the forming candle, or append a newer one. Older candles are ignored. */
    fun merge(list: MutableList<Candle>, c: Candle) {
        when {
            list.isEmpty() || c.t > list.last().t -> list.add(c)
            c.t == list.last().t -> list[list.lastIndex] = c
        }
    }
}

/**
 * Live candle stream for one open chart. Connects on [start], disconnects on [close] (when the chart closes), and
 * reconnects with a growing pause if the connection drops. For demo trades it tries Binance Demo's stream first and
 * falls back to live Binance after two failed attempts. Callbacks run on the main thread.
 */
class CandleStream(
    private val symbol: String, demo: Boolean,
    private val onCandle: (Candle) -> Unit, private val onConnected: (Boolean) -> Unit,
) {
    private val hosts = if (demo) listOf(Candles.DEMO_WS, Candles.LIVE_WS) else listOf(Candles.LIVE_WS)
    private var host = 0
    private var failures = 0
    private var ws: WebSocket? = null
    @Volatile private var closed = false
    private val main = Handler(Looper.getMainLooper())

    fun start() = connect()

    fun close() {
        closed = true
        main.removeCallbacksAndMessages(null)
        ws?.close(1000, null)
        ws = null
    }

    private fun connect() {
        if (closed) return
        val url = hosts[host] + symbol.lowercase() + "@kline_" + Candles.INTERVAL
        ws = Candles.http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                failures = 0
                main.post { if (!closed) onConnected(true) }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val c = try { Candles.parseStream(text) } catch (e: Exception) { null } ?: return
                main.post { if (!closed) onCandle(c) }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = retry()
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = retry()
        })
    }

    private fun retry() {
        if (closed) return
        main.post { if (!closed) onConnected(false) }
        failures++
        if (failures >= 2 && host < hosts.lastIndex) { host++; failures = 0 }
        val wait = minOf(30_000L, 1000L shl minOf(failures, 5))
        main.postDelayed({ connect() }, wait)
    }
}
