package com.pannulabs.smarttrade

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartDataTest {
    @Test
    fun parsesBinanceRestKlines() {
        val json = """[[1764460800000,"142.10","145.00","141.20","144.50","1000",1764482399999,"0",10,"0","0","0"],
                       [1764482400000,"144.50","146.20","143.90","145.80","800",1764503999999,"0",8,"0","0","0"]]"""
        val c = Candles.parseKlines(json)
        assertEquals(2, c.size)
        assertEquals(Candle(1764460800000, 142.10, 145.00, 141.20, 144.50), c[0])
        assertEquals(145.80, c[1].c, 1e-12)
    }

    @Test
    fun parsesStreamMessageAndIgnoresOthers() {
        val msg = """{"e":"kline","E":1764490000000,"s":"SOLUSDT","k":{"t":1764482400000,"T":1764503999999,"s":"SOLUSDT",
            "i":"6h","o":"144.50","c":"145.10","h":"146.20","l":"143.90","v":"10","x":false}}"""
        assertEquals(Candle(1764482400000, 144.50, 146.20, 143.90, 145.10), Candles.parseStream(msg))
        assertNull(Candles.parseStream("""{"result":null,"id":1}"""))
    }

    @Test
    fun mergeReplacesFormingCandleAndAppendsNewOnes() {
        val l = mutableListOf(Candle(0, 1.0, 1.0, 1.0, 1.0), Candle(Candles.INTERVAL_MS, 1.0, 1.1, 0.9, 1.0))
        Candles.merge(l, Candle(Candles.INTERVAL_MS, 1.0, 1.2, 0.9, 1.15))      // same candle: replaced
        assertEquals(2, l.size); assertEquals(1.15, l[1].c, 1e-12)
        Candles.merge(l, Candle(2 * Candles.INTERVAL_MS, 1.15, 1.16, 1.14, 1.16)) // next candle: appended
        assertEquals(3, l.size)
        Candles.merge(l, Candle(0, 9.0, 9.0, 9.0, 9.0))                          // older: ignored
        assertEquals(1.0, l[0].c, 1e-12)
    }

    @Test
    fun loadsFromAWeekBeforeEntryAndAtLeastTwentyDays() {
        val day = 86_400_000L
        val now = 1000 * day
        assertTrue(Candles.startFor(now - 2 * day, now) <= now - 20 * day)       // new trade: 20 days of context
        val old = now - 90 * day
        val s = Candles.startFor(old, now)
        assertTrue(s <= old - 7 * day && s > old - 8 * day)                      // old trade: from a week before entry
        assertEquals(0L, s % Candles.INTERVAL_MS)
    }

    @Test
    fun parsesEngineCandles() {
        val r = org.json.JSONObject("""{"candles":[[1764460800000,142.1,145.0,141.2,144.5]],"live":true}""")
        assertEquals(listOf(Candle(1764460800000, 142.1, 145.0, 141.2, 144.5)), Candles.parseEngine(r))
        assertEquals(0, Candles.parseEngine(org.json.JSONObject("{}")).size)
    }
}
