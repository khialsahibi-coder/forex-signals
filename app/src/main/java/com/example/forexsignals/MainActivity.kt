package com.example.forexsignals

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

val BG = Color(0xFF0B0F14)
val CARD = Color(0xFF141A22)
val GREEN = Color(0xFF00C087)
val RED = Color(0xFFFF4D5E)
val AMBER = Color(0xFFF5A623)
val BLUE = Color(0xFF4DA3FF)
val MUTED = Color(0xFF8A94A3)

val PAIRS = linkedMapOf(
    "EUR/USD" to "EURUSD=X", "GBP/USD" to "GBPUSD=X", "USD/JPY" to "USDJPY=X",
    "AUD/USD" to "AUDUSD=X", "USD/CAD" to "USDCAD=X",
    "Gold" to "XAUUSD=X", "Gold Live" to "PAXG-USD", "BTC/USD" to "BTC-USD"
)

enum class Signal(val label: String, val color: Color) {
    BUY("BUY", GREEN),
    SELL("SELL", RED),
    HOLD("WAIT", AMBER)
}

class Feed(val closes: List<Double>, val lastTime: Long)

fun httpGet(url: String): String {
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.setRequestProperty("User-Agent", "Mozilla/5.0")
    conn.connectTimeout = 10000
    conn.readTimeout = 10000
    try {
        return conn.inputStream.bufferedReader().readText()
    } finally {
        conn.disconnect()
    }
}

fun yahooFeed(symbol: String, interval: String, range: String): Feed {
    val sym = symbol.replace("=", "%3D")
    val json = JSONObject(httpGet("https://query1.finance.yahoo.com/v8/finance/chart/$sym?interval=$interval&range=$range"))
    val result = json.getJSONObject("chart").optJSONArray("result") ?: error("No data returned")
    val r0 = result.getJSONObject(0)
    val closeArr = r0.getJSONObject("indicators").getJSONArray("quote").getJSONObject(0).getJSONArray("close")
    val tsArr = r0.getJSONArray("timestamp")
    val out = ArrayList<Double>()
    var lastT = 0L
    for (i in 0 until closeArr.length()) {
        if (!closeArr.isNull(i)) {
            out.add(closeArr.getDouble(i))
            lastT = tsArr.getLong(i)
        }
    }
    if (out.size < 30) error("Not enough data")
    val meta = r0.optJSONObject("meta")
    val live = meta?.optDouble("regularMarketPrice", 0.0) ?: 0.0
    val liveT = meta?.optLong("regularMarketTime", 0L) ?: 0L
    if (live > 0.0) out[out.size - 1] = live
    return Feed(out.takeLast(120), maxOf(lastT, liveT))
}

fun coinbaseFeed(product: String, granularity: Int): Feed {
    val arr = JSONArray(httpGet("https://api.exchange.coinbase.com/products/$product/candles?granularity=$granularity"))
    if (arr.length() < 30) error("Not enough data")
    val rows = (0 until arr.length()).map { arr.getJSONArray(it) }.sortedBy { it.getLong(0) }
    val closes = rows.map { it.getDouble(4) }.takeLast(120).toMutableList()
    var t = rows.last().getLong(0)
    try {
        val tick = JSONObject(httpGet("https://api.exchange.coinbase.com/products/$product/ticker"))
        closes[closes.size - 1] = tick.getString("price").toDouble()
        t = System.currentTimeMillis() / 1000
    } catch (e: Exception) {
        // keep candle close if ticker fails
    }
    return Feed(closes, t)
}

fun goldYahoo(interval: String, range: String): Feed =
    listOf("XAUUSD=X", "GC=F")
        .mapNotNull { runCatching { yahooFeed(it, interval, range) }.getOrNull() }
        .maxByOrNull { it.lastTime } ?: error("No gold data available")

suspend fun fetchFeed(pair: String, tf: String): Feed = withContext(Dispatchers.IO) {
    val interval = if (tf == "15m") "15m" else "60m"
    val range = if (tf == "15m") "5d" else "1mo"
    val gran = if (tf == "15m") 900 else 3600
    when (pair) {
        "BTC/USD" -> try {
            coinbaseFeed("BTC-USD", gran)
        } catch (e: Exception) {
            yahooFeed("BTC-USD", interval, range)
        }
        "Gold Live" -> try {
            coinbaseFeed("PAXG-USD", gran)
        } catch (e: Exception) {
            goldYahoo(interval, range)
        }
        "Gold" -> goldYahoo(interval, range)
        else -> yahooFeed(PAIRS.getValue(pair), interval, range)
    }
}

fun sma(data: List<Double>, n: Int): List<Double?> =
    data.indices.map { i -> if (i < n - 1) null else data.subList(i - n + 1, i + 1).average() }

fun rsi(data: List<Double>, n: Int = 14): Double {
    if (data.size <= n) return 50.0
    var gain = 0.0; var loss = 0.0
    for (i in 1..n) {
        val d = data[i] - data[i - 1]
        if (d >= 0) gain += d else loss -= d
    }
    gain /= n; loss /= n
    for (i in n + 1 until data.size) {
        val d = data[i] - data[i - 1]
        gain = (gain * (n - 1) + maxOf(d, 0.0)) / n
        loss = (loss * (n - 1) + maxOf(-d, 0.0)) / n
    }
    return if (loss == 0.0) 100.0 else 100 - 100 / (1 + gain / loss)
}

fun signal(closes: List<Double>): Pair<Signal, Double> {
    val fast = sma(closes, 9).lastOrNull() ?: return Signal.HOLD to 50.0
    val slow = sma(closes, 21).lastOrNull() ?: return Signal.HOLD to 50.0
    val r = rsi(closes)
    val s = when {
        fast > slow && r < 70 -> Signal.BUY
        fast < slow && r > 30 -> Signal.SELL
        else -> Signal.HOLD
    }
    return s to r
}

fun atr(closes: List<Double>, n: Int = 14): Double =
    closes.takeLast(n + 1).zipWithNext { a, b -> Math.abs(b - a) }.average()

fun fmt(pair: String, v: Double): String {
    val d = when {
        pair.contains("JPY") -> 3
        pair.startsWith("Gold") || pair.startsWith("BTC") -> 2
        else -> 5
    }
    return "%.${d}f".format(v)
}

fun project(closes: List<Double>, steps: Int): Triple<Double, Double, Double> {
    val n = minOf(30, closes.size)
    val y = closes.takeLast(n)
    val xm = (n - 1) / 2.0
    val ym = y.average()
    var num = 0.0; var den = 0.0
    for (i in 0 until n) {
        num += (i - xm) * (y[i] - ym)
        den += (i - xm) * (i - xm)
    }
    val slope = if (den == 0.0) 0.0 else num / den
    val band = atr(closes) * Math.sqrt(steps.toDouble())
    val move = (slope * steps).coerceIn(-2 * band, 2 * band)
    val target = closes.last() + move
    return Triple(target, target - band, target + band)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = BG, surface = BG)) {
                Surface(color = BG) { App() }
            }
        }
    }
}

@Composable
fun App() {
    var pair by remember { mutableStateOf("EUR/USD") }
    var chartFrame by remember { mutableStateOf("15m") }
    var f15 by remember { mutableStateOf<Feed?>(null) }
    var f1h by remember { mutableStateOf<Feed?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(pair) {
        f15 = null; f1h = null
        while (true) {
            try {
                f15 = fetchFeed(pair, "15m")
                f1h = fetchFeed(pair, "1h")
                error = null
            } catch (e: Exception) {
                error = e.message ?: "Network error"
            }
            delay(30_000)
        }
    }

    Column(
        Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("KHS | FOREX PRO", fontSize = 12.sp, color = BLUE, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
        Chips(PAIRS.keys.toList(), pair) { pair = it }
        error?.let { Text(it, color = RED, fontSize = 13.sp) }

        val a = f15
        val b = f1h
        if (a == null || b == null) {
            if (error == null) Box(Modifier.fillMaxWidth().height(300.dp), Alignment.Center) { CircularProgressIndicator() }
        } else {
            val c15 = a.closes
            val c1h = b.closes
            val (s15, r15) = signal(c15)
            val (s1h, r1h) = signal(c1h)
            val final = if (s15 == s1h && s15 != Signal.HOLD) s15 else Signal.HOLD
            val last = c15.last()
            val risk = 1.5 * atr(c15)
            val sl = if (final == Signal.BUY) last - risk else last + risk
            val tp = if (final == Signal.BUY) last + 3 * risk else last - 3 * risk
            val (target, lowB, highB) = project(c15, 20)
            val up = target >= last

            val ageMin = ((System.currentTimeMillis() / 1000 - a.lastTime) / 60).coerceAtLeast(0)
            val ageText = if (ageMin < 1) "just now" else if (ageMin < 60) "$ageMin min ago" else "${ageMin / 60} h ${ageMin % 60} min ago"
            val timeText = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                .format(java.util.Date(a.lastTime * 1000))
            val stale = ageMin > 30

            Column {
                Text(pair, color = MUTED, fontSize = 14.sp)
                Text(fmt(pair, last), fontSize = 34.sp, fontWeight = FontWeight.Bold)
                Text(
                    "Price updated $timeText ($ageText)" + if (stale) "  - delayed or market closed" else "",
                    fontSize = 12.sp, color = if (stale) AMBER else MUTED
                )
                if (pair == "Gold") {
                    Text(
                        "Gold from Yahoo can be about 10 min delayed. Pick Gold Live for a real-time feed.",
                        fontSize = 11.sp, color = MUTED
                    )
                }
                if (pair == "Gold Live") {
                    Text(
                        "Real-time gold (PAXG token). Close to spot gold but not identical to your broker price.",
                        fontSize = 11.sp, color = MUTED
                    )
                }
            }

            Box(Modifier.fillMaxWidth().background(CARD, RoundedCornerShape(16.dp)).padding(12.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chips(listOf("15m", "1h"), chartFrame) { chartFrame = it }
                    val levels = if (final == Signal.HOLD) emptyList()
                    else listOf(last to MUTED, sl to RED, tp to GREEN)
                    Chart(if (chartFrame == "15m") c15 else c1h, if (chartFrame == "15m") levels else emptyList())
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Legend(BLUE, "Price"); Legend(AMBER, "SMA 9"); Legend(Color(0xFFBA68C8), "SMA 21")
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TfCard(Modifier.weight(1f), "15 MIN", s15, r15)
                TfCard(Modifier.weight(1f), "1 HOUR", s1h, r1h)
            }

            Box(Modifier.fillMaxWidth().background(CARD, RoundedCornerShape(16.dp)).padding(16.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("FINAL SIGNAL (15m + 1h agree)", fontSize = 11.sp, color = MUTED, letterSpacing = 1.sp)
                    Text(final.label, fontSize = 40.sp, fontWeight = FontWeight.Bold, color = final.color)
                    if (final == Signal.HOLD) {
                        val why = if (s15 != Signal.HOLD && s1h != Signal.HOLD && s15 != s1h)
                            "Timeframes disagree (15m ${s15.label} vs 1h ${s1h.label}). Stay out until they match."
                        else "No clear trend on both timeframes. Wait for confirmation."
                        Text(why, color = MUTED, fontSize = 14.sp)
                    } else {
                        LevelRow("Entry", fmt(pair, last), Color.White)
                        LevelRow("Stop Loss", fmt(pair, sl), RED)
                        LevelRow("Take Profit", fmt(pair, tp), GREEN)
                        Text("Risk : Reward = 1 : 3", color = BLUE, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            Box(Modifier.fillMaxWidth().background(CARD, RoundedCornerShape(16.dp)).padding(16.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("PRICE IN ~5 HOURS (ESTIMATE)", fontSize = 11.sp, color = MUTED, letterSpacing = 1.sp)
                    Text(
                        (if (up) "▲ " else "▼ ") + fmt(pair, target),
                        fontSize = 26.sp, fontWeight = FontWeight.Bold, color = if (up) GREEN else RED
                    )
                    Text("Likely range: ${fmt(pair, lowB)} to ${fmt(pair, highB)}", color = MUTED, fontSize = 13.sp)
                    Text("Based on the recent trend and volatility. A guide, not a prediction.", color = MUTED, fontSize = 11.sp)
                }
            }

            Text(
                "Sahibi Strategy use only. Not financial advice. Refreshes every 30 seconds.",
                fontSize = 11.sp, color = MUTED
            )
        }
    }
}

@Composable
fun TfCard(modifier: Modifier, title: String, s: Signal, r: Double) {
    Box(modifier.background(CARD, RoundedCornerShape(16.dp)).padding(14.dp)) {
        Column {
            Text(title, fontSize = 11.sp, color = MUTED, letterSpacing = 1.sp)
            Text(s.label, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = s.color)
            Text("RSI %.0f".format(r), fontSize = 12.sp, color = MUTED)
        }
    }
}

@Composable
fun LevelRow(label: String, value: String, color: Color) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = MUTED, fontSize = 15.sp)
        Text(value, color = color, fontSize = 17.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun Legend(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(Modifier.size(8.dp)) { drawCircle(color) }
        Text(label, fontSize = 11.sp, color = MUTED)
    }
}

@Composable
fun Chips(items: List<String>, selected: String, onPick: (String) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { FilterChip(selected == it, { onPick(it) }, { Text(it) }) }
    }
}

@Composable
fun Chart(closes: List<Double>, levels: List<Pair<Double, Color>>) {
    val fast = sma(closes, 9)
    val slow = sma(closes, 21)
    Canvas(Modifier.fillMaxWidth().height(260.dp)) {
        val all = closes + levels.map { it.first }
        val lo = all.min(); val hi = all.max()
        val range = (hi - lo).takeIf { it > 0 } ?: 1.0
        fun x(i: Int) = size.width * i / (closes.size - 1)
        fun y(v: Double) = (size.height * (1 - (v - lo) / range)).toFloat()
        fun line(vals: List<Double?>, color: Color, w: Float) {
            val p = Path(); var started = false
            vals.forEachIndexed { i, v ->
                if (v != null) {
                    if (!started) { p.moveTo(x(i), y(v)); started = true } else p.lineTo(x(i), y(v))
                }
            }
            drawPath(p, color, style = Stroke(w))
        }
        levels.forEach { (v, c) ->
            drawLine(c, Offset(0f, y(v)), Offset(size.width, y(v)), strokeWidth = 2f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f)))
        }
        line(closes, BLUE, 3f)
        line(fast, AMBER, 2f)
        line(slow, Color(0xFFBA68C8), 2f)
    }
}
