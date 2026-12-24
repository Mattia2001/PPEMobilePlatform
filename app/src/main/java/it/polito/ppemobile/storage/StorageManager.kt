package it.polito.ppemobile.storage

import android.content.Context
import it.polito.ppemobile.models.Acquisition
import it.polito.ppemobile.models.BatterySample
import it.polito.ppemobile.models.FrameResult
import org.json.JSONObject
import java.io.File
import java.nio.file.Files

class StorageManager(
    private val context: Context
) {
    private val exporter = AcquisitionExporter(context)
    private val importer = AcquisitionImporter()
    private val journal = AcquisitionJournal(context)

    fun beginRecoveryJournal(acquisition: Acquisition) = journal.begin(acquisition)

    fun appendRecoveryRecord(frame: FrameResult) = journal.append(frame)

    fun appendRecoveryBatterySample(sample: BatterySample) = journal.appendBatterySample(sample)

    fun appendRoutingDecision(record: JSONObject, jpeg: ByteArray?) =
        journal.appendRoutingDecision(record, jpeg)

    fun flushRecoveryJournal(): String? = journal.flush()

    fun releaseRecoveryJournal(exportSucceeded: Boolean) = journal.release(exportSucceeded)

    fun recoverInterruptedAcquisitions(): List<File> = journal.recoverInterrupted()

    fun exportAcquisition(
        acquisition: Acquisition,
        frames: List<FrameResult>
    ): File {
        return exporter.exportAcquisition(
            acquisition = acquisition,
            frames = frames,
            batterySamplesFile = journal.activeBatterySamplesFile(),
            journalFramesFile = journal.activeFramesFile(),
            journalRoutingFile = journal.activeRoutingDecisionsFile(),
            journalImagesDir = journal.activeImagesDir()
        )
    }

    fun listExportedAcquisitions(): List<File> {
        val exportsDir = File(context.filesDir, "exports")

        if (!exportsDir.exists()) {
            return emptyList()
        }

        return exportsDir
            .listFiles()
            ?.filter { it.extension == "zip" }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
    }

    fun listExportedAcquisitionInfo(): List<ExportedAcquisitionInfo> {
        return listExportedAcquisitions()
            .mapNotNull { file ->
                importer.readInfo(file)
            }
    }

    fun getExportsDirectory(): File {
        return File(context.filesDir, "exports")
    }

    /** Changes only the shared ZIP name; the acquisition ID and ZIP contents stay immutable. */
    fun renameExportedAcquisition(file: File, requestedName: String): File {
        val exportsDir = getExportsDirectory().canonicalFile
        require(file.isFile && file.parentFile?.canonicalFile == exportsDir && file.extension.equals("zip", true)) {
            "Select an existing acquisition ZIP"
        }
        val trimmed = requestedName.trim()
        val stem = if (trimmed.endsWith(".zip", ignoreCase = true)) trimmed.dropLast(4) else trimmed
        require(stem.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,95}")) && !stem.endsWith('.')) {
            "Use 1–96 letters, digits, underscores, hyphens or dots; start with a letter or digit"
        }
        val windowsDeviceName = stem.substringBefore('.').uppercase()
        require(windowsDeviceName !in setOf("CON", "PRN", "AUX", "NUL") &&
                !windowsDeviceName.matches(Regex("(?:COM|LPT)[1-9]"))) {
            "This filename is reserved on Windows"
        }
        val destination = File(exportsDir, "$stem.zip")
        if (destination.name == file.name) return file
        require(exportsDir.listFiles().orEmpty().none {
            it.name.equals(destination.name, ignoreCase = true)
        }) { "An export with this filename already exists" }
        return Files.move(file.toPath(), destination.toPath()).toFile()
    }

    fun deleteExportedAcquisition(file: File): Boolean {
        return file.exists() && file.delete()
    }
}
