package com.example.forexsignals

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

val PAIRS = linkedMapOf(
    "EUR/USD" to "EURUSD=X", "GBP/USD" to "GBPUSD=X", "USD/JPY" to "USDJPY=X",
    "AUD/USD" to "AUDUSD=X", "USD/CAD" to "USDCAD=X", "Gold" to "GC=F"
)
val FRAMES = linkedMapOf(
    "5m" to ("5m" to "1d"), "15m" to ("15m" to "5d"),
    "1h" to ("60m" to "1mo"), "1d" to ("1d" to "6mo")
)

enum class Signal(val label: String, val color: Color) {
    BUY("BUY", Color(0xFF2E7D32)),
    SELL("SELL", Color(0xFFC62828)),
    HOLD("HOLD", Color(0xFF616161))
}

suspend fun fetchCloses(symbol: String, interval: String, range: String): List<Double> =
    withContext(Dispatchers.IO) {
        val sym = symbol.replace("=", "%3D")
        val url = URL("https://query1.finance.yahoo.com/v8/finance/chart/$sym?interval=$interval&range=$range")
        val conn = url.openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", "Mozilla/5.0")
        conn.connectTimeout = 10000
        conn.readTimeout = 10000
        try {
            val json = JSONObject(conn.inputStream.bufferedReader().readText())
            val result = json.getJSONObject("chart").optJSONArray("result")
                ?: error("No data returned")
            val arr = result.getJSONObject(0).getJSONObject("indicators")
                .getJSONArray("quote").getJSONObject(0).getJSONArray("close")
            val out = ArrayList<Double>()
            for (i in 0 until arr.length()) if (!arr.isNull(i)) out.add(arr.getDouble(i))
            if (out.size < 30) error("Not enough data")
            out.takeLast(120)
        } finally {
            conn.disconnect()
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

fun fmt(pair: String, v: Double): String {
    val d = when { pair.contains("JPY") -> 3; pair == "Gold" -> 2; else -> 5 }
    return "%.${d}f".format(v)
}

fun atr(closes: List<Double>, n: Int = 14): Double =
    closes.takeLast(n + 1).zipWithNext { a, b -> Math.abs(b - a) }.average()

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { Surface { App() } } }
    }
}

@Composable
fun App() {
    var pair by remember { mutableStateOf("EUR/USD") }
    var frame by remember { mutableStateOf("15m") }
    var closes by remember { mutableStateOf<List<Double>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(pair, frame) {
        closes = emptyList()
        val (interval, range) = FRAMES.getValue(frame)
        while (true) {
            try { closes = fetchCloses(PAIRS.getValue(pair), interval, range); error = null }
            catch (e: Exception) { error = e.message ?: "Network error" }
            delay(60_000)
        }
    }

    Column(
        Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Forex Signals", fontSize = 24.sp)
        Chips(PAIRS.keys.toList(), pair) { pair = it }
        Chips(FRAMES.keys.toList(), frame) { frame = it }
        error?.let { Text(it, color = Color(0xFFEF5350)) }

        if (closes.isEmpty()) {
            if (error == null) Box(Modifier.fillMaxWidth().height(280.dp), Alignment.Center) { CircularProgressIndicator() }
        } else {
            val (sig, r) = signal(closes)
            val last = closes.last()
            Text("%s  %s".format(pair, fmt(pair, last)), fontSize = 20.sp)
            Chart(closes)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Legend(Color(0xFF90CAF9), "Price")
                Legend(Color(0xFFFFB74D), "SMA 9")
                Legend(Color(0xFFBA68C8), "SMA 21")
            }
            Card(colors = CardDefaults.cardColors(containerColor = sig.color)) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(sig.label, fontSize = 32.sp, color = Color.White)
                    Text("RSI(14): %.1f".format(r), color = Color.White)
                    val a = atr(closes)
                    val levels = when (sig) {
                        Signal.BUY -> (last - 1.5 * a) to (last + 3.0 * a)
                        Signal.SELL -> (last + 1.5 * a) to (last - 3.0 * a)
                        Signal.HOLD -> null
                    }
                    if (levels == null) {
                        Text("No trade. Wait for a clear signal.", color = Color.White)
                    } else {
                        Spacer(Modifier.height(8.dp))
                        Text("Entry: " + fmt(pair, last), color = Color.White, fontSize = 16.sp)
                        Text("Stop Loss: " + fmt(pair, levels.first), color = Color.White, fontSize = 16.sp)
                        Text("Take Profit: " + fmt(pair, levels.second), color = Color.White, fontSize = 16.sp)
                        Text("Risk : Reward = 1 : 2", color = Color.White, fontSize = 12.sp)
                    }
                }
            }
            Text("Educational use only. Not financial advice.", fontSize = 12.sp, color = Color.Gray)
        }
    }
}

@Composable
fun Legend(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(Modifier.size(10.dp)) { drawCircle(color) }
        Text(label, fontSize = 12.sp)
    }
}

@Composable
fun Chips(items: List<String>, selected: String, onPick: (String) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { FilterChip(selected == it, { onPick(it) }, { Text(it) }) }
    }
}

@Composable
fun Chart(closes: List<Double>) {
    val fast = sma(closes, 9)
    val slow = sma(closes, 21)
    Canvas(Modifier.fillMaxWidth().height(280.dp)) {
        val lo = closes.min(); val hi = closes.max()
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
        line(closes, Color(0xFF90CAF9), 3f)
        line(fast, Color(0xFFFFB74D), 2f)
        line(slow, Color(0xFFBA68C8), 2f)
        drawLine(Color.DarkGray, Offset(0f, y(closes.last())), Offset(size.width, y(closes.last())))
    }
}
