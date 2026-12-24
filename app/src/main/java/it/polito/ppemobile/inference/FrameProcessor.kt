package it.polito.ppemobile.inference

import android.content.Context
import androidx.camera.core.ImageProxy
import android.os.SystemClock
import it.polito.ppemobile.domain.FrameTimingRecorder
import it.polito.ppemobile.domain.QualityFeatureExtractor
import it.polito.ppemobile.models.BoundingBox
import it.polito.ppemobile.models.DetectionResult
import it.polito.ppemobile.models.InferenceDiagnostics
import it.polito.ppemobile.models.PPEDetection
import it.polito.ppemobile.models.PersonDetection
import it.polito.ppemobile.models.PostNmsDetection
import it.polito.ppemobile.models.TimingMark
import it.polito.ppemobile.models.enums.CVModel
import it.polito.ppemobile.models.enums.LocalAcceleration
import it.polito.ppemobile.models.enums.LocalQuantization
import it.polito.ppemobile.models.enums.PPEType
import java.io.Closeable
import kotlin.math.max
import kotlin.math.min

/** Adapts flat YOLO detections to the application's person-centric PPE domain model. */
class FrameProcessor(context: Context) : Closeable {

    private val applicationContext = context.applicationContext
    private val detectorLock = Any()
    private val detectors = mutableMapOf<Triple<CVModel, LocalAcceleration, LocalQuantization>, YoloDetector>()
    @Volatile private var acceleration = LocalAcceleration.CPU
    @Volatile private var quantization = LocalQuantization.FP32

    @Volatile
    private var activeModel: CVModel = CVModel.YOLO26N_V2

    fun selectModel(
        model: CVModel,
        acceleration: LocalAcceleration = this.acceleration,
        quantization: LocalQuantization = this.quantization
    ) = synchronized(detectorLock) {
        val definition = LocalModelCatalog.require(model)
        require(quantization != LocalQuantization.FP16_GPU ||
            (acceleration == LocalAcceleration.GPU && definition.precisionLabel == "FP32")) {
            "FP16 GPU requires an FP32 model and explicit GPU acceleration."
        }
        if (quantization == LocalQuantization.W8A32_DYNAMIC) {
            require(if (acceleration == LocalAcceleration.CPU)
                LocalModelCatalog.isW8a32PerChannel(model)
                else LocalModelCatalog.isW8a32PerTensor(model)) {
                "W8A32 artifact does not match the selected accelerator."
            }
        } else {
            require(!LocalModelCatalog.isW8a32PerChannel(model) &&
                !LocalModelCatalog.isW8a32PerTensor(model)) {
                "A W8A32 artifact requires W8A32 quantization."
            }
        }
        if (model != activeModel || acceleration != this.acceleration || quantization != this.quantization) {
            detectors.values.forEach { it.close() }
            detectors.clear()
        }
        this.acceleration = acceleration
        this.quantization = quantization
        activeModel = model
    }

    fun warmUp(model: CVModel = activeModel) {
        LocalModelCatalog.require(model)
        detectorFor(model).warmUp()
    }

    fun executionInfo(model: CVModel = activeModel) = detectorFor(model).executionInfo

    fun processFrame(
        imageProxy: ImageProxy,
        selectedPPEs: Set<PPEType> = SUPPORTED_PPE_TYPES,
        timing: FrameTimingRecorder? = null
    ): DetectionResult {
        val selectedModel = activeModel
        val modelDefinition = LocalModelCatalog.require(selectedModel)
        val detector = detectorFor(selectedModel)
        timing?.mark(TimingMark.LOCAL_DISPATCH_START)
        val modelResult = detector.detect(imageProxy, timing)
        val geometry = QualityFeatureExtractor.squareGeometry(modelResult.frameWidth,
            modelResult.frameHeight, modelDefinition.inputSize, "LOCAL_EXACT")
        val allPeople = modelResult.detections.filter { it.classId == PERSON_CLASS_ID }
            .sortedByDescending { it.confidence }
        val rawDetections = modelResult.detections.mapIndexed { index, detection ->
            val personIndex = if (detection.classId == PERSON_CLASS_ID)
                allPeople.indexOf(detection) else findOwner(detection.box, allPeople)
            val box = detection.box.toBoundingBox()
            PostNmsDetection(
                detectionId = if (detection.classId == PERSON_CLASS_ID) "person_$personIndex" else "det_$index",
                className = modelDefinition.classNames[detection.classId],
                confidence = detection.confidence,
                boxNormalized = box,
                boxModelPixels = QualityFeatureExtractor.modelBox(box,
                    modelResult.frameWidth, modelResult.frameHeight, geometry),
                associatedPersonId = personIndex.takeIf { it >= 0 }?.let { "person_$it" }
            )
        }
        val visibleDetections = modelResult.detections.filter { detection ->
            detection.classId == PERSON_CLASS_ID ||
                modelDefinition.ppeTypesByClassId[detection.classId]?.let { it in selectedPPEs } == true
        }
        val people = visibleDetections
            .filter { it.classId == PERSON_CLASS_ID }
            .sortedByDescending { it.confidence }
        val ppeDetections = visibleDetections
            .filter { it.classId != PERSON_CLASS_ID }
            .mapNotNull { detection ->
                val ppeType = modelDefinition.ppeTypesByClassId[detection.classId]
                    ?: return@mapNotNull null
                if (ppeType !in selectedPPEs) return@mapNotNull null
                detection to ppeType
            }

        val assignedPpe = Array(people.size) { mutableListOf<PPEDetection>() }
        ppeDetections.forEach { (detection, ppeType) ->
            val ownerIndex = findOwner(detection.box, people)
            if (ownerIndex >= 0) {
                assignedPpe[ownerIndex] += PPEDetection(
                    ppeType = ppeType,
                    boundingBox = detection.box.toBoundingBox(),
                    confidence = detection.confidence
                )
            }
        }

        val personDetections = people.mapIndexed { index, person ->
            PersonDetection(
                personId = "person_$index",
                personBox = person.box.toBoundingBox(),
                ppeDetections = assignedPpe[index].sortedByDescending { it.confidence },
                globalConfidence = person.confidence
            )
        }

        timing?.mark(TimingMark.LOCAL_ASSOCIATION_END, SystemClock.elapsedRealtimeNanos())
        return DetectionResult(
            localExecution = detector.executionInfo,
            persons = personDetections,
            frameWidth = modelResult.frameWidth,
            frameHeight = modelResult.frameHeight,
            inferenceDiagnostics = InferenceDiagnostics(
                maxConfidenceByClass = visibleDetections.groupBy { detection ->
                    modelDefinition.classNames[detection.classId]
                }.mapValues { (_, detections) -> detections.maxOf { it.confidence } },
                candidatesAboveThreshold = modelResult.candidatesAboveThreshold,
                detectionsAfterNms = visibleDetections.size,
                maxRawScoreByClass = modelDefinition.classNames.mapIndexed { index, className ->
                    className to modelResult.maxConfidenceByClass[index]
                }.toMap(),
                confidenceThreshold = modelResult.confidenceThreshold,
                iouThreshold = modelResult.iouThreshold,
                maxDetections = modelResult.maxDetections,
                outputLimitReached = modelResult.postNmsUncappedCount > modelResult.maxDetections,
                postNmsUncappedCount = modelResult.postNmsUncappedCount
            ),
            postNmsDetections = rawDetections,
            postNmsComplete = modelResult.postNmsUncappedCount <= modelResult.maxDetections,
            modelInputGeometry = geometry
        )
    }

    override fun close() = synchronized(detectorLock) {
        detectors.values.forEach { it.close() }
        detectors.clear()
    }

    private fun detectorFor(model: CVModel): YoloDetector = synchronized(detectorLock) {
        detectors.getOrPut(Triple(model, acceleration, quantization)) {
            YoloDetector(
                context = applicationContext,
                modelDefinition = LocalModelCatalog.require(model),
                acceleration = acceleration,
                quantization = quantization
            )
        }
    }

    private fun findOwner(ppeBox: ModelBox, people: List<ModelDetection>): Int {
        val containingPeople = people.indices.filter { index ->
            val personBox = people[index].box
            ppeBox.centerX in personBox.x1..personBox.x2 &&
                ppeBox.centerY in personBox.y1..personBox.y2
        }
        if (containingPeople.isNotEmpty()) {
            return containingPeople.minBy { people[it].box.area }
        }

        val fallback = people.indices
            .map { index -> index to intersectionOverPpe(ppeBox, people[index].box) }
            .maxByOrNull { it.second }
        return if (fallback != null && fallback.second >= MIN_PPE_OVERLAP) fallback.first else -1
    }

    private fun intersectionOverPpe(ppe: ModelBox, person: ModelBox): Float {
        val intersectionWidth = (min(ppe.x2, person.x2) - max(ppe.x1, person.x1)).coerceAtLeast(0f)
        val intersectionHeight = (min(ppe.y2, person.y2) - max(ppe.y1, person.y1)).coerceAtLeast(0f)
        return if (ppe.area > 0f) (intersectionWidth * intersectionHeight) / ppe.area else 0f
    }

    private fun ModelBox.toBoundingBox() = BoundingBox(
        x = x1,
        y = y1,
        width = width,
        height = height
    )

    private companion object {
        const val PERSON_CLASS_ID = 0
        const val MIN_PPE_OVERLAP = 0.5f
        val SUPPORTED_PPE_TYPES = setOf(
            PPEType.HELMET,
            PPEType.SAFETY_VEST,
            PPEType.GLOVES,
            PPEType.SHOES,
            PPEType.BOOTS
        )
    }
}
