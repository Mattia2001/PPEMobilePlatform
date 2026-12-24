package it.polito.ppemobile

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import it.polito.ppemobile.domain.AcquisitionManager
import it.polito.ppemobile.models.AcquisitionConfig
import it.polito.ppemobile.models.BatterySample
import it.polito.ppemobile.models.FrameFailure
import it.polito.ppemobile.models.FrameOutcome
import it.polito.ppemobile.models.MetricsSnapshot
import it.polito.ppemobile.models.NetworkStatus
import it.polito.ppemobile.models.enums.ProcessingSegment
import it.polito.ppemobile.storage.AcquisitionJournal
import it.polito.ppemobile.storage.AcquisitionExporter
import it.polito.ppemobile.storage.AcquisitionImporter
import it.polito.ppemobile.storage.StorageManager
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class AcquisitionJournalTest {
    @Test fun completedMetadataAndSummarySurviveInterruptedZipCreation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = AcquisitionManager()
        val started = manager.start(AcquisitionConfig.default())
        val journal = AcquisitionJournal(context)
        journal.begin(started)
        val metrics = MetricsSnapshot(null, null, 88f, 29f, null,
            NetworkStatus("WIFI", null, null, null, null, 0, 0))
        val attempt = manager.beginAttempt(ProcessingSegment.LOCAL, metrics)!!
        val failed = attempt.failed(FrameOutcome.ERROR, FrameFailure("LOCAL", "TEST", "diagnostic"),
            attempt.timestampMs + 1, attempt.startedNanos + 1_000_000L)
        assertTrue(manager.completeAttempt(attempt, failed))
        journal.append(failed)
        val completed = manager.stop()!!
        assertNull(journal.flush())
        val exportDir = File(context.filesDir, "exports/${started.acquisitionId}")
        assertTrue(exportDir.exists() || exportDir.mkdirs())
        val exporter = AcquisitionExporter(context)
        File(exportDir, "metadata.json").writeText(exporter.buildMetadataJson(completed).toString(4))
        File(exportDir, "summary.json").writeText(exporter.buildSummaryJson(completed).toString(4))
        journal.release(exportSucceeded = false)

        val zip = AcquisitionJournal(context).recoverInterrupted().single {
            it.name == "${started.acquisitionId}.zip"
        }
        ZipFile(zip).use { archive ->
            val metadata = JSONObject(archive.getInputStream(archive.getEntry("metadata.json")).bufferedReader().readText())
            val summary = JSONObject(archive.getInputStream(archive.getEntry("summary.json")).bufferedReader().readText())
            assertEquals("COMPLETE", metadata.getString("recoveryState"))
            assertEquals(completed.finishTime, metadata.getLong("finishTime"))
            assertEquals(1, summary.getInt("attemptedFrames"))
            assertEquals(1, archive.getInputStream(archive.getEntry("frames.jsonl")).bufferedReader().readLines().size)
        }
    }

    @Test fun completedRecordsSurviveInterruptedSessionAsExplicitlyPartialExport() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = AcquisitionManager()
        val acquisition = manager.start(AcquisitionConfig.default())
        val journal = AcquisitionJournal(context)
        journal.begin(acquisition)
        journal.appendBatterySample(BatterySample(1000L, 500L, 88f, 29f, -196000,
            null, 5925000, 4509, 3, 0))
        val metrics = MetricsSnapshot(null, null, 88f, 29f, null,
            NetworkStatus("WIFI", null, null, null, null, 0, 0))
        val attempt = manager.beginAttempt(ProcessingSegment.LOCAL, metrics)!!
        val failed = attempt.failed(FrameOutcome.ERROR, FrameFailure("LOCAL", "TEST", "diagnostic"),
            attempt.timestampMs + 1, attempt.startedNanos + 1_000_000L)
        assertTrue(manager.completeAttempt(attempt, failed))
        journal.append(failed)
        assertNull(journal.flush())
        journal.release(exportSucceeded = false) // Simulates a process ending before Stop/export.

        val recovered = AcquisitionJournal(context).recoverInterrupted()
        val zip = recovered.single { it.name == "${acquisition.acquisitionId}.zip" }
        ZipFile(zip).use { archive ->
            val metadata = JSONObject(archive.getInputStream(archive.getEntry("metadata.json")).bufferedReader().readText())
            val summary = JSONObject(archive.getInputStream(archive.getEntry("summary.json")).bufferedReader().readText())
            val frame = JSONObject(archive.getInputStream(archive.getEntry("frames.jsonl")).bufferedReader().readText())
            val battery = JSONObject(archive.getInputStream(archive.getEntry("battery_samples.jsonl")).bufferedReader().readText())
            assertEquals(12, metadata.getInt("schemaVersion"))
            assertEquals("PARTIAL_PROCESS_TERMINATED", metadata.getString("recoveryState"))
            assertTrue(metadata.isNull("finishTime"))
            assertEquals(1, summary.getInt("attemptedFrames"))
            assertTrue(summary.isNull("averageFps"))
            assertTrue(summary.isNull("analyzerCallbacks"))
            assertEquals("ERROR", frame.getString("outcome"))
            assertEquals(-196000, battery.getInt("batteryCurrentNowMicroAmps"))
            assertEquals(500L, battery.getLong("sampleElapsedRealtimeMs"))
        }
        val listed = AcquisitionImporter().readInfo(zip)
        assertNotNull(listed)
        assertEquals("PARTIAL_PROCESS_TERMINATED", listed!!.recoveryState)
        assertNull(listed.finishTime)
        assertFalse(File(context.filesDir, "recovery/${acquisition.acquisitionId}").exists())
    }

    @Test fun decisionImageAndRouteSurviveInterruptedExport() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val acquisition = AcquisitionManager().start(AcquisitionConfig.default())
        val journal = AcquisitionJournal(context)
        journal.begin(acquisition)
        val image = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xd9.toByte())
        journal.appendRoutingDecision(JSONObject().apply {
            put("sampleIndex", 1)
            put("route", "REMOTE")
            put("imageReference", "images/decision_000001.jpg")
        }, image)
        assertNull(journal.flush())
        journal.release(exportSucceeded = false)

        val zip = AcquisitionJournal(context).recoverInterrupted().single {
            it.name == "${acquisition.acquisitionId}.zip"
        }
        ZipFile(zip).use { archive ->
            val decision = JSONObject(archive.getInputStream(
                archive.getEntry("routing_decisions.jsonl")).bufferedReader().readText())
            assertEquals("REMOTE", decision.getString("route"))
            assertEquals("images/decision_000001.jpg", decision.getString("imageReference"))
            assertArrayEquals(image, archive.getInputStream(
                archive.getEntry("images/decision_000001.jpg")).readBytes())
        }
    }

    @Test fun normalExportContainsAlignedDecisionImage() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = AcquisitionManager()
        val acquisition = manager.start(AcquisitionConfig.default())
        val storage = StorageManager(context)
        storage.beginRecoveryJournal(acquisition)
        val image = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xd9.toByte())
        storage.appendRoutingDecision(JSONObject().apply {
            put("sampleIndex", 1)
            put("route", "LOCAL")
            put("imageReference", "images/decision_000001.jpg")
        }, image)
        assertNull(storage.flushRecoveryJournal())
        val zip = storage.exportAcquisition(manager.stop()!!, emptyList())
        ZipFile(zip).use { archive ->
            val decision = JSONObject(archive.getInputStream(
                archive.getEntry("routing_decisions.jsonl")).bufferedReader().readText())
            assertEquals("LOCAL", decision.getString("route"))
            assertArrayEquals(image, archive.getInputStream(
                archive.getEntry("images/decision_000001.jpg")).readBytes())
        }
        storage.releaseRecoveryJournal(exportSucceeded = true)
    }
}
