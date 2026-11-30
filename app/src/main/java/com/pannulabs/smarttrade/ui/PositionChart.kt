package com.pannulabs.smarttrade.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pannulabs.smarttrade.Candle
import com.pannulabs.smarttrade.CandleStream
import com.pannulabs.smarttrade.Candles
import com.pannulabs.smarttrade.Position
import androidx.compose.material3.TextButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

private val UpC = Color(0xFF26A69A)
private val DownC = Color(0xFFEF5350)
private val PriceC = Color(0xFF3D8BFD)
private val GridC = Color(0xFF1A2130)
private const val MIN_VW = 20f
private const val MAX_VW = 400f

/** Chart of one open position, opened from the position card. [mode] is the engine's PAPER / DEMO / LIVE badge. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PositionChartSheet(
    p: Position, mode: String, engine: suspend (String, JSONObject) -> Result<JSONObject>, onDismiss: () -> Unit,
) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss, sheetState = sheet, containerColor = Bg,
        dragHandle = { BottomSheetDefaults.DragHandle(color = Border) },
    ) { PositionChartContent(p, mode, engine) }
}

/** Which part of the chart is shown and how. Plain state, read while drawing, so a change only redraws. */
private class ChartView {
    var vw by mutableFloatStateOf(70f)       // candles across the plot
    var off by mutableFloatStateOf(0f)       // candle index at the left edge
    var auto by mutableStateOf(true)         // price range follows the visible candles
    var lo by mutableFloatStateOf(0f)
    var hi by mutableFloatStateOf(1f)
    var ready = false
}

@Composable
private fun PositionChartContent(p: Position, mode: String, engine: suspend (String, JSONObject) -> Result<JSONObject>) {
    val demo = mode == "DEMO"
    val long = p.side == "LONG"
    val candles = remember { mutableStateListOf<Candle>() }
    var failed by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableStateOf(0) }
    var live by remember { mutableStateOf(false) }
    var tickUp by remember { mutableStateOf<Boolean?>(null) }
    var tickAt by remember { mutableLongStateOf(0L) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val view = remember { ChartView() }

    // Where the candles come from: Binance directly from the phone, or (when this network blocks Binance) the engine.
    var source by remember { mutableStateOf<String?>(null) }
    fun applyCandle(c: Candle) {
        val prev = candles.lastOrNull()?.c
        Candles.merge(candles, c)
        if (source == "direct") Candles.remember(p.symbol, demo, c)
        if (prev != null && c.c != prev) { tickUp = c.c > prev; tickAt = System.currentTimeMillis() }
    }

    LaunchedEffect(p.symbol, demo, attempt) {
        failed = null; source = null; live = false
        if (!Candles.directBlocked()) {
            val l = try { withTimeout(15_000) { Candles.load(p.symbol, demo, p.openedMs) } }
                catch (e: TimeoutCancellationException) { null }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { null }
            if (!l.isNullOrEmpty()) { candles.clear(); candles.addAll(l); source = "direct"; return@LaunchedEffect }
            Candles.markBlocked()                                       // this network can't reach Binance
        }
        val args = JSONObject().put("symbol", p.symbol).put("from_ms", Candles.startFor(p.openedMs, System.currentTimeMillis()))
        engine("candles", args)
            .onSuccess { r ->
                val l = Candles.parseEngine(r)
                if (l.isEmpty()) failed = "No chart data for ${p.symbol}."
                else { candles.clear(); candles.addAll(l); live = r.optBoolean("live"); source = "engine" }
            }
            .onFailure { e ->
                val m = e.message ?: ""
                failed = when {
                    "unknown command" in m -> "This network blocks Binance, and your engine needs an update to load charts."
                    "not connected" in m -> "This network blocks Binance, and the engine is not connected."
                    else -> "Couldn't load the chart: $m"
                }
            }
    }
    DisposableEffect(source) {                                          // direct: Binance live stream on the phone
        val s = if (source == "direct") CandleStream(p.symbol, demo, onCandle = { c -> if (candles.isNotEmpty()) applyCandle(c) },
            onConnected = { live = it }).also { it.start() } else null
        onDispose { s?.close() }
    }
    LaunchedEffect(source) {
        if (source == "direct") {                                       // stream blocked on this network: use the engine
            delay(12_000)
            if (!live) source = "engine"
        }
        if (source == "engine") while (true) {                         // engine: poll the newest candle every 2 s
            delay(2_000)
            val since = candles.lastOrNull()?.t ?: continue
            engine("candles", JSONObject().put("symbol", p.symbol).put("since_ms", since))
                .onSuccess { r -> Candles.parseEngine(r).forEach { applyCandle(it) }; live = r.optBoolean("live") }
                .onFailure { live = false }
        }
    }
    LaunchedEffect(Unit) { while (true) { delay(200); now = System.currentTimeMillis() } }

    val cur = candles.lastOrNull()?.c ?: p.mark
    val dir = if (long) 1.0 else -1.0
    val pct = if (p.entry > 0) dir * (cur / p.entry - 1) * 100 else 0.0
    val slPct = if (p.entry > 0) abs(p.entry - p.sl) / p.entry * 100 else 0.0
    val r = if (slPct > 0) pct / slPct else 0.0
    val plCol = pnlColor(pct)

    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp).navigationBarsPadding().padding(bottom = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(p.symbol, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = TextC)
            Spacer(Modifier.width(8.dp))
            SideText(p.side)
            Spacer(Modifier.width(6.dp))
            when (mode) {
                "PAPER" -> Badge("PAPER", Blue)
                "DEMO" -> Badge("DEMO", Amber)
                "LIVE" -> Badge("LIVE", Red)
            }
            Spacer(Modifier.weight(1f))
            Box(Modifier.size(7.dp).background(if (live) Green else Faint, CircleShape))
            Spacer(Modifier.width(5.dp))
            Text(if (live) "Live" else "Connecting", color = Muted, fontSize = 12.sp)
        }
        Row(Modifier.padding(top = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.Bottom) {
            Text(String.format(Locale.US, "%+.2f%%", pct), color = plCol, fontWeight = FontWeight.Bold, fontSize = 22.sp)
            Spacer(Modifier.width(10.dp))
            Text(String.format(Locale.US, "%+.2f R", r), color = plCol, fontSize = 14.sp,
                modifier = Modifier.padding(bottom = 2.dp))
        }
        Box(
            Modifier.fillMaxWidth().height(330.dp).background(Panel, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            when {
                candles.isNotEmpty() -> CandleChart(candles, p, cur, view,
                    tagColor = if (now - tickAt < 400) (if (tickUp == true) Green else Red) else PriceC)
                failed != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(failed ?: "", color = Muted, fontSize = 13.sp)
                    TextButton(onClick = { attempt++ }) { Text("Retry", color = Brand, fontWeight = FontWeight.SemiBold) }
                }
                else -> Text("Loading chart...", color = Muted, fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InfoTile("Entry", price(p.entry), TextC, Modifier.weight(1f))
            InfoTile("Stop-loss", "${price(p.sl)} (${String.format(Locale.US, "%.1f", slPct)}%)", Red, Modifier.weight(1f))
            InfoTile("Opened", ts(p.openedMs), TextC, Modifier.weight(1f))
        }
        Text("Drag to move · pinch to zoom · drag the price scale to stretch · double-tap to reset",
            color = Faint, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun InfoTile(label: String, value: String, color: Color, modifier: Modifier) {
    Column(modifier.background(Panel, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 8.dp)) {
        Text(label, color = Muted, fontSize = 11.sp, maxLines = 1)
        Text(value, color = color, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** Index of the candle the trade was opened in (the candle containing openedMs). */
private fun entryIndex(c: List<Candle>, openedMs: Long): Int {
    if (openedMs <= 0) return -1
    var i = c.indexOfLast { it.t <= openedMs }
    if (i < 0) i = 0
    return i
}

/** Best price since entry (highest high for longs, lowest low for shorts) and the top of the green zone:
 *  the best price plus a little room (15% of the move, at least 0.3R) so it stays visible near the entry. */
private fun rewardZone(c: List<Candle>, p: Position, eIdx: Int): Pair<Double, Double> {
    val long = p.side == "LONG"
    var best = p.entry
    if (eIdx >= 0) for (i in eIdx until c.size) best = if (long) max(best, c[i].h) else min(best, c[i].l)
    val move = abs(best - p.entry)
    val pad = max(move * 0.15, abs(p.entry - p.sl) * 0.3)
    return best to (p.entry + (if (long) 1 else -1) * (move + pad))
}

/** Price range that fits the visible candles (plus the position lines while the position box is on screen). */
private fun fit(c: List<Candle>, view: ChartView, p: Position, eIdx: Int): Pair<Float, Float> {
    val s = max(0, floor(view.off).toInt())
    val e = min(c.size, ceil(view.off + view.vw).toInt() + 1)
    var lo = Double.MAX_VALUE
    var hi = -Double.MAX_VALUE
    for (i in s until e) { lo = min(lo, c[i].l); hi = max(hi, c[i].h) }
    if (lo == Double.MAX_VALUE) { lo = c.last().l; hi = c.last().h }
    if (eIdx >= 0 && eIdx < view.off + view.vw) {
        val top = rewardZone(c, p, eIdx).second
        lo = minOf(lo, p.entry, p.sl, top); hi = maxOf(hi, p.entry, p.sl, top)
    }
    val m = (hi - lo) * 0.08
    return (lo - m).toFloat() to (hi + m).toFloat()
}

private fun niceStep(range: Float): Float {
    if (range <= 0f || range.isNaN()) return 1f
    val raw = range / 6f
    val pw = 10f.pow(floor(log10(raw)))
    val n = raw / pw
    return (if (n < 1.5f) 1f else if (n < 3f) 2f else if (n < 7f) 5f else 10f) * pw
}

@Composable
private fun CandleChart(c: List<Candle>, p: Position, cur: Double, view: ChartView, tagColor: Color) {
    val density = LocalDensity.current
    val axisW = with(density) { 66.dp.toPx() }
    val axisH = with(density) { 22.dp.toPx() }
    val textPx = with(density) { 11.sp.toPx() }
    val n = c.size
    val eIdx = entryIndex(c, p.openedMs)

    if (!view.ready) {                                   // first view: newest candles, with the entry in view
        view.vw = min(70f, max(MIN_VW, n.toFloat()))
        view.off = n - view.vw + 4
        if (eIdx >= 0 && eIdx - 6 < view.off) {
            view.off = max(0f, eIdx - 6f)
            view.vw = (n - view.off + 4).coerceIn(MIN_VW, MAX_VW)
        }
        view.ready = true
    }
    val paint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = textPx; typeface = Typeface.DEFAULT }
    }
    val dayFmt = remember { SimpleDateFormat("d MMM", Locale.getDefault()) }
    val tz = remember { TimeZone.getDefault() }
    var lastTap by remember { mutableLongStateOf(0L) }

    Canvas(
        Modifier.fillMaxSize().pointerInput(n) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val w = size.width.toFloat()
                val plotW = w - axisW
                val plotH = size.height - axisH
                val zone = when {
                    down.position.x > plotW && down.position.y > plotH -> 3   // "A" corner: back to auto-fit
                    down.position.x > plotW -> 1                 // price scale
                    down.position.y > plotH -> 2                 // time axis
                    else -> 0                                    // chart
                }
                if (down.uptimeMillis - lastTap < 300) { view.auto = true; lastTap = 0L } else lastTap = down.uptimeMillis
                down.consume()
                var pinchDist = 0f; var pinchVw = 0f; var pinchIdx = 0f
                var dyTotal = 0f
                while (true) {
                    val ev = awaitPointerEvent()
                    val pressed = ev.changes.filter { it.pressed }
                    if (pressed.isEmpty()) break
                    if (pressed.size >= 2) {                     // pinch: zoom time around the fingers
                        val a = pressed[0].position; val b = pressed[1].position
                        val dist = max(40f, abs(a.x - b.x))
                        val cx = ((a.x + b.x) / 2).coerceIn(0f, plotW)
                        if (pinchDist == 0f) { pinchDist = dist; pinchVw = view.vw; pinchIdx = view.off + cx / (plotW / view.vw) }
                        else {
                            val nv = (pinchVw * pinchDist / dist).coerceIn(MIN_VW, MAX_VW)
                            view.vw = nv
                            view.off = pinchIdx - cx / (plotW / nv)
                        }
                    } else {
                        pinchDist = 0f
                        val d = pressed[0].positionChange()
                        when (zone) {
                            1 -> {                               // stretch / squeeze prices
                                if (view.auto) { val (l, h) = fit(c, view, p, eIdx); view.lo = l; view.hi = h; view.auto = false }
                                val mid = (view.lo + view.hi) / 2
                                val half = (view.hi - view.lo) / 2 * exp(d.y * 0.006f)
                                view.lo = mid - half; view.hi = mid + half
                            }
                            2 -> {                               // zoom time, right edge fixed
                                val right = view.off + view.vw
                                view.vw = (view.vw * exp(-d.x * 0.006f)).coerceIn(MIN_VW, MAX_VW)
                                view.off = right - view.vw
                            }
                            3 -> {}
                    else -> {                            // pan; vertical pan switches auto-fit off
                                view.off -= d.x / (plotW / view.vw)
                                dyTotal += d.y
                                if (!view.auto || abs(dyTotal) > 24f) {
                                    if (view.auto) { val (l, h) = fit(c, view, p, eIdx); view.lo = l; view.hi = h; view.auto = false }
                                    val sh = d.y / plotH * (view.hi - view.lo)
                                    view.lo += sh; view.hi += sh
                                }
                            }
                        }
                    }
                    view.off = view.off.coerceIn(-view.vw * 0.6f, n - view.vw * 0.25f)
                    ev.changes.forEach { it.consume() }
                }
                if (zone == 3) view.auto = true
            }
        },
    ) {
        val plotW = size.width - axisW
        val plotH = size.height - axisH
        val (lo0, hi0) = if (view.auto) fit(c, view, p, eIdx) else view.lo to view.hi
        if (!lo0.isFinite() || !hi0.isFinite() || hi0 <= lo0) return@Canvas
        val lo = lo0; val hi = hi0
        val cw = plotW / view.vw
        fun x(i: Float) = (i - view.off) * cw + cw / 2
        fun y(v: Double) = ((hi - v) / (hi - lo) * plotH).toFloat()
        val step = niceStep(hi - lo)
        val dec = when { step < 0.0001f -> 6; step < 0.001f -> 5; step < 0.01f -> 4; step < 0.1f -> 3; step < 1f -> 2; step < 10f -> 1; else -> 0 }
        val tagDec = max(dec, 2)
        val s = max(0, floor(view.off).toInt() - 1)
        val e = min(n, ceil(view.off + view.vw).toInt() + 1)
        val entryX = if (eIdx >= 0) x(eIdx.toFloat()) - cw / 2 else Float.NaN
        val boxRight = x((n - 1).toFloat()) + cw * 6
        val nowY = y(cur); val entryY = y(p.entry); val slY = y(p.sl)
        val good = (if (p.side == "LONG") 1 else -1) * (cur - p.entry) >= 0
        val (best, zoneTop) = rewardZone(c, p, eIdx)
        val bestY = y(best); val zoneY = y(zoneTop)

        clipRect(0f, 0f, plotW, plotH) {
            var v = ceil(lo / step) * step                                   // price grid (bounded: never hangs)
            var g = 0
            while (v < hi && g++ < 40) { drawLine(GridC, Offset(0f, y(v.toDouble())), Offset(plotW, y(v.toDouble())), 1f); v += step }
            val days = (view.vw / 4f).let { if (it > 35) 14 else if (it > 17) 7 else if (it > 8) 3 else 1 }
            for (i in s until e) {                                            // day lines (local time)
                val day = (c[i].t + tz.getOffset(c[i].t)) / 86_400_000L
                val prevDay = if (i > 0) (c[i - 1].t + tz.getOffset(c[i - 1].t)) / 86_400_000L else day - 1
                if (day != prevDay && day % days == 0L) drawLine(GridC, Offset(x(i.toFloat()), 0f), Offset(x(i.toFloat()), plotH), 1f)
            }
            if (!entryX.isNaN() && entryX < plotW) {                          // position box
                val left = entryX
                val wBox = boxRight - left
                drawRect(Red.copy(alpha = 0.14f), Offset(left, min(entryY, slY)), Size(wBox, abs(slY - entryY)))
                drawRect(Green.copy(alpha = 0.10f), Offset(left, min(entryY, zoneY)), Size(wBox, abs(zoneY - entryY)))
                drawRect((if (good) Green else Red).copy(alpha = if (good) 0.20f else 0.24f),     // where it is now
                    Offset(left, min(entryY, nowY)), Size(wBox, abs(nowY - entryY)))
                if (best != p.entry) drawLine(Green.copy(alpha = 0.7f), Offset(left, bestY), Offset(boxRight, bestY), 1.5f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f, 5f)))
                drawLine(TextC, Offset(left, entryY), Offset(boxRight, entryY), 2.5f)
            }
            for (i in s until e) {                                            // candles
                val k = c[i]
                val col = if (k.c >= k.o) UpC else DownC
                val cx = x(i.toFloat())
                drawLine(col, Offset(cx, y(k.h)), Offset(cx, y(k.l)), max(1f, cw * 0.1f))
                val top = y(max(k.o, k.c)); val bot = y(min(k.o, k.c))
                drawRect(col, Offset(cx - cw * 0.36f, top), Size(cw * 0.72f, max(1.5f, bot - top)))
            }
            if (!entryX.isNaN() && entryX < plotW) {                          // box labels + entry arrow
                val tx = max(entryX, 0f) + 12f
                if (abs(slY - entryY) > textPx * 1.8f)
                    text(String.format(Locale.US, "Risk %.1f%% · 1R", abs(p.entry - p.sl) / p.entry * 100), tx,
                        (entryY + slY) / 2 + textPx / 3, Red, paint)
                if (best != p.entry && abs(bestY - entryY) > textPx * 1.8f && abs(bestY - nowY) > textPx * 1.4f) {
                    val bp = abs(best / p.entry - 1) * 100
                    text(String.format(Locale.US, "Best +%.2f%%", bp), tx, bestY - textPx * 0.4f, Green, paint)
                }
                if (abs(nowY - entryY) > textPx * 1.8f) {
                    val pct = (if (p.side == "LONG") 1 else -1) * (cur / p.entry - 1) * 100
                    text(String.format(Locale.US, "%+.2f%%", pct), tx, (entryY + nowY) / 2 + textPx / 3, if (good) Green else Red, paint)
                }
                val k = c[eIdx]; val mx = x(eIdx.toFloat()); val a = textPx * 0.8f
                val path = Path()
                if (p.side == "LONG") { val my = y(k.l) + 6f; path.moveTo(mx, my); path.lineTo(mx - a / 1.6f, my + a); path.lineTo(mx + a / 1.6f, my + a) }
                else { val my = y(k.h) - 6f; path.moveTo(mx, my); path.lineTo(mx - a / 1.6f, my - a); path.lineTo(mx + a / 1.6f, my - a) }
                path.close()
                drawPath(path, if (p.side == "LONG") Green else Red)
            }
            drawLine(Red, Offset(0f, slY), Offset(plotW, slY), 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f)))
            drawLine(PriceC, Offset(0f, nowY), Offset(plotW, nowY), 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 6f)))
        }

        drawRect(Panel, Offset(plotW, 0f), Size(axisW, size.height))         // axes
        drawRect(Panel, Offset(0f, plotH), Size(size.width, axisH))
        drawLine(Border, Offset(plotW, 0f), Offset(plotW, plotH), 1f)
        drawLine(Border, Offset(0f, plotH), Offset(plotW, plotH), 1f)
        var v = ceil(lo / step) * step
        var g = 0
        while (v < hi && g++ < 40) {
            val yy = y(v.toDouble())
            if (yy > textPx && yy < plotH - 4) text(String.format(Locale.US, "%.${dec}f", v), plotW + 8f, yy + textPx / 3, Muted, paint)
            v += step
        }
        val days = (view.vw / 4f).let { if (it > 35) 14 else if (it > 17) 7 else if (it > 8) 3 else 1 }
        for (i in s until e) {
            val day = (c[i].t + tz.getOffset(c[i].t)) / 86_400_000L
            val prevDay = if (i > 0) (c[i - 1].t + tz.getOffset(c[i - 1].t)) / 86_400_000L else day - 1
            val xx = x(i.toFloat())
            if (day != prevDay && day % days == 0L && xx > 30f && xx < plotW - 30f)
                text(dayFmt.format(Date(c[i].t)), xx - textPx * 1.6f, plotH + axisH * 0.72f, Muted, paint)
        }
        fun tag(value: Double, bg: Color, fg: Color) {
            val yy = y(value)
            if (yy < -textPx || yy > plotH + textPx) return
            drawRect(bg, Offset(plotW + 1f, yy - textPx * 0.85f), Size(axisW - 1f, textPx * 1.7f))
            text(String.format(Locale.US, "%.${tagDec}f", value), plotW + 6f, yy + textPx / 3, fg, paint)
        }
        tag(p.entry, TextC, Bg)
        tag(p.sl, Red, Bg)
        tag(cur, tagColor, Color.White)
        if (!view.auto) {                                                  // "A": auto-fit is off
            drawRect(Panel2, Offset(plotW + 4f, plotH + 3f), Size(axisW - 8f, axisH - 6f))
            text("A", plotW + axisW / 2 - textPx / 3, plotH + axisH * 0.72f, TextC, paint)
        }
    }
}

private fun DrawScope.text(s: String, x: Float, y: Float, color: Color, paint: Paint) =
    drawIntoCanvas { paint.color = color.toArgb(); it.nativeCanvas.drawText(s, x, y, paint) }
