package it.polito.ppemobile.domain

import it.polito.ppemobile.models.BoundingBox
import it.polito.ppemobile.models.DecisionContext
import it.polito.ppemobile.models.DetectionResult
import it.polito.ppemobile.models.FrameOutcome
import it.polito.ppemobile.models.PersonQualityFeatures
import it.polito.ppemobile.models.PpeTemporalQuality
import it.polito.ppemobile.models.enums.ProcessingSegment
import java.util.ArrayDeque
import kotlin.math.max
import kotlin.math.min

/** Acquisition-local quality history. All observations are committed at publication time. */
class QualityStateTracker {
    private data class Observation(val publishedNs: Long, val confidence: Map<String, Float?>)
    private data class Track(
        val id: String,
        val firstNs: Long,
        var lastNs: Long,
        var box: BoundingBox,
        val observations: ArrayDeque<Observation> = ArrayDeque(),
        val lastSeenNs: MutableMap<String, Long> = mutableMapOf()
    )
    private data class Published(
        val frameId: String,
        val segment: ProcessingSegment,
        val admittedNs: Long,
        val publishedNs: Long,
        val persons: List<PersonQualityFeatures>?,
        val complete: Boolean
    )

    private val tracks = linkedMapOf<String, Track>()
    private var nextTrack = 0
    private var latest: Published? = null
    private var lastTerminalOutcome: FrameOutcome? = null

    @Synchronized fun reset() {
        tracks.clear()
        nextTrack = 0
        latest = null
        lastTerminalOutcome = null
    }

    @Synchronized fun snapshot(nowNs: Long): DecisionContext {
        val source = latest
        val ageMs = source?.let { (nowNs - it.publishedNs) / 1_000_000.0 }
        val admissionAgeMs = source?.let { (nowNs - it.admittedNs) / 1_000_000.0 }
        val reason = when {
            source == null && lastTerminalOutcome != null -> "PREVIOUS_RESULT_FAILED"
            source == null -> "NO_PREVIOUS_RESULT"
            !source.complete -> "RAW_DETECTIONS_UNAVAILABLE"
            ageMs == null || ageMs < 0.0 || ageMs > FRESHNESS_LIMIT_MS -> "STALE"
            else -> null
        }
        return DecisionContext(
            decisionElapsedNs = nowNs,
            sourceFrameId = source?.frameId,
            sourceResultPublishedElapsedNs = source?.publishedNs,
            sourceAgeMs = ageMs,
            sourceProcessingSegment = source?.segment?.name,
            observationAvailable = reason == null,
            observationMissingReason = reason,
            lastTerminalOutcome = lastTerminalOutcome?.name,
            freshnessLimitMs = FRESHNESS_LIMIT_MS,
            stateFeatureVersion = FEATURE_VERSION,
            sourcePersonCount = if (reason == null) source?.persons?.size else null,
            sourcePersons = if (reason == null) source?.persons else null,
            sourceAdmittedElapsedNs = source?.admittedNs,
            sourceAdmissionAgeMs = admissionAgeMs
        )
    }

    @Synchronized fun noteFailure(outcome: FrameOutcome) {
        require(outcome != FrameOutcome.SUCCESS)
        lastTerminalOutcome = outcome
    }

    @Synchronized fun publish(frameId: String, segment: ProcessingSegment, admittedNs: Long,
        publishedNs: Long,
        result: DetectionResult): DetectionResult {
        require(admittedNs <= publishedNs) { "Source admission must precede publication" }
        val extracted = QualityFeatureExtractor.attach(result)
        val raw = extracted.postNmsDetections
        val people = extracted.personQuality
        if (!extracted.postNmsComplete || raw == null || people == null) {
            latest = Published(frameId, segment, admittedNs, publishedNs, null, false)
            lastTerminalOutcome = FrameOutcome.SUCCESS
            return extracted
        }
        val personBoxes = raw.filter { it.className == "person" }
            .associate { it.detectionId to it.boxNormalized }
        tracks.entries.removeAll { (_, track) ->
            publishedNs - track.lastNs > TRACK_GAP_NS || publishedNs < track.lastNs
        }
        val usedTracks = mutableSetOf<String>()
        val enrichedPeople = people.map { person ->
            val box = personBoxes[person.personId] ?: return@map person
            val ranked = tracks.values.filter { it.id !in usedTracks }
                .map { it to iou(box, it.box) }.sortedByDescending { it.second }
            val best = ranked.firstOrNull()?.takeIf { it.second >= MIN_MATCH_IOU }
            val ambiguous = best != null && ranked.getOrNull(1)?.let {
                it.second >= MIN_MATCH_IOU && best.second - it.second < AMBIGUITY_IOU_MARGIN
            } == true
            val previous = if (ambiguous) null else best?.first
            val gapMs = previous?.let { (publishedNs - it.lastNs) / 1_000_000.0 }
            val track = previous ?: Track("track_${nextTrack++}", publishedNs, publishedNs, box)
                .also { tracks[it.id] = it }
            usedTracks += track.id
            track.box = box
            track.lastNs = publishedNs
            val confidence = QualityFeatureExtractor.ppeClasses.associateWith { className ->
                person.ppeByClass[className]?.maxConfidence
            }
            track.observations.addLast(Observation(publishedNs, confidence))
            confidence.forEach { (className, score) ->
                if (score != null) track.lastSeenNs[className] = publishedNs
            }
            while (track.observations.isNotEmpty() &&
                publishedNs - track.observations.first.publishedNs > WINDOW_NS) {
                track.observations.removeFirst()
            }
            person.copy(
                trackId = track.id,
                trackStatus = when {
                    ambiguous -> "RESET_AMBIGUOUS"
                    previous == null -> "NEW"
                    else -> "MATCHED"
                },
                trackMatchIou = if (previous != null) best?.second else null,
                trackAgeMs = (publishedNs - track.firstNs) / 1_000_000.0,
                trackGapMs = gapMs,
                temporalByClass = QualityFeatureExtractor.ppeClasses.associateWith { className ->
                    temporal(track, className, publishedNs)
                }
            )
        }
        latest = Published(frameId, segment, admittedNs, publishedNs, enrichedPeople, true)
        lastTerminalOutcome = FrameOutcome.SUCCESS
        return extracted.copy(personQuality = enrichedPeople)
    }

    private fun temporal(track: Track, className: String, nowNs: Long): PpeTemporalQuality {
        val observations = track.observations.toList()
        val scores = observations.mapNotNull { it.confidence[className]?.toDouble() }
        val variance = if (scores.size >= 2) {
            val mean = scores.average()
            scores.sumOf { (it - mean) * (it - mean) } / (scores.size - 1)
        } else null
        val presence = if (observations.isNotEmpty()) scores.size.toDouble() / observations.size else null
        val disappearances = observations.zipWithNext().count { (a, b) ->
            a.confidence[className] != null && b.confidence[className] == null
        }
        return PpeTemporalQuality(scores.size, observations.size, variance, presence,
            disappearances, track.lastSeenNs[className]?.let { (nowNs - it) / 1_000_000.0 })
    }

    private fun iou(a: BoundingBox, b: BoundingBox): Float {
        val left = max(a.x, b.x)
        val top = max(a.y, b.y)
        val right = min(a.x + a.width, b.x + b.width)
        val bottom = min(a.y + a.height, b.y + b.height)
        val intersection = (right - left).coerceAtLeast(0f) * (bottom - top).coerceAtLeast(0f)
        val union = a.width * a.height + b.width * b.height - intersection
        return if (union > 0f) intersection / union else 0f
    }

    companion object {
        const val FEATURE_VERSION = 2
        const val FRESHNESS_LIMIT_MS = 1_000L
        const val WINDOW_MS = 1_000L
        private const val WINDOW_NS = WINDOW_MS * 1_000_000L
        private const val TRACK_GAP_NS = 1_500_000_000L
        private const val MIN_MATCH_IOU = 0.3f
        private const val AMBIGUITY_IOU_MARGIN = 0.05f
    }
}
