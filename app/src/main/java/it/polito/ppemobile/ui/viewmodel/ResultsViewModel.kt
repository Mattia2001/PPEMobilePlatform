package it.polito.ppemobile.ui.viewmodel

import android.app.Application
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import it.polito.ppemobile.storage.ExportedAcquisitionInfo
import it.polito.ppemobile.storage.StorageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ResultsViewModel(application: Application) : AndroidViewModel(application) {

    private val storageManager = StorageManager(application.applicationContext)

    val exportedAcquisitions = mutableStateListOf<ExportedAcquisitionInfo>()
    var isLoading by mutableStateOf(false)
        private set
    var renameError by mutableStateOf<String?>(null)
        private set

    fun loadExports() {
        viewModelScope.launch {
            isLoading = true
            try {
                val exports = withContext(Dispatchers.IO) {
                    storageManager.recoverInterruptedAcquisitions()
                    storageManager.listExportedAcquisitionInfo()
                }
                exportedAcquisitions.clear()
                exportedAcquisitions.addAll(exports)
            } finally {
                isLoading = false
            }
        }
    }

    fun deleteExport(acquisitionInfo: ExportedAcquisitionInfo) {
        storageManager.deleteExportedAcquisition(acquisitionInfo.file)
        loadExports()
    }

    fun renameExport(acquisitionInfo: ExportedAcquisitionInfo, requestedName: String) {
        viewModelScope.launch {
            renameError = null
            val result = withContext(Dispatchers.IO) {
                runCatching { storageManager.renameExportedAcquisition(acquisitionInfo.file, requestedName) }
            }
            if (result.isSuccess) {
                loadExports()
            } else {
                renameError = result.exceptionOrNull()?.message ?: "Could not rename the export"
            }
        }
    }
}
