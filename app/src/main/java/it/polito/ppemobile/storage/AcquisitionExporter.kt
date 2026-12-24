package it.polito.ppemobile.storage

import android.content.Context
import it.polito.ppemobile.models.Acquisition
import it.polito.ppemobile.models.DecisionContext
import it.polito.ppemobile.models.PersonQualityFeatures
import it.polito.ppemobile.models.BatterySample
import it.polito.ppemobile.models.FrameResult
import it.polito.ppemobile.models.FrameOutcome
import it.polito.ppemobile.models.FrameTimingTrace
import it.polito.ppemobile.models.TimingMark
import it.polito.ppemobile.inference.LocalModelCatalog
import it.polito.ppemobile.models.enums.OffloadingStrategy
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.AtomicMoveNotSupportedException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal const val ACQUISITION_SCHEMA_VERSION = 12

class AcquisitionExporter(
    private val context: Context
) {
    fun exportAcquisition(
        acquisition: Acquisition,
        frames: List<FrameResult>,
        batterySamplesFile: File? = null,
        journalFramesFile: File? = null,
        journalRoutingFile: File? = null,
        journalImagesDir: File? = null
    ): File {
        val exportDir = File(
            context.filesDir,
            "exports/${acquisition.acquisitionId}"
        )

        if (!exportDir.exists()) {
            exportDir.mkdirs()
        }

        File(exportDir, "metadata.json").writeText(
            buildMetadataJson(acquisition).toString(4)
        )

        File(exportDir, "summary.json").writeText(
            buildSummaryJson(acquisition).toString(4)
        )

        val framesExport = File(exportDir, "frames.jsonl")
        if (journalFramesFile?.isFile == true) {
            journalFramesFile.copyTo(framesExport, overwrite = true)
        } else {
            framesExport.bufferedWriter(Charsets.UTF_8).use { writer ->
                frames.forEach { frame ->
                    writer.append(buildFrameJson(frame).toString()).append('\n')
                }
            }
        }
        val batteryExport = File(exportDir, "battery_samples.jsonl")
        if (batterySamplesFile?.isFile == true) {
            batterySamplesFile.copyTo(batteryExport, overwrite = true)
        } else {
            batteryExport.writeText("")
        }

        val routingExport = File(exportDir, "routing_decisions.jsonl")
        if (journalRoutingFile?.isFile == true) journalRoutingFile.copyTo(routingExport, overwrite = true)
        else routingExport.writeText("")
        journalImagesDir?.takeIf { it.isDirectory }?.let { source ->
            check(source.copyRecursively(File(exportDir, "images"), overwrite = true)) {
                "Could not export decision images"
            }
        }

        return zipDirectory(exportDir)
    }

    internal fun buildMetadataJson(acquisition: Acquisition): JSONObject {
        return JSONObject().apply {
            put("acquisitionId", acquisition.acquisitionId)
            put("startTime", acquisition.startTime)
            put("finishTime", acquisition.finishTime)
            put("sessionStartElapsedNs", acquisition.sessionStartElapsedNs ?: JSONObject.NULL)
            put("sessionStopElapsedNs", acquisition.sessionStopElapsedNs ?: JSONObject.NULL)
            put("sessionDurationElapsedMs", if (acquisition.sessionStartElapsedNs != null && acquisition.sessionStopElapsedNs != null)
                (acquisition.sessionStopElapsedNs - acquisition.sessionStartElapsedNs) / 1_000_000.0 else JSONObject.NULL)
            put("stopReason", acquisition.stopReason ?: JSONObject.NULL)
            put("deviceName", acquisition.deviceName)
            put("schemaVersion", ACQUISITION_SCHEMA_VERSION)
            put("telemetryRevision", 8)
            put("decisionImageDefinition", "Schema 12: routing_decisions.jsonl records every actual policy decision (~1 Hz), including when no backend attempt is admitted. imageReference points to a clean JPEG of that same analyzer callback, or null if capture failed. visibleDetections are the last published overlay sampled at the callback, before the new route is applied; they are not model predictions for the sampled image. visibleLkApplied is false when tracking is disabled or the source image expired from the LK ring and raw boxes were shown. Use this image/overlay pair for displayed-quality annotations, respecting source age. frames.jsonl imageReference is populated only for an admitted attempt from the same sampled callback; other attempts retain null.")
            put("recoveryState", "COMPLETE")
            put("recordScope", "one terminal record per admitted processing attempt; analyzer callback skips are aggregate only; CameraX internal drops and sensor exposures are unobserved")
            put("callbackCounterDefinition", "analyzerCallbacks counts CameraX analyzer deliveries while the session is active; rateLimitedCallbacks counts app FPS rejects; remoteInFlightCallbacks counts rejects with a remote request active; otherPreAdmissionCallbacks counts other delivered callbacks rejected before admission. CameraX internal drops are unknown.")
            put("outcomeDefinition", "SUCCESS; ERROR; TIMEOUT (socket timeout); CANCELLED (session stopped before acceptance)")
            put("timingDefinition", "inferenceTime retains the legacy successful app-pipeline duration (LOCAL frameProcessor; REMOTE encode, HTTP and result handling); displayTime is UI result publication, not physical presentation; attemptDurationMs ends at terminal outcome")
            put("timingTraceDefinition", "Android elapsedRealtimeNanos milestones are comparable within a device boot; raw CameraX sensorTimestampNs has an unverified timebase and must not be subtracted from them. Null means stage was not observed. Server wall timestamps are not synchronized to the phone.")
            put("preprocessingDefinition", "Schema 6 draws CameraX bitmap orientation and letterbox directly into the model-size bitmap. localGeometryTransform spans bitmap ready through fused draw; localRotation is orientation setup, and localLetterbox includes the combined rotate/resize rasterization. Compare geometry totals, not those substage names individually, with schema 5.")
            put("gpuPrecisionDefinition", "For FP32 and FP16_GPU, the FP32 LiteRT artifact is shared but CompiledModel GPU precision is explicitly configured to FP32 or FP16. gpuPrecisionConfigured is null after CPU fallback or when GPU is not active; individual GPU operator precision is not independently observable.")
            put("averageFpsDefinition", "successfulFrames / full session duration in seconds")
            put("sessionTimingDefinition", "Countdown and local model warm-up end before sessionStartElapsedNs. The configured duration uses Android elapsedRealtimeNanos; automatic Stop may run slightly after the deadline, but no new frame is admitted after it. MANUAL means the operator stopped early; DURATION_REACHED means the configured duration elapsed. Camera preview can run outside the recorded session.")
            put("payloadTotalsDefinition", "encoded JPEG and response body bytes for successful requests only; excludes failed requests, protocol/VPN overhead and retransmissions")
            put("discardedFramesDefinition", "legacy out-of-order counter; use failedFrames and cancelledFrames for unsuccessful attempts")
            put("cameraXInternalDropsDefinition", "not observable with STRATEGY_KEEP_ONLY_LATEST; null is not zero")
            put("cpuUsageDefinition", "process CPU time / elapsed time / available logical cores; percent")
            put("ramUsageDefinition", "Java heap used; MiB")
            put("uplinkThroughputDefinition", "app UID transmitted bytes delta / sample interval; kbit/s across interfaces")
            put("downlinkThroughputDefinition", "app UID received bytes delta / sample interval; kbit/s across interfaces")
            put("networkRttDefinition", "unmeasured; remoteInference.roundTripMs includes server processing")
            put("average5GSignalDefinition", "unavailable until cellular RAT and signal units are identified")
            put("batteryTelemetryDefinition", "Schema 7: batteryCurrentNowMicroAmps and batteryCurrentAverageMicroAmps are signed battery currents (negative while discharging); batteryChargeCounterMicroAmpHours is remaining charge; batteryVoltageMilliVolts comes from ACTION_BATTERY_CHANGED; batteryStatus and batteryPlugged are Android BatteryManager constants. Null means unavailable. Samples recur across frames at about 1 Hz, so deduplicate by sampleElapsedRealtimeMs. Values describe the whole device, not the app or a frame; plugged samples must not be treated as battery discharge energy. Battery voltage may update less frequently than the sampler.")
            put("batterySampleStreamDefinition", "Schema 8: battery_samples.jsonl is the primary, app-private battery sample stream, independent of admitted frames. Sampling starts before local model warm-up, continues approximately every second during the acquisition, and takes a final sample at Stop. A recovered partial export contains only durably journaled samples; its end time and full-session energy remain unknown. Frame metricsSnapshot retains the latest UI sample and must not be combined with this stream as independent readings. Do not infer battery energy while plugged or from the unsupported energy counter.")

            put("configuration", JSONObject().apply {
                put("offloadingStrategy", acquisition.configuration.offloadingStrategy.name)
                val local = acquisition.configuration.offloadingStrategy != OffloadingStrategy.ALWAYS_OFFLOAD
                put("executionTarget", when (acquisition.configuration.offloadingStrategy) {
                    OffloadingStrategy.ALWAYS_LOCAL -> "LOCAL"
                    OffloadingStrategy.ALWAYS_OFFLOAD -> "REMOTE"
                    else -> "ADAPTIVE_LOCAL_REMOTE"
                })
                put("configuredLocalModel", acquisition.configuration.cvModel.name)
                put("localModel", if (local) acquisition.configuration.cvModel.name else JSONObject.NULL)
                val localDefinition = LocalModelCatalog.require(acquisition.configuration.cvModel)
                put("configuredLocalModelSha256", localDefinition.artifactSha256)
                put("localModelSha256", if (local) localDefinition.artifactSha256 else JSONObject.NULL)
                put("localModelPrecision", if (local) localDefinition.precisionLabel else JSONObject.NULL)
                put("configuredLocalQuantization", acquisition.configuration.localQuantization.name)
                put("localQuantization", if (local) acquisition.configuration.localQuantization.name else JSONObject.NULL)
                put("fp16RuntimePrecisionVerified", false)
                put("localExecutionEnabled", local)
                put("remoteEndpoint", acquisition.configuration.remoteHost?.let { host ->
                    "http://$host:${acquisition.configuration.remotePort}"
                } ?: JSONObject.NULL)
                put("remoteModelId", acquisition.configuration.remoteModelId ?: JSONObject.NULL)
                put("remoteModelVersion", acquisition.configuration.remoteModelVersion ?: JSONObject.NULL)
                put("remoteModelSha256", acquisition.configuration.remoteModelSha256 ?: JSONObject.NULL)
                put("runtime", acquisition.configuration.runtime.name)
                put("configuredLocalAcceleration", acquisition.configuration.localAcceleration.name)
                put("localAcceleration", if (local) acquisition.configuration.localAcceleration.name else JSONObject.NULL)
                put("fps", acquisition.configuration.fps)
                put("videoQuality", acquisition.configuration.videoQuality)
                put("compressionLevel", acquisition.configuration.compressionLevel)
                put("lucasKanadeEnabled", acquisition.configuration.lucasKanadeEnabled)
                put("adaptiveExploratory", acquisition.configuration.adaptiveExploratory)
                if (acquisition.configuration.offloadingStrategy == OffloadingStrategy.REINFORCEMENT_LEARNING) {
                    put("adaptivePolicy", "RecurrentPPO_21f_seed10_price004")
                    put("adaptivePolicyAsset", "policy/ppe_recurrent_ppo_21f_seed10_price004.json")
                    put("adaptiveCheckpointSha256", "802216ee8a4973720cd880e79a33eeb13627cac2db3a12909c65a1412495b130")
                    put("adaptiveNormalizerSha256", "aba0cd6e6576aae499921f0edbe6cbca117cb1a87153eb3378e5ea85eab7080b")
                    put("adaptivePricePerRemoteInterval", 0.04)
                    put("adaptiveDecisionPeriodMs", 1000)
                    put("lkRingCapacityFrames", if (acquisition.configuration.lucasKanadeEnabled) 48 else JSONObject.NULL)
                }
                put("countdownSeconds", acquisition.configuration.countdownSeconds)
                put("durationSeconds", acquisition.configuration.durationSeconds ?: JSONObject.NULL)
                put("selectedPPEs", JSONArray(acquisition.configuration.selectedPPEs.map { it.name }))
                put("slidingWindowEnabled", acquisition.configuration.slidingWindowEnabled)
                put("majorityVotingEnabled", acquisition.configuration.majorityVotingEnabled)
                put("exportFormat", acquisition.configuration.exportFormat.name)
            })
        }
    }

    internal fun buildSummaryJson(acquisition: Acquisition): JSONObject {
        val summary = acquisition.summary

        return JSONObject().apply {
            put("schemaVersion", ACQUISITION_SCHEMA_VERSION)
            put("attemptedFrames", summary?.attemptedFrames ?: 0)
            put("successfulFrames", summary?.successfulFrames ?: 0)
            put("failedFrames", summary?.failedFrames ?: 0)
            put("timeoutFrames", summary?.timeoutFrames ?: 0)
            put("cancelledFrames", summary?.cancelledFrames ?: 0)
            put("outcomes", JSONObject(summary?.outcomes ?: emptyMap<String, Int>()))
            put("averageFps", summary?.averageFps ?: JSONObject.NULL)
            put("averageCpu", summary?.averageCpu ?: JSONObject.NULL)
            put("averageRam", summary?.averageRam ?: JSONObject.NULL)
            put("average5GSignal", summary?.average5GSignal ?: JSONObject.NULL)
            put("averageRtt", summary?.averageRtt ?: JSONObject.NULL)
            put("averageBattery", summary?.averageBattery ?: JSONObject.NULL)
            put("averageTemperature", summary?.averageTemperature ?: JSONObject.NULL)
            put("averageTemperatureSource", "batteryTemperature")
            put("totalBatteryConsumption", summary?.totalBatteryConsumption ?: JSONObject.NULL)
            put("averagePpeConfidence", summary?.averagePpeConfidence ?: JSONObject.NULL)
            put("averageComplexity", summary?.averageComplexity ?: JSONObject.NULL)
            put("averageLatency", summary?.averageLatency ?: JSONObject.NULL)
            put("totalUplinkData", summary?.totalUplinkData)
            put("totalDownlinkData", summary?.totalDownlinkData)
            put("offloadedFrames", summary?.offloadedFrames)
            put("discardedFrames", summary?.discardedFrames)
            put("analyzerCallbacks", summary?.analyzerCallbacks ?: 0)
            put("rateLimitedCallbacks", summary?.rateLimitedCallbacks ?: 0)
            put("remoteInFlightCallbacks", summary?.remoteInFlightCallbacks ?: 0)
            put("otherPreAdmissionCallbacks", summary?.otherPreAdmissionCallbacks ?: 0)
            put("cameraXInternalDrops", JSONObject.NULL)
        }
    }

    internal fun buildFrameJson(frame: FrameResult): JSONObject {
        return JSONObject().apply {
            put("schemaVersion", ACQUISITION_SCHEMA_VERSION)
            put("frameId", frame.frameId)
            put("outcome", frame.outcome.name)
            put("attemptDurationMs", frame.attemptDurationMs ?: JSONObject.NULL)
            put("attemptCompletedTimestampMs", frame.attemptCompletedTimestampMs ?: JSONObject.NULL)
            put("timingTrace", frame.timingTrace?.let(::timingToJson) ?: JSONObject.NULL)
            put("decisionContext", frame.decisionContext?.let(::decisionContextToJson) ?: JSONObject.NULL)
            put("failure", frame.failure?.let { failure -> JSONObject().apply {
                put("stage", failure.stage)
                put("code", failure.code)
                put("message", failure.message)
                put("exceptionType", failure.exceptionType ?: JSONObject.NULL)
                put("httpStatus", failure.httpStatus ?: JSONObject.NULL)
            } } ?: JSONObject.NULL)
            put("timestampGeneration", frame.timestampGeneration)
            put("inferenceTime", frame.inferenceTime ?: JSONObject.NULL)
            put("displayTime", frame.displayTime ?: JSONObject.NULL)
            put("imageReference", frame.imageReference ?: JSONObject.NULL)
            put("processingSegment", frame.processingSegment.name)
            put("complexity", frame.complexity ?: JSONObject.NULL)
            put("inOrder", frame.inOrder)

            put("remoteInference", JSONObject.NULL)
            frame.remoteInference?.let { remote ->
                put("remoteInference", JSONObject().apply {
                    put("apiVersion", remote.apiVersion)
                    put("modelId", remote.modelId)
                    put("modelVersion", remote.modelVersion)
                    put("modelSha256", remote.modelSha256)
                    put("device", remote.device)
                    put("inputSize", remote.inputSize)
                    put("encodedBytes", remote.encodedBytes)
                    put("responseBytes", remote.responseBytes)
                    put("encodeMs", remote.encodeMs)
                    put("roundTripMs", remote.roundTripMs)
                    put("transportAndApiOverheadMs", remote.transportAndApiOverheadMs)
                    put("queueMs", remote.queueMs)
                    put("decodeMs", remote.decodeMs)
                    put("preprocessMs", remote.preprocessMs)
                    put("inferenceMs", remote.inferenceMs)
                    put("postprocessMs", remote.postprocessMs)
                    put("totalServerMs", remote.totalServerMs)
                    put("serverReceiveTimestampMs", remote.serverReceiveTimestampMs)
                    put("serverCompleteTimestampMs", remote.serverCompleteTimestampMs)
                })
            }

            put("metricsSnapshot", JSONObject().apply {
                put("cpuUsage", frame.metricsSnapshot.cpuUsage ?: JSONObject.NULL)
                put("ramUsage", frame.metricsSnapshot.ramUsage ?: JSONObject.NULL)
                put("batteryLevel", frame.metricsSnapshot.batteryLevel ?: JSONObject.NULL)
                put("batteryTemperature", frame.metricsSnapshot.batteryTemperature ?: JSONObject.NULL)
                put("deviceTemperature", frame.metricsSnapshot.deviceTemperature ?: JSONObject.NULL)
                put("sampleTimestampMs", frame.metricsSnapshot.sampleTimestampMs ?: JSONObject.NULL)
                put("sampleElapsedRealtimeMs", frame.metricsSnapshot.sampleElapsedRealtimeMs ?: JSONObject.NULL)
                put("batteryCurrentNowMicroAmps", frame.metricsSnapshot.batteryCurrentNowMicroAmps ?: JSONObject.NULL)
                put("batteryCurrentAverageMicroAmps", frame.metricsSnapshot.batteryCurrentAverageMicroAmps ?: JSONObject.NULL)
                put("batteryChargeCounterMicroAmpHours", frame.metricsSnapshot.batteryChargeCounterMicroAmpHours ?: JSONObject.NULL)
                put("batteryVoltageMilliVolts", frame.metricsSnapshot.batteryVoltageMilliVolts ?: JSONObject.NULL)
                put("batteryStatus", frame.metricsSnapshot.batteryStatus ?: JSONObject.NULL)
                put("batteryPlugged", frame.metricsSnapshot.batteryPlugged ?: JSONObject.NULL)
                put("thermalStatus", frame.metricsSnapshot.thermalStatus ?: JSONObject.NULL)
                put("thermalHeadroom", frame.metricsSnapshot.thermalHeadroom ?: JSONObject.NULL)

                put("networkStatus", JSONObject().apply {
                    put("networkType", frame.metricsSnapshot.networkStatus.networkType)
                    put("signalStrength", frame.metricsSnapshot.networkStatus.signalStrength ?: JSONObject.NULL)
                    put("signalStrengthSource", frame.metricsSnapshot.networkStatus.signalStrengthSource ?: JSONObject.NULL)
                    put("rtt", frame.metricsSnapshot.networkStatus.rtt ?: JSONObject.NULL)
                    put("uplinkThroughput", frame.metricsSnapshot.networkStatus.uplinkThroughput ?: JSONObject.NULL)
                    put("downlinkThroughput", frame.metricsSnapshot.networkStatus.downlinkThroughput ?: JSONObject.NULL)
                    put("vpnActive", frame.metricsSnapshot.networkStatus.vpnActive ?: JSONObject.NULL)
                    put("estimatedUplinkKbps", frame.metricsSnapshot.networkStatus.estimatedUplinkKbps ?: JSONObject.NULL)
                    put("estimatedDownlinkKbps", frame.metricsSnapshot.networkStatus.estimatedDownlinkKbps ?: JSONObject.NULL)
                    put("uidTxBytes", frame.metricsSnapshot.networkStatus.uidTxBytes ?: JSONObject.NULL)
                    put("uidRxBytes", frame.metricsSnapshot.networkStatus.uidRxBytes ?: JSONObject.NULL)
                    put("throughputSampleIntervalMs", frame.metricsSnapshot.networkStatus.throughputSampleIntervalMs ?: JSONObject.NULL)
                    put("uploadedBytes", if (frame.outcome == FrameOutcome.SUCCESS) frame.metricsSnapshot.networkStatus.uploadedBytes else JSONObject.NULL)
                    put("downloadedBytes", if (frame.outcome == FrameOutcome.SUCCESS) frame.metricsSnapshot.networkStatus.downloadedBytes else JSONObject.NULL)
                })
            })

            put("detectionResult", frame.detectionResult?.let { detection -> JSONObject().apply {
                detection.localExecution?.let { execution ->
                    put("localExecution", JSONObject().apply {
                        put("requested", execution.requested)
                        put("configuredBackend", execution.configuredBackend)
                        put("runtimeApi", execution.runtimeApi)
                        put("fallbackReason", execution.fallbackReason ?: JSONObject.NULL)
                        put("initializationAndWarmUpMs", execution.warmUpMs)
                        put("soc", execution.soc)
                        put("gpuRenderer", execution.gpuRenderer)
                        put("runtimeAccelerators", JSONArray(execution.runtimeAccelerators))
                        put("gpuPrecisionConfigured", execution.gpuPrecisionConfigured ?: JSONObject.NULL)
                        put("modelSha256", execution.modelSha256 ?: JSONObject.NULL)
                        put("modelAssetPath", execution.modelAssetPath ?: JSONObject.NULL)
                        put("modelPrecisionLabel", execution.modelPrecisionLabel ?: JSONObject.NULL)
                        put("acceleratorPlacementVerified", execution.acceleratorPlacementVerified)
                    })
                }
                put("frameWidth", detection.frameWidth)
                put("frameHeight", detection.frameHeight)
                put("postNmsComplete", detection.postNmsComplete)
                put("postNmsDetections", detection.postNmsDetections?.let { raw ->
                    JSONArray(raw.map { item -> JSONObject().apply {
                        put("detectionId", item.detectionId)
                        put("className", item.className)
                        put("confidence", item.confidence)
                        put("boxNormalized", boxToJson(item.boxNormalized))
                        put("boxModelPixels", boxToJson(item.boxModelPixels))
                        put("associatedPersonId", item.associatedPersonId ?: JSONObject.NULL)
                    } })
                } ?: JSONObject.NULL)
                put("modelInputGeometry", detection.modelInputGeometry?.let { geometry ->
                    JSONObject().apply {
                        put("inputWidth", geometry.inputWidth)
                        put("inputHeight", geometry.inputHeight)
                        put("scaleX", geometry.scaleX)
                        put("scaleY", geometry.scaleY)
                        put("paddingX", geometry.paddingX)
                        put("paddingY", geometry.paddingY)
                        put("method", geometry.method)
                    }
                } ?: JSONObject.NULL)
                put("personCount", if (detection.postNmsComplete)
                    detection.personQuality?.size ?: JSONObject.NULL else JSONObject.NULL)
                put("personQuality", detection.personQuality?.let { people ->
                    JSONArray(people.map(::qualityPersonToJson))
                } ?: JSONObject.NULL)
                detection.inferenceDiagnostics?.let { diagnostics ->
                    put("inferenceDiagnostics", JSONObject().apply {
                        put("maxConfidenceByClass", JSONObject(diagnostics.maxConfidenceByClass))
                        put("candidatesAboveThreshold", diagnostics.candidatesAboveThreshold ?: JSONObject.NULL)
                        put("detectionsAfterNms", diagnostics.detectionsAfterNms)
                        put("maxRawScoreByClass", diagnostics.maxRawScoreByClass?.let { JSONObject(it) } ?: JSONObject.NULL)
                        put("confidenceThreshold", diagnostics.confidenceThreshold ?: JSONObject.NULL)
                        put("iouThreshold", diagnostics.iouThreshold ?: JSONObject.NULL)
                        put("maxDetections", diagnostics.maxDetections ?: JSONObject.NULL)
                        put("outputLimitReached", diagnostics.outputLimitReached ?: JSONObject.NULL)
                        put("postNmsUncappedCount", diagnostics.postNmsUncappedCount ?: JSONObject.NULL)
                    })
                }
                put("persons", JSONArray(detection.persons.map { person ->
                    JSONObject().apply {
                        put("personId", person.personId)
                        put("globalConfidence", person.globalConfidence)
                        put("personBox", boxToJson(person.personBox))

                        put("ppeDetections", JSONArray(person.ppeDetections.map { ppe ->
                            JSONObject().apply {
                                put("ppeType", ppe.ppeType.name)
                                put("confidence", ppe.confidence)
                                put("boundingBox", boxToJson(ppe.boundingBox))
                            }
                        }))
                    }
                }))
            } } ?: JSONObject.NULL)
        }
    }

    private fun decisionContextToJson(context: DecisionContext): JSONObject = JSONObject().apply {
        put("decisionElapsedNs", context.decisionElapsedNs)
        put("sourceFrameId", context.sourceFrameId ?: JSONObject.NULL)
        put("sourceResultPublishedElapsedNs", context.sourceResultPublishedElapsedNs ?: JSONObject.NULL)
        put("sourceAgeMs", context.sourceAgeMs ?: JSONObject.NULL)
        put("sourceAdmittedElapsedNs", context.sourceAdmittedElapsedNs ?: JSONObject.NULL)
        put("sourceAdmissionAgeMs", context.sourceAdmissionAgeMs ?: JSONObject.NULL)
        put("adaptiveDecisionElapsedNs", context.adaptiveDecisionElapsedNs ?: JSONObject.NULL)
        put("adaptiveRemoteProbability", context.adaptiveRemoteProbability ?: JSONObject.NULL)
        put("adaptiveModeRemote", context.adaptiveModeRemote ?: JSONObject.NULL)
        put("adaptiveObservation21", context.adaptiveObservation21?.let(::JSONArray) ?: JSONObject.NULL)
        put("lkEnabled", context.lkEnabled ?: JSONObject.NULL)
        put("lkStepMs", context.lkStepMs ?: JSONObject.NULL)
        put("lkCatchupMs", context.lkCatchupMs ?: JSONObject.NULL)
        put("lkExpiredResponses", context.lkExpiredResponses ?: JSONObject.NULL)
        put("sourceProcessingSegment", context.sourceProcessingSegment ?: JSONObject.NULL)
        put("observationAvailable", context.observationAvailable)
        put("observationMissingReason", context.observationMissingReason ?: JSONObject.NULL)
        put("lastTerminalOutcome", context.lastTerminalOutcome ?: JSONObject.NULL)
        put("freshnessLimitMs", context.freshnessLimitMs)
        put("stateFeatureVersion", context.stateFeatureVersion)
        put("sourcePersonCount", context.sourcePersonCount ?: JSONObject.NULL)
        put("sourcePersons", context.sourcePersons?.let { JSONArray(it.map(::qualityPersonToJson)) }
            ?: JSONObject.NULL)
    }

    private fun qualityPersonToJson(person: PersonQualityFeatures): JSONObject = JSONObject().apply {
        put("personId", person.personId)
        put("trackId", person.trackId ?: JSONObject.NULL)
        put("trackStatus", person.trackStatus ?: JSONObject.NULL)
        put("trackMatchIou", person.trackMatchIou ?: JSONObject.NULL)
        put("trackAgeMs", person.trackAgeMs ?: JSONObject.NULL)
        put("trackGapMs", person.trackGapMs ?: JSONObject.NULL)
        put("personAreaFraction", person.personAreaFraction ?: JSONObject.NULL)
        put("personAspectRatioPixels", person.personAspectRatioPixels ?: JSONObject.NULL)
        put("personTouchesFrameEdge", person.personTouchesFrameEdge?.let { edge ->
            JSONObject().apply {
                put("left", edge.left)
                put("top", edge.top)
                put("right", edge.right)
                put("bottom", edge.bottom)
            }
        } ?: JSONObject.NULL)
        put("ppeByClass", JSONObject().apply {
            person.ppeByClass.forEach { (className, value) ->
                put(className, JSONObject().apply {
                    put("detectedCount", value.detectedCount)
                    put("maxConfidence", value.maxConfidence ?: JSONObject.NULL)
                    put("minBoxAreaModelPx2", value.minBoxAreaModelPx2 ?: JSONObject.NULL)
                    put("medianBoxAreaModelPx2", value.medianBoxAreaModelPx2 ?: JSONObject.NULL)
                    put("minAreaRatioToPerson", value.minAreaRatioToPerson ?: JSONObject.NULL)
                })
            }
        })
        put("temporalByClass", person.temporalByClass?.let { temporal ->
            JSONObject().apply {
                temporal.forEach { (className, value) ->
                    put(className, JSONObject().apply {
                        put("validConfidenceSamples", value.validConfidenceSamples)
                        put("eligibleObservations", value.eligibleObservations)
                        put("confidenceVariance", value.confidenceVariance ?: JSONObject.NULL)
                        put("presenceRate", value.presenceRate ?: JSONObject.NULL)
                        put("disappearanceEvents", value.disappearanceEvents)
                        put("msSinceLastSeen", value.msSinceLastSeen ?: JSONObject.NULL)
                    })
                }
            }
        } ?: JSONObject.NULL)
    }

    internal fun buildBatterySampleJson(sample: BatterySample): JSONObject = JSONObject().apply {
        put("schemaVersion", ACQUISITION_SCHEMA_VERSION)
        put("sampleTimestampMs", sample.sampleTimestampMs)
        put("sampleElapsedRealtimeMs", sample.sampleElapsedRealtimeMs)
        put("batteryLevel", sample.batteryLevel ?: JSONObject.NULL)
        put("batteryTemperature", sample.batteryTemperature ?: JSONObject.NULL)
        put("batteryCurrentNowMicroAmps", sample.batteryCurrentNowMicroAmps ?: JSONObject.NULL)
        put("batteryCurrentAverageMicroAmps", sample.batteryCurrentAverageMicroAmps ?: JSONObject.NULL)
        put("batteryChargeCounterMicroAmpHours", sample.batteryChargeCounterMicroAmpHours ?: JSONObject.NULL)
        put("batteryVoltageMilliVolts", sample.batteryVoltageMilliVolts ?: JSONObject.NULL)
        put("batteryStatus", sample.batteryStatus ?: JSONObject.NULL)
        put("batteryPlugged", sample.batteryPlugged ?: JSONObject.NULL)
    }

    private fun timingToJson(trace: FrameTimingTrace): JSONObject = JSONObject().apply {
        put("clock", "android.os.SystemClock.elapsedRealtimeNanos")
        put("sensorTimestampClock", "UNVERIFIED_CAMERA_TIMEBASE")
        put("sensorTimestampNs", trace.sensorTimestampNs ?: JSONObject.NULL)
        put("analyzerArrivalElapsedNs", trace.analyzerArrivalElapsedNs ?: JSONObject.NULL)
        val marks = trace.milestonesElapsedNs
        put("milestonesElapsedNs", JSONObject().apply {
            TimingMark.entries.forEach { mark -> put(mark.name, marks[mark] ?: JSONObject.NULL) }
        })
        fun duration(start: TimingMark, end: TimingMark): Any {
            val a = marks[start] ?: return JSONObject.NULL
            val b = marks[end] ?: return JSONObject.NULL
            return if (b >= a) (b - a) / 1_000_000.0 else JSONObject.NULL
        }
        put("stageDurationsMs", JSONObject().apply {
            val arrival = trace.analyzerArrivalElapsedNs
            val admission = marks[TimingMark.ADMITTED]
            put("analyzerToAdmission", if (arrival != null && admission != null && admission >= arrival)
                (admission - arrival) / 1_000_000.0 else JSONObject.NULL)
            put("localDispatchToPreprocess", duration(TimingMark.LOCAL_DISPATCH_START, TimingMark.LOCAL_PREPROCESS_START))
            put("localPreprocess", duration(TimingMark.LOCAL_PREPROCESS_START, TimingMark.LOCAL_PREPROCESS_END))
            put("localBitmapConversion", duration(TimingMark.LOCAL_PREPROCESS_START, TimingMark.LOCAL_BITMAP_READY))
            put("localRotation", duration(TimingMark.LOCAL_BITMAP_READY, TimingMark.LOCAL_ROTATION_END))
            put("localLetterbox", duration(TimingMark.LOCAL_ROTATION_END, TimingMark.LOCAL_LETTERBOX_END))
            put("localGeometryTransform", duration(TimingMark.LOCAL_BITMAP_READY, TimingMark.LOCAL_LETTERBOX_END))
            put("localPixelRead", duration(TimingMark.LOCAL_LETTERBOX_END, TimingMark.LOCAL_PIXEL_READ_END))
            put("localTensorWrite", duration(TimingMark.LOCAL_PIXEL_READ_END, TimingMark.LOCAL_PREPROCESS_END))
            put("localInvoke", duration(TimingMark.LOCAL_INVOKE_START, TimingMark.LOCAL_INVOKE_END))
            put("localPostprocess", duration(TimingMark.LOCAL_INVOKE_END, TimingMark.LOCAL_POSTPROCESS_END))
            put("localAssociation", duration(TimingMark.LOCAL_POSTPROCESS_END, TimingMark.LOCAL_ASSOCIATION_END))
            put("admissionToJpegEncodeEnd", duration(TimingMark.ADMITTED, TimingMark.JPEG_ENCODE_END))
            put("multipartBuild", duration(TimingMark.JPEG_ENCODE_END, TimingMark.REQUEST_BUILD_END))
            put("httpRequestResponse", duration(TimingMark.HTTP_START, TimingMark.RESPONSE_BODY_END))
            put("responseParse", duration(TimingMark.RESPONSE_BODY_END, TimingMark.RESPONSE_PARSE_END))
            put("pipelineToPublication", duration(TimingMark.PIPELINE_COMPLETE, TimingMark.RESULT_PUBLISHED))
            put("admissionToPublication", duration(TimingMark.ADMITTED, TimingMark.RESULT_PUBLISHED))
        })
    }

    private fun boxToJson(box: it.polito.ppemobile.models.BoundingBox): JSONObject {
        return JSONObject().apply {
            put("x", box.x)
            put("y", box.y)
            put("width", box.width)
            put("height", box.height)
        }
    }

    internal fun zipDirectory(directory: File): File {
        val zipFile = File(
            directory.parentFile,
            "${directory.name}.zip"
        )
        val pendingZip = File(directory.parentFile, "${directory.name}.zip.pending")
        if (pendingZip.exists()) pendingZip.delete()
        ZipOutputStream(FileOutputStream(pendingZip)).use { zipOut ->
            directory
                .walkTopDown()
                .filter { it.isFile }
                .forEach { file ->
                    val relativePath = file.relativeTo(directory).path
                    val zipEntry = ZipEntry(relativePath)

                    zipOut.putNextEntry(zipEntry)

                    FileInputStream(file).use { input ->
                        input.copyTo(zipOut)
                    }

                    zipOut.closeEntry()
                }
        }
        try {
            Files.move(pendingZip.toPath(), zipFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(pendingZip.toPath(), zipFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        return zipFile
    }
}
