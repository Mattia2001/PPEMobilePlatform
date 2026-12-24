package it.polito.ppemobile

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.polito.ppemobile.domain.AcquisitionManager
import it.polito.ppemobile.models.*
import it.polito.ppemobile.models.enums.*
import it.polito.ppemobile.models.enums.Runtime
import it.polito.ppemobile.remote.*
import it.polito.ppemobile.storage.AcquisitionExporter
import it.polito.ppemobile.storage.AcquisitionImporter
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.zip.ZipFile
import kotlin.concurrent.thread
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AttemptExportTest {
    private val metrics = MetricsSnapshot(null, null, 90f, 30f, null,
        NetworkStatus("WIFI", null, null, null, null, 0, 0),
        sampleElapsedRealtimeMs = 1234L,
        batteryCurrentNowMicroAmps = -196000,
        batteryChargeCounterMicroAmpHours = 5925000,
        batteryVoltageMilliVolts = 4509,
        batteryStatus = 3,
        batteryPlugged = 0)

    @Test fun schemaTwelveExportsCausalContextAndCompleteRawEvidence() {
        val exporter = AcquisitionExporter(InstrumentationRegistry.getInstrumentation().targetContext)
        val box = BoundingBox(0.1f, 0.1f, 0.6f, 0.7f)
        val context = DecisionContext(20_000_000L, "previous", 10_000_000L, 10.0,
            "LOCAL", true, null, "SUCCESS", 1000L, 2, 1, emptyList(),
            sourceAdmittedElapsedNs = 5_000_000L, sourceAdmissionAgeMs = 15.0)
        val frame = FrameResult("current", 1L, 10L, 11L, null, ProcessingSegment.LOCAL,
            DetectionResult(emptyList(), 100, 100,
                postNmsDetections = listOf(PostNmsDetection("person_0", "person", 0.9f,
                    box, BoundingBox(64f, 64f, 384f, 448f))),
                postNmsComplete = true,
                modelInputGeometry = ModelInputGeometry(640, 640, 6.4f, 6.4f, 0f, 0f, "TEST")),
            null, true, metrics, decisionContext = context)
        val json = exporter.buildFrameJson(frame)
        assertEquals(12, json.getInt("schemaVersion"))
        assertEquals("previous", json.getJSONObject("decisionContext").getString("sourceFrameId"))
        assertEquals(5_000_000L, json.getJSONObject("decisionContext").getLong("sourceAdmittedElapsedNs"))
        assertEquals(15.0, json.getJSONObject("decisionContext").getDouble("sourceAdmissionAgeMs"), 0.001)
        val raw = json.getJSONObject("detectionResult").getJSONArray("postNmsDetections")
        assertEquals(1, raw.length())
        assertEquals("person", raw.getJSONObject(0).getString("className"))
    }

    @Test fun inferenceDiagnosticsPreserveRemoteMissingness() {
        val exporter = AcquisitionExporter(InstrumentationRegistry.getInstrumentation().targetContext)
        val remote = FrameResult("remote", 1L, 1L, 2L, null, ProcessingSegment.REMOTE,
            DetectionResult(emptyList(), inferenceDiagnostics = InferenceDiagnostics(
                maxConfidenceByClass = mapOf("person" to 0.8f),
                candidatesAboveThreshold = null,
                detectionsAfterNms = 1)), null, true, metrics)
        val local = remote.copy(processingSegment = ProcessingSegment.LOCAL,
            detectionResult = DetectionResult(emptyList(), inferenceDiagnostics = InferenceDiagnostics(
                maxConfidenceByClass = mapOf("person" to 0.8f),
                candidatesAboveThreshold = 4,
                detectionsAfterNms = 1,
                maxRawScoreByClass = mapOf("person" to 0.9f))))
        val remoteJson = exporter.buildFrameJson(remote).getJSONObject("detectionResult")
            .getJSONObject("inferenceDiagnostics")
        val localJson = exporter.buildFrameJson(local).getJSONObject("detectionResult")
            .getJSONObject("inferenceDiagnostics")
        assertTrue(remoteJson.isNull("candidatesAboveThreshold"))
        assertTrue(remoteJson.isNull("maxRawScoreByClass"))
        assertEquals(1, remoteJson.getInt("detectionsAfterNms"))
        assertEquals(4, localJson.getInt("candidatesAboveThreshold"))
        assertEquals(1, localJson.getInt("detectionsAfterNms"))
        assertEquals(0.9, localJson.getJSONObject("maxRawScoreByClass").getDouble("person"), 1e-5)
        assertEquals(remoteJson.getJSONObject("maxConfidenceByClass").getDouble("person"),
            localJson.getJSONObject("maxConfidenceByClass").getDouble("person"), 1e-5)
    }

    @Test fun mixedOutcomesExportWithExplicitNullsAndConsistentCounts() {
        val manager = AcquisitionManager()
        manager.start(AcquisitionConfig.default().copy(
            offloadingStrategy = OffloadingStrategy.ALWAYS_OFFLOAD, runtime = Runtime.REMOTE_SERVER,
            remoteHost = "127.0.0.1", remotePort = 8083, remoteModelId = "diagnostic-model", remoteModelVersion = "1", remoteModelSha256 = "a".repeat(64)
        ))
        val success = manager.beginAttempt(ProcessingSegment.REMOTE, metrics)!!
        val row = FrameResult(success.frameId, success.timestampMs, 10, success.timestampMs + 10, null,
            ProcessingSegment.REMOTE, DetectionResult(emptyList()), null, true, metrics,
            remoteInference = RemoteInferenceMetrics("1.0", "diagnostic-model", "1", "a".repeat(64), "test", 640,
                0, 0, 0f, 10f, 5f, 0f, 1f, 1f, 2f, 1f, 5f, 1, 6),
            attemptDurationMs = 10, attemptCompletedTimestampMs = success.timestampMs + 10,
            timingTrace = success.timing.apply {
                mark(TimingMark.PIPELINE_COMPLETE)
                mark(TimingMark.RESULT_PUBLISHED)
            }.finish())
        assertTrue(manager.completeAttempt(success, row))
        for (outcome in listOf(FrameOutcome.ERROR, FrameOutcome.TIMEOUT)) {
            val attempt = manager.beginAttempt(ProcessingSegment.REMOTE, metrics)!!
            assertTrue(manager.completeAttempt(attempt, attempt.failed(outcome,
                FrameFailure("RESPONSE", if (outcome == FrameOutcome.TIMEOUT) "SOCKET_TIMEOUT" else "BUSY", "diagnostic"),
                System.currentTimeMillis(), SystemClock.elapsedRealtimeNanos())))
        }
        val pending = manager.beginAttempt(ProcessingSegment.REMOTE, metrics)!!
        val acquisition = manager.stop()!!.copy(acquisitionId = "DIAGNOSTIC_attempt_export")
        assertFalse(manager.completeAttempt(pending, pending.failed(FrameOutcome.ERROR, FrameFailure("RESPONSE", "LATE", "late"),
            System.currentTimeMillis(), SystemClock.elapsedRealtimeNanos())))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val zip = AcquisitionExporter(context).exportAcquisition(acquisition, manager.getFrames())
        val folder = File(context.filesDir, "exports/${acquisition.acquisitionId}")
        val rows = File(folder, "frames.jsonl").readLines().map(::JSONObject)
        assertEquals(4, rows.size)
        assertEquals(listOf("SUCCESS", "ERROR", "TIMEOUT", "CANCELLED"), rows.map { it.getString("outcome") })
        assertFalse(rows.first().isNull("detectionResult"))
        val battery = rows.first().getJSONObject("metricsSnapshot")
        assertEquals(1234L, battery.getLong("sampleElapsedRealtimeMs"))
        assertEquals(-196000, battery.getInt("batteryCurrentNowMicroAmps"))
        assertEquals(5925000, battery.getInt("batteryChargeCounterMicroAmpHours"))
        assertEquals(4509, battery.getInt("batteryVoltageMilliVolts"))
        assertEquals(3, battery.getInt("batteryStatus"))
        assertEquals(0, battery.getInt("batteryPlugged"))
        assertTrue(battery.isNull("batteryCurrentAverageMicroAmps"))
        rows.drop(1).forEach {
            assertTrue(it.has("detectionResult") && it.isNull("detectionResult"))
            assertTrue(it.has("inferenceTime") && it.isNull("inferenceTime"))
            assertTrue(it.isNull("displayTime"))
            assertTrue(it.getLong("attemptDurationMs") >= 0)
            assertTrue(it.getJSONObject("metricsSnapshot").getJSONObject("networkStatus").isNull("uploadedBytes"))
        }
        val summary = JSONObject(File(folder, "summary.json").readText())
        assertEquals(4, summary.getInt("attemptedFrames"))
        assertEquals(1, summary.getInt("successfulFrames"))
        assertEquals(2, summary.getInt("failedFrames"))
        assertEquals(1, summary.getInt("timeoutFrames"))
        assertEquals(1, summary.getInt("cancelledFrames"))
        assertEquals(10.0, summary.getDouble("averageLatency"), 0.001)
        val config = JSONObject(File(folder, "metadata.json").readText()).getJSONObject("configuration")
        assertFalse(config.has("cvModel"))
        assertTrue(config.isNull("localModel"))
        assertTrue(config.isNull("localAcceleration"))
        assertFalse(config.getBoolean("localExecutionEnabled"))
        assertEquals("diagnostic-model", config.getString("remoteModelId"))
        ZipFile(zip).use {
            assertEquals(5, it.size())
            assertNotNull(it.getEntry("battery_samples.jsonl"))
            assertNotNull(it.getEntry("routing_decisions.jsonl"))
        }
        val info = AcquisitionImporter().readInfo(zip)!!
        assertEquals("diagnostic-model", info.model)
        assertEquals(4, info.frameCount)
        assertEquals(1, info.successfulFrames)
        assertEquals(2, info.failedFrames)
        assertEquals(1, info.cancelledFrames)
    }

    @Test fun clientExposesHttpErrorsTimeoutsAndRejectedIdentity() {
        val busy = requestFailure(503, """{"error":{"code":"BUSY","message":"queue full"}}""")
        assertEquals(503, busy.httpStatus)
        assertEquals("BUSY", busy.code)
        val timeout = requestFailure(200, "{}", 400)
        assertTrue(timeout.cause is SocketTimeoutException)
        assertEquals("RESPONSE", timeout.stage)
        val mismatch = requestFailure(200, """{"apiVersion":"1.0","frameId":"frame_000000","detections":[],"image":{"width":1,"height":1},"timing":{},"model":{"modelId":"other","modelVersion":"1","modelSha256":"wrong"}}""")
        assertEquals("MODEL_IDENTITY_MISMATCH", mismatch.code)
    }

    private fun requestFailure(status: Int, body: String, delayMs: Long = 0): RemoteRequestException {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val worker = thread(isDaemon = true) {
            runCatching { server.accept().use { socket ->
                socket.soTimeout = 2000
                val input = socket.getInputStream().buffered()
                fun line(): String {
                    val bytes = mutableListOf<Byte>()
                    while (true) { val b = input.read(); if (b == -1 || b == 10) break; if (b != 13) bytes.add(b.toByte()) }
                    return bytes.toByteArray().toString(Charsets.UTF_8)
                }
                var length = 0
                while (true) { val header = line(); if (header.isEmpty()) break
                    if (header.startsWith("Content-Length:", true)) length = header.substringAfter(':').trim().toInt()
                }
                repeat(length) { input.read() }
                Thread.sleep(delayMs)
                val bytes = body.toByteArray(Charsets.UTF_8)
                socket.getOutputStream().write("HTTP/1.1 $status Test\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray() + bytes)
            } }
        }
        try {
            val client = RemoteInferenceClient("http://127.0.0.1:${server.localPort}", 1000, 150)
            val error = runCatching { client.infer(EncodedRemoteFrame(byteArrayOf(1), 0f), "frame_000000", 0, 1,
                "expected", "1", "a".repeat(64), listOf("person")) }.exceptionOrNull()
            assertTrue("Expected structured remote error: $error", error is RemoteRequestException)
            return error as RemoteRequestException
        } finally { server.close(); worker.join(2000) }
    }
}
