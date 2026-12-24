package it.polito.ppemobile.domain

import it.polito.ppemobile.models.BoundingBox
import it.polito.ppemobile.models.DetectionResult
import it.polito.ppemobile.models.FrameEdgeContact
import it.polito.ppemobile.models.ModelInputGeometry
import it.polito.ppemobile.models.PersonQualityFeatures
import it.polito.ppemobile.models.PostNmsDetection
import it.polito.ppemobile.models.PpeClassQuality
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Deterministic, segment-independent geometry and association for quality features. */
object QualityFeatureExtractor {
    val ppeClasses = listOf("helmet", "safety_vest", "gloves", "safety_boots")
    private const val EDGE_TOLERANCE = 0.01f
    private const val MIN_PPE_OVERLAP = 0.5f

    fun squareGeometry(frameWidth: Int, frameHeight: Int, inputSize: Int, method: String): ModelInputGeometry {
        require(frameWidth > 0 && frameHeight > 0 && inputSize > 0)
        val scale = min(inputSize / frameWidth.toFloat(), inputSize / frameHeight.toFloat())
        val scaledWidth = (frameWidth * scale).roundToInt().coerceIn(1, inputSize)
        val scaledHeight = (frameHeight * scale).roundToInt().coerceIn(1, inputSize)
        return ModelInputGeometry(inputSize, inputSize,
            scaledWidth / frameWidth.toFloat(), scaledHeight / frameHeight.toFloat(),
            (inputSize - scaledWidth) / 2f, (inputSize - scaledHeight) / 2f, method)
    }

    fun modelBox(box: BoundingBox, frameWidth: Int, frameHeight: Int,
        geometry: ModelInputGeometry): BoundingBox = BoundingBox(
        x = geometry.paddingX + box.x * frameWidth * geometry.scaleX,
        y = geometry.paddingY + box.y * frameHeight * geometry.scaleY,
        width = box.width * frameWidth * geometry.scaleX,
        height = box.height * frameHeight * geometry.scaleY
    )

    fun attach(result: DetectionResult): DetectionResult {
        val raw = result.postNmsDetections ?: return result
        val width = result.frameWidth ?: return result
        val height = result.frameHeight ?: return result
        if (!result.postNmsComplete || width <= 0 || height <= 0) return result
        val people = raw.filter { it.className == "person" }
        val ppeByPerson = people.associate { it.detectionId to mutableListOf<PostNmsDetection>() }
        raw.filter { it.className in ppeClasses }.forEach { ppe ->
            val owner = ownerFor(ppe.boxNormalized, people)
            if (owner != null) ppeByPerson.getValue(owner.detectionId).add(ppe)
        }
        val features = people.map { person ->
            val personBox = person.boxNormalized
            val valid = validBox(personBox)
            val area = if (valid) personBox.width * personBox.height else null
            val ratio = if (valid && personBox.height > 0f)
                (personBox.width * width) / (personBox.height * height) else null
            val ppeByClass = ppeClasses.associateWith { className ->
                val detections = ppeByPerson.getValue(person.detectionId).filter { it.className == className }
                val areas = detections.map { it.boxModelPixels.width * it.boxModelPixels.height }
                    .filter { it.isFinite() && it >= 0f }.sorted()
                val ratios = detections.mapNotNull { detection ->
                    if (area != null && area > 0f && validBox(detection.boxNormalized))
                        detection.boxNormalized.width * detection.boxNormalized.height / area else null
                }
                PpeClassQuality(detections.size, detections.maxOfOrNull { it.confidence },
                    areas.firstOrNull(), median(areas), ratios.minOrNull())
            }
            PersonQualityFeatures(
                personId = person.detectionId,
                personAreaFraction = area,
                personAspectRatioPixels = ratio,
                personTouchesFrameEdge = if (valid) FrameEdgeContact(
                    personBox.x <= EDGE_TOLERANCE,
                    personBox.y <= EDGE_TOLERANCE,
                    personBox.x + personBox.width >= 1f - EDGE_TOLERANCE,
                    personBox.y + personBox.height >= 1f - EDGE_TOLERANCE
                ) else null,
                ppeByClass = ppeByClass
            )
        }
        return result.copy(personQuality = features)
    }

    private fun validBox(box: BoundingBox): Boolean = listOf(box.x, box.y, box.width, box.height)
        .all { it.isFinite() } && box.x >= 0f && box.y >= 0f && box.width > 0f && box.height > 0f &&
        box.x + box.width <= 1.001f && box.y + box.height <= 1.001f

    private fun median(sorted: List<Float>): Float? = when {
        sorted.isEmpty() -> null
        sorted.size % 2 == 1 -> sorted[sorted.size / 2]
        else -> (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2f
    }

    private fun ownerFor(ppe: BoundingBox, people: List<PostNmsDetection>): PostNmsDetection? {
        val cx = ppe.x + ppe.width / 2f
        val cy = ppe.y + ppe.height / 2f
        val containing = people.filter { person ->
            val box = person.boxNormalized
            cx in box.x..(box.x + box.width) && cy in box.y..(box.y + box.height)
        }
        if (containing.isNotEmpty()) return containing.minBy {
            it.boxNormalized.width * it.boxNormalized.height
        }
        val fallback = people.maxByOrNull { intersectionOverPpe(ppe, it.boxNormalized) }
        return fallback?.takeIf { intersectionOverPpe(ppe, it.boxNormalized) >= MIN_PPE_OVERLAP }
    }

    private fun intersectionOverPpe(ppe: BoundingBox, person: BoundingBox): Float {
        val intersectionWidth = (min(ppe.x + ppe.width, person.x + person.width) - max(ppe.x, person.x))
            .coerceAtLeast(0f)
        val intersectionHeight = (min(ppe.y + ppe.height, person.y + person.height) - max(ppe.y, person.y))
            .coerceAtLeast(0f)
        val ppeArea = ppe.width * ppe.height
        return if (ppeArea > 0f) intersectionWidth * intersectionHeight / ppeArea else 0f
    }
}
