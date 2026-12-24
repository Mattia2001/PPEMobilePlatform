package it.polito.ppemobile.domain

import android.os.SystemClock
import it.polito.ppemobile.models.FrameTimingTrace
import it.polito.ppemobile.models.TimingMark

/** Thread-safe because CameraX, LiteRT, HTTP and UI callbacks run on different threads. */
class FrameTimingRecorder(
    private val sensorTimestampNs: Long?,
    private val analyzerArrivalElapsedNs: Long?,
    admittedElapsedNs: Long
) {
    private val marks = linkedMapOf(TimingMark.ADMITTED to admittedElapsedNs)

    @Synchronized fun mark(event: TimingMark, nowNs: Long = SystemClock.elapsedRealtimeNanos()) {
        marks.putIfAbsent(event, nowNs)
    }

    @Synchronized fun finish(nowNs: Long = SystemClock.elapsedRealtimeNanos()): FrameTimingTrace {
        marks.putIfAbsent(TimingMark.TERMINAL, nowNs)
        return FrameTimingTrace(sensorTimestampNs, analyzerArrivalElapsedNs, marks.toMap())
    }
}
