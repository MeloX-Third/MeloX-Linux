package melox.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.isActive
import melox.ui.desktop.desktopFormat
import melox.ui.desktop.desktopString

internal data class DesktopFrameSample(val estimatedFps: Double, val averageMs: Double, val maximumMs: Double)

/** Callback cadence, not actual present/display timings. No system monitor, file, or network is consulted. */
internal class DesktopFrameSampler {
    private val recent = LongArray(90)
    private var last: Long? = null
    private var slot = 0
    private var size = 0
    private var sinceSample = 0

    fun frame(nowNs: Long): DesktopFrameSample? {
        val previous = last
        if (previous == null) { last = nowNs; return null }
        if (nowNs <= previous) return null
        last = nowNs
        recent[slot] = nowNs - previous
        slot = (slot + 1) % recent.size
        size = (size + 1).coerceAtMost(recent.size)
        if (++sinceSample < 6) return null
        sinceSample = 0
        var total = 0.0
        var maximum = 0L
        for (i in 0 until size) {
            total += recent[i]
            maximum = maxOf(maximum, recent[i])
        }
        val averageMs = total / size / 1_000_000.0
        return DesktopFrameSample(1000.0 / averageMs, averageMs, maximum / 1_000_000.0)
    }
}

/** Added to the application only after an explicit developer-settings opt-in. */
@Composable
internal fun MeloXPerformanceOverlay(modifier: Modifier = Modifier) {
    var sample by remember { mutableStateOf<Pair<DesktopFrameSample, Long>?>(null) }
    LaunchedEffect(Unit) {
        val sampler = DesktopFrameSampler()
        while (isActive) {
            val value = sampler.frame(withFrameNanos { it }) ?: continue
            val vm = Runtime.getRuntime()
            sample = value to ((vm.totalMemory() - vm.freeMemory()) / (1024L * 1024L))
        }
    }
    val text = sample?.let { (frame, heap) ->
        listOf(
            desktopFormat("ui.desktop.perf.estimated", frame.estimatedFps),
            desktopFormat("ui.desktop.perf.average", frame.averageMs),
            desktopFormat("ui.desktop.perf.maximum", frame.maximumMs),
            desktopFormat("ui.desktop.perf.heap", heap)
        ).joinToString("\n")
    } ?: desktopString("ui.desktop.perf.sampling")
    Text(text, modifier.testTag("performance-overlay").semantics {
        stateDescription = if (sample == null) "sampling" else "sampled"
    }.padding(top = 48.dp, end = 12.dp)
        .background(Color.Black.copy(alpha = .72f), RoundedCornerShape(8.dp))
        .padding(horizontal = 10.dp, vertical = 6.dp), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
}
