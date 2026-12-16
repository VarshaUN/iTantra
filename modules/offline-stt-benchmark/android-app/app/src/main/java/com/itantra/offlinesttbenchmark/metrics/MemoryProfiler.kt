package com.itantra.offlinesttbenchmark.metrics

import android.os.Debug
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.max

data class MemorySnapshot(
    val rssMb: Double,
    val vmHwmMb: Double,
    val pssMb: Double,
    val nativeHeapMb: Double,
    val jvmHeapMb: Double,
)

data class PeakMemoryReport(
    val baselineRssMb: Double,
    val peakRssMb: Double,
    val vmHwmMb: Double,
    val peakPssMb: Double,
    val peakNativeHeapMb: Double,
) {
    val deltaRssMb: Double get() = (peakRssMb - baselineRssMb).coerceAtLeast(0.0)
}

object MemoryProfiler {

    fun captureSnapshot(): MemorySnapshot {
        val status = readProcStatusKb()
        val rssMb = status.rssKb / 1024.0
        val vmHwmMb = status.hwmKb / 1024.0
        val pssMb = try {
            Debug.getPss() / 1024.0
        } catch (_: Throwable) {
            rssMb
        }
        val nativeHeapMb = try {
            Debug.getNativeHeapAllocatedSize() / (1024.0 * 1024.0)
        } catch (_: Throwable) {
            0.0
        }
        val rt = Runtime.getRuntime()
        val jvmHeapMb = (rt.totalMemory() - rt.freeMemory()) / (1024.0 * 1024.0)

        return MemorySnapshot(
            rssMb = rssMb,
            vmHwmMb = vmHwmMb,
            pssMb = pssMb,
            nativeHeapMb = nativeHeapMb,
            jvmHeapMb = jvmHeapMb,
        )
    }

    inline fun <T> measurePeakMemory(
        sampleIntervalMs: Long = 25L,
        block: () -> T,
    ): Pair<T, PeakMemoryReport> {
        val baseline = captureSnapshot()
        var peakRss = baseline.rssMb
        var peakHwm = baseline.vmHwmMb
        var peakPss = baseline.pssMb
        var peakNative = baseline.nativeHeapMb

        val running = AtomicBoolean(true)
        val sampler = thread(start = true, isDaemon = true, name = "MemSampler") {
            while (running.get()) {
                val snap = captureSnapshot()
                peakRss = max(peakRss, snap.rssMb)
                peakHwm = max(peakHwm, snap.vmHwmMb)
                peakPss = max(peakPss, snap.pssMb)
                peakNative = max(peakNative, snap.nativeHeapMb)
                try {
                    Thread.sleep(sampleIntervalMs)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }

        return try {
            val result = block()
            val endSnap = captureSnapshot()
            peakRss = max(peakRss, endSnap.rssMb)
            peakHwm = max(peakHwm, endSnap.vmHwmMb)
            peakPss = max(peakPss, endSnap.pssMb)
            peakNative = max(peakNative, endSnap.nativeHeapMb)
            result to PeakMemoryReport(
                baselineRssMb = baseline.rssMb,
                peakRssMb = peakRss,
                vmHwmMb = peakHwm,
                peakPssMb = peakPss,
                peakNativeHeapMb = peakNative,
            )
        } finally {
            running.set(false)
            sampler.interrupt()
            try {
                sampler.join(200)
            } catch (_: InterruptedException) {
            }
        }
    }

    private data class ProcStatusKb(val rssKb: Long, val hwmKb: Long)

    private fun readProcStatusKb(): ProcStatusKb {
        return try {
            val lines = File("/proc/self/status").readLines()
            var rss = 0L
            var hwm = 0L
            for (line in lines) {
                when {
                    line.startsWith("VmRSS:") -> rss = parseKbValue(line)
                    line.startsWith("VmHWM:") -> hwm = parseKbValue(line)
                }
            }
            ProcStatusKb(rss, hwm)
        } catch (_: Throwable) {
            ProcStatusKb(0L, 0L)
        }
    }

    private fun parseKbValue(line: String): Long {
        val digits = line.substringAfter(":").trim().split(Regex("\\s+")).firstOrNull()
        return digits?.toLongOrNull() ?: 0L
    }
}
