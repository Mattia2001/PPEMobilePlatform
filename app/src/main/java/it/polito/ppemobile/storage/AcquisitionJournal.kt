package it.polito.ppemobile.storage

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import it.polito.ppemobile.models.Acquisition
import it.polito.ppemobile.models.BatterySample
import it.polito.ppemobile.models.FrameResult
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** App-private write-ahead copy of completed attempts. Camera callbacks never wait for disk I/O. */
class AcquisitionJournal(private val context: Context) {
    private val exporter = AcquisitionExporter(context)
    private val journalRoot = File(context.filesDir, "recovery")
    private var activeId: String? = null

    @Synchronized fun begin(acquisition: Acquisition) {
        check(activeId == null) { "A recovery journal is already active" }
        val id = acquisition.acquisitionId
        require(id.matches(Regex("EXP_[A-Za-z0-9_]+")))
        val dir = File(journalRoot, id)
        check(dir.mkdirs()) { "Could not create recovery journal for $id" }
        val metadata = exporter.buildMetadataJson(acquisition).apply {
            put("recoveryState", "IN_PROGRESS")
            put("finishTime", JSONObject.NULL)
        }
        val atomic = AtomicFile(File(dir, "metadata.json"))
        val stream = atomic.startWrite()
        try {
            stream.write(metadata.toString(4).toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (error: Exception) {
            atomic.failWrite(stream)
            throw error
        }
        check(File(dir, "frames.jsonl").createNewFile()) { "Could not create frame journal" }
        check(File(dir, "battery_samples.jsonl").createNewFile()) { "Could not create battery journal" }
        check(File(dir, "routing_decisions.jsonl").createNewFile()) { "Could not create routing journal" }
        check(File(dir, "images").mkdirs()) { "Could not create decision image directory" }
        activeId = id
        activeIds.add(id)
    }

    /** Enqueue only terminal records accepted by FrameAttemptTracker. */
    @Synchronized fun append(frame: FrameResult) {
        val id = activeId ?: return
        writer.execute {
            try {
                val line = exporter.buildFrameJson(frame).toString() + "\n"
                FileOutputStream(File(File(journalRoot, id), "frames.jsonl"), true).use { output ->
                    output.write(line.toByteArray(Charsets.UTF_8))
                    output.fd.sync()
                }
            } catch (error: Exception) {
                failures[id] = error.message ?: error.javaClass.simpleName
                Log.e(TAG, "Could not persist completed frame for $id", error)
            }
        }
    }

    /** Battery sampling is independent of admitted frames, including model warm-up. */
    @Synchronized fun appendBatterySample(sample: BatterySample) {
        val id = activeId ?: return
        writer.execute {
            try {
                val line = exporter.buildBatterySampleJson(sample).toString() + "\n"
                FileOutputStream(File(File(journalRoot, id), "battery_samples.jsonl"), true).use { output ->
                    output.write(line.toByteArray(Charsets.UTF_8))
                    output.fd.sync()
                }
            } catch (error: Exception) {
                failures[id] = error.message ?: error.javaClass.simpleName
                Log.e(TAG, "Could not persist battery sample for $id", error)
            }
        }
    }

    /** One causal camera/route sample per decision tick, even when no backend admits that frame. */
    @Synchronized fun appendRoutingDecision(record: JSONObject, jpeg: ByteArray?) {
        val id = activeId ?: return
        val reference = if (record.isNull("imageReference")) null else record.getString("imageReference")
        require(reference == null || reference.matches(Regex("images/decision_[0-9]{6}\\.jpg"))) {
            "Invalid decision image reference"
        }
        require((reference == null) == (jpeg == null)) { "Image reference and JPEG must agree" }
        val line = record.toString() + "\n"
        writer.execute {
            try {
                val dir = File(journalRoot, id)
                if (reference != null && jpeg != null) {
                    FileOutputStream(File(dir, reference)).use { output ->
                        output.write(jpeg)
                        output.fd.sync()
                    }
                }
                FileOutputStream(File(dir, "routing_decisions.jsonl"), true).use { output ->
                    output.write(line.toByteArray(Charsets.UTF_8))
                    output.fd.sync()
                }
            } catch (error: Exception) {
                failures[id] = error.message ?: error.javaClass.simpleName
                Log.e(TAG, "Could not persist routing decision for $id", error)
            }
        }
    }

    @Synchronized fun activeBatterySamplesFile(): File? = activeId?.let { id ->
        File(File(journalRoot, id), "battery_samples.jsonl")
    }

    @Synchronized fun activeFramesFile(): File? = activeId?.let { id ->
        File(File(journalRoot, id), "frames.jsonl")
    }

    @Synchronized fun activeRoutingDecisionsFile(): File? = activeId?.let { id ->
        File(File(journalRoot, id), "routing_decisions.jsonl")
    }

    @Synchronized fun activeImagesDir(): File? = activeId?.let { id ->
        File(File(journalRoot, id), "images")
    }

    /** Wait for previously queued records before publishing the normal ZIP. */
    fun flush(): String? {
        writer.submit { }.get(30, TimeUnit.SECONDS)
        return synchronized(this) { activeId?.let { failures[it] } }
    }

    @Synchronized fun release(exportSucceeded: Boolean) {
        val id = activeId ?: return
        activeId = null
        activeIds.remove(id)
        if (exportSucceeded) File(journalRoot, id).deleteRecursively()
        failures.remove(id)
    }

    /** Run at process launch. Existing complete ZIPs are never overwritten. */
    fun recoverInterrupted(): List<File> = synchronized(recoveryLock) {
        val exportsRoot = File(context.filesDir, "exports")
        journalRoot.listFiles().orEmpty()
            .filter { it.isDirectory && it.name.matches(Regex("EXP_[A-Za-z0-9_]+")) && it.name !in activeIds }
            .mapNotNull { dir ->
                val zip = File(exportsRoot, "${dir.name}.zip")
                if (zip.exists()) return@mapNotNull null
                try {
                    recoverOne(dir, exportsRoot)
                } catch (error: Exception) {
                    Log.e(TAG, "Recovery failed; raw journal retained: ${dir.name}", error)
                    null
                }
            }
    }

    private fun recoverOne(journalDir: File, exportsRoot: File): File {
        val metadata = JSONObject(File(journalDir, "metadata.json").readText(Charsets.UTF_8))
        val journalSchemaVersion = metadata.optInt("schemaVersion", ACQUISITION_SCHEMA_VERSION)
        val frameFile = File(journalDir, "frames.jsonl")
        check(frameFile.isFile) { "Missing frame journal" }
        val dir = File(exportsRoot, journalDir.name)
        check(dir.exists() || dir.mkdirs()) { "Could not create recovered export directory" }
        val stats = RecoveryStats(journalSchemaVersion)
        val seenFrameIds = HashSet<String>()
        copyValidatedJsonl(frameFile, File(dir, "frames.jsonl")) { record ->
            check(seenFrameIds.add(record.getString("frameId"))) { "Duplicate journal frame ID" }
            stats.accept(record)
        }
        val completedMetadata = runCatching {
            JSONObject(File(dir, "metadata.json").readText(Charsets.UTF_8))
        }.getOrNull()
        val completedSummary = runCatching {
            JSONObject(File(dir, "summary.json").readText(Charsets.UTF_8))
        }.getOrNull()
        val completeExportWasInterrupted = completedMetadata?.optString("acquisitionId") == journalDir.name &&
            completedMetadata.optString("recoveryState") == "COMPLETE" &&
            !completedMetadata.isNull("finishTime") &&
            completedSummary != null && stats.matches(completedSummary)
        if (!completeExportWasInterrupted) {
            metadata.put("recoveryState", "PARTIAL_PROCESS_TERMINATED")
            metadata.put("finishTime", JSONObject.NULL)
            metadata.put("recoveredAtMs", System.currentTimeMillis())
            metadata.put("recordScope", "durably journaled terminal attempts only; in-flight and unsynced tail may be absent")
            File(dir, "metadata.json").writeText(metadata.toString(4), Charsets.UTF_8)
            File(dir, "summary.json").writeText(stats.toJson().toString(4), Charsets.UTF_8)
        }
        if (journalSchemaVersion >= 8) {
            val batteryFile = File(journalDir, "battery_samples.jsonl")
            copyValidatedJsonl(batteryFile, File(dir, "battery_samples.jsonl")) { }
        }
        if (journalSchemaVersion >= 12) {
            copyValidatedJsonl(File(journalDir, "routing_decisions.jsonl"),
                File(dir, "routing_decisions.jsonl")) { record ->
                val reference = if (record.isNull("imageReference")) null else record.getString("imageReference")
                if (reference != null) {
                    check(reference.matches(Regex("images/decision_[0-9]{6}\\.jpg"))) {
                        "Invalid recovered image reference"
                    }
                    val source = File(journalDir, reference)
                    check(source.isFile) { "Missing recovered decision image: $reference" }
                    val target = File(dir, reference)
                    check(target.parentFile?.exists() == true || target.parentFile?.mkdirs() == true)
                    source.copyTo(target, overwrite = true)
                }
            }
        }
        val zip = exporter.zipDirectory(dir)
        journalDir.deleteRecursively()
        return zip
    }

    /** Keep only one JSON record in memory. A torn final append is ignored; earlier corruption fails closed. */
    private fun copyValidatedJsonl(source: File, destination: File, accept: (JSONObject) -> Unit) {
        destination.bufferedWriter(Charsets.UTF_8).use { output ->
            if (!source.isFile) return@use
            source.bufferedReader(Charsets.UTF_8).use { input ->
                var line = input.readLine()
                var index = 0
                while (line != null) {
                    val next = input.readLine()
                    if (line.isNotBlank()) {
                        val record = try {
                            JSONObject(line)
                        } catch (error: Exception) {
                            if (next == null) break
                            throw IllegalStateException("Corrupt non-terminal journal record $index", error)
                        }
                        accept(record)
                        output.append(line).append('\n')
                    }
                    line = next
                    index++
                }
            }
        }
    }

    private class RunningAverage {
        private var sum = 0.0
        private var count = 0
        fun add(value: Double?) {
            if (value != null) { sum += value; count++ }
        }
        fun result(): Any = if (count == 0) JSONObject.NULL else sum / count
    }

    private inner class RecoveryStats(private val schemaVersion: Int) {
        private val outcomes = mutableMapOf("SUCCESS" to 0, "ERROR" to 0, "TIMEOUT" to 0, "CANCELLED" to 0)
        private val cpu = RunningAverage()
        private val ram = RunningAverage()
        private val battery = RunningAverage()
        private val temperature = RunningAverage()
        private val latency = RunningAverage()
        private var firstBattery: Double? = null
        private var lastBattery: Double? = null
        private var attempted = 0
        private var uploaded = 0L
        private var downloaded = 0L
        private var offloaded = 0
        private var discarded = 0

        fun accept(frame: JSONObject) {
            attempted++
            val outcome = frame.optString("outcome")
            outcomes[outcome] = (outcomes[outcome] ?: 0) + 1
            val metrics = frame.optJSONObject("metricsSnapshot")
            cpu.add(metrics?.optDoubleOrNull("cpuUsage"))
            ram.add(metrics?.optDoubleOrNull("ramUsage"))
            temperature.add(metrics?.optDoubleOrNull("batteryTemperature"))
            metrics?.optDoubleOrNull("batteryLevel")?.let { value ->
                battery.add(value)
                if (firstBattery == null) firstBattery = value
                lastBattery = value
            }
            if (outcome == "SUCCESS") {
                latency.add(frame.optDoubleOrNull("inferenceTime"))
                val network = metrics?.optJSONObject("networkStatus")
                uploaded += network?.optLong("uploadedBytes", 0L) ?: 0L
                downloaded += network?.optLong("downloadedBytes", 0L) ?: 0L
                if (frame.optString("processingSegment") == "REMOTE") offloaded++
            }
            if (!frame.optBoolean("inOrder", true)) discarded++
        }

        fun matches(summary: JSONObject): Boolean =
            summary.optInt("schemaVersion") == schemaVersion &&
                summary.optInt("attemptedFrames", -1) == attempted &&
                listOf("SUCCESS", "ERROR", "TIMEOUT", "CANCELLED").all { outcome ->
                    summary.optJSONObject("outcomes")?.optInt(outcome, -1) == (outcomes[outcome] ?: 0)
                }

        fun toJson() = JSONObject().apply {
            put("schemaVersion", schemaVersion)
            put("recoveryState", "PARTIAL_PROCESS_TERMINATED")
            put("attemptedFrames", attempted)
            put("successfulFrames", outcomes["SUCCESS"] ?: 0)
            put("failedFrames", (outcomes["ERROR"] ?: 0) + (outcomes["TIMEOUT"] ?: 0))
            put("timeoutFrames", outcomes["TIMEOUT"] ?: 0)
            put("cancelledFrames", outcomes["CANCELLED"] ?: 0)
            put("outcomes", JSONObject(outcomes))
            put("averageFps", JSONObject.NULL) // The actual session end is unknown.
            put("averageCpu", cpu.result())
            put("averageRam", ram.result())
            put("average5GSignal", JSONObject.NULL)
            put("averageRtt", JSONObject.NULL)
            put("averageBattery", battery.result())
            put("averageTemperature", temperature.result())
            put("averageTemperatureSource", "batteryTemperature")
            put("totalBatteryConsumption", if (firstBattery != null && lastBattery != null) firstBattery!! - lastBattery!! else JSONObject.NULL)
            put("averagePpeConfidence", JSONObject.NULL)
            put("averageComplexity", JSONObject.NULL)
            put("averageLatency", latency.result())
            put("totalUplinkData", uploaded)
            put("totalDownlinkData", downloaded)
            put("offloadedFrames", offloaded)
            put("discardedFrames", discarded)
            put("analyzerCallbacks", JSONObject.NULL)
            put("rateLimitedCallbacks", JSONObject.NULL)
            put("remoteInFlightCallbacks", JSONObject.NULL)
            put("otherPreAdmissionCallbacks", JSONObject.NULL)
            put("cameraXInternalDrops", JSONObject.NULL)
        }
    }

    private fun JSONObject.optDoubleOrNull(key: String): Double? =
        if (isNull(key)) null else optDouble(key).takeIf { it.isFinite() }

    private companion object {
        const val TAG = "PPE-Journal"
        val writer = Executors.newSingleThreadExecutor { task -> Thread(task, "ppe-journal-writer") }
        val activeIds = ConcurrentHashMap.newKeySet<String>()
        val failures = ConcurrentHashMap<String, String>()
        val recoveryLock = Any()
    }
}
