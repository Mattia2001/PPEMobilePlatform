package it.polito.ppemobile.inference

import it.polito.ppemobile.models.BoundingBox
import it.polito.ppemobile.models.DetectionResult
import it.polito.ppemobile.models.PostNmsDetection
import it.polito.ppemobile.models.enums.ProcessingSegment
import kotlin.math.min

/** Causal 1 Hz scheduler for the frozen 21-feature policy.
 * Call [tick] before routing the current camera frame. Only a result published
 * before that call may enter the observation; never inspect the current frame's
 * eventual detections. All methods are serialized by the controller monitor.
 */
class AdaptiveRoutingController(private val policy: RecurrentRoutingPolicy) {
    data class Route(val remote: Boolean, val probability: Double?, val switched: Boolean)
    private data class Source(
        val admittedNs: Long, val publishedNs: Long,
        val segment: ProcessingSegment, val detections: List<PostNmsDetection>
    )

    private var source: Source? = null
    private var lastDecisionNs: Long? = null
    private var previousDecisionNs: Long? = null
    private var remoteMode = false
    private var awaitingRemote = false
    private var pendingRemote = false
    var lastProbability: Double? = null
        private set
    var lastDecisionObservation: DoubleArray? = null
        private set
    var lastDecisionElapsedNs: Long? = null
        private set

    @Synchronized fun reset() {
        policy.reset()
        source = null
        lastDecisionNs = null
        previousDecisionNs = null
        remoteMode = false
        awaitingRemote = false
        pendingRemote = false
        lastProbability = null
        lastDecisionObservation = null
        lastDecisionElapsedNs = null
    }

    @Synchronized fun tick(nowNs: Long): Route {
        val previous = lastDecisionNs
        if (previous == null) {
            lastDecisionNs = nowNs // forced first LOCAL interval
            return Route(false, null, false)
        }
        if (nowNs - previous < 1_000_000_000L) return Route(remoteMode, null, false)
        val observation = observation(nowNs)
        val decision = policy.decide(observation)
        lastDecisionObservation = observation.copyOf()
        lastDecisionElapsedNs = nowNs
        previousDecisionNs = nowNs
        lastDecisionNs = nowNs
        lastProbability = decision.remoteProbability
        val switched = decision.remote != remoteMode
        remoteMode = decision.remote
        if (switched) awaitingRemote = remoteMode
        return Route(remoteMode, decision.remoteProbability, switched)
    }

    @Synchronized fun shouldUseLocalSupport(): Boolean = remoteMode && awaitingRemote
    @Synchronized fun isRemoteMode(): Boolean = remoteMode
    @Synchronized fun remoteStarted() { pendingRemote = true }
    @Synchronized fun remoteFinished() { pendingRemote = false }
    @Synchronized fun canPublish(admittedNs: Long, segment: ProcessingSegment): Boolean {
        if (admittedNs <= (source?.admittedNs ?: -1L)) return false
        if (segment == ProcessingSegment.REMOTE && !remoteMode) return false
        if (segment == ProcessingSegment.LOCAL && remoteMode && !awaitingRemote) return false
        return true
    }

    /** False means stale or incompatible with the currently visible route. */
    @Synchronized fun publish(admittedNs: Long, publishedNs: Long,
                              segment: ProcessingSegment, result: DetectionResult): Boolean {
        if (!canPublish(admittedNs, segment)) return false
        val detections = result.postNmsDetections ?: return false
        source = Source(admittedNs, publishedNs, segment, detections)
        if (segment == ProcessingSegment.REMOTE) awaitingRemote = false
        return true
    }

    /** Update only remote visible boxes after a causal LK camera tick. */
    @Synchronized fun updateRemoteBoxes(boxes: List<PostNmsDetection>) {
        val old = source ?: return
        if (old.segment == ProcessingSegment.REMOTE && boxes.size == old.detections.size)
            source = old.copy(detections = boxes)
    }

    @Synchronized fun observation(nowNs: Long): DoubleArray {
        val old = source
        val values = DoubleArray(21)
        values[0] = if (old != null) 1.0 else 0.0
        values[1] = if (remoteMode) 1.0 else 0.0
        values[2] = if (pendingRemote) 1.0 else 0.0
        values[3] = previousDecisionNs?.let { min((nowNs-it)/1e9, 10.0) } ?: 0.0
        if (old == null) return values
        values[4] = min((nowNs-old.admittedNs)/1e9, 30.0)
        values[5] = min((nowNs-old.publishedNs)/1e9, 30.0)
        values[6] = if (old.segment == ProcessingSegment.REMOTE) 1.0 else 0.0
        val people = old.detections.filter { it.className == "person" }
        values[7] = min(people.size, 3) / 3.0
        val person = people.maxByOrNull { area(it.boxNormalized) }
        values[8] = person?.let { area(it.boxNormalized) } ?: 0.0
        for ((classIndex, name) in listOf("helmet", "safety_vest", "gloves").withIndex()) {
            val matched = old.detections.filter { it.className == name && person != null &&
                overlaps(it.boxNormalized, person.boxNormalized) }
            val start = 9 + classIndex * 4
            values[start] = min(matched.size, 2) / 2.0
            values[start + 1] = matched.maxOfOrNull { it.confidence.toDouble() } ?: 0.0
            values[start + 2] = matched.minOfOrNull { area(it.boxNormalized) } ?: 0.0
            values[start + 3] = if (matched.isEmpty()) 0.0 else 1.0
        }
        return values
    }

    private fun area(b: BoundingBox): Double = (b.width * b.height).toDouble()
    private fun overlaps(a: BoundingBox, b: BoundingBox): Boolean =
        min(a.x+a.width, b.x+b.width) > maxOf(a.x, b.x) &&
            min(a.y+a.height, b.y+b.height) > maxOf(a.y, b.y)
}
