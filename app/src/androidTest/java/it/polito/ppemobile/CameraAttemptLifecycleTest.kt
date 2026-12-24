package it.polito.ppemobile

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.platform.app.InstrumentationRegistry
import it.polito.ppemobile.models.AcquisitionConfig
import it.polito.ppemobile.models.enums.OffloadingStrategy
import it.polito.ppemobile.models.enums.Runtime
import it.polito.ppemobile.models.enums.AcquisitionState
import it.polito.ppemobile.ui.screens.AcquisitionScreen
import it.polito.ppemobile.ui.viewmodel.AcquisitionViewModel
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Real CameraX + ViewModel + HTTP + export; the loopback responder is NOT a YOLO benchmark. */
class CameraAttemptLifecycleTest {
    @get:Rule val compose = createComposeRule()

    @Test fun cameraErrorsStopAndRestartHaveOneTerminalRecordPerAttempt() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = ViewModelStore()
        val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val count = AtomicInteger()
        val hash = "b".repeat(64)
        val model = "diagnostic-camera-fixture"
        val accepting = thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching { socket.use {
                        socket.soTimeout = 5000
                        val input = socket.getInputStream().buffered()
                        fun line(): String {
                            val text = StringBuilder()
                            while (true) { val value = input.read(); if (value == -1 || value == 10) break; if (value != 13) text.append(value.toChar()) }
                            return text.toString()
                        }
                        var length = 0
                        while (true) { val header = line(); if (header.isEmpty()) break
                            if (header.startsWith("Content-Length:", true)) length = header.substringAfter(':').trim().toInt()
                        }
                        val bytes = ByteArray(length)
                        var offset = 0
                        while (offset < length) { val read = input.read(bytes, offset, length - offset); if (read < 0) error("incomplete body"); offset += read }
                        val frameId = Regex("\"frameId\":\"([^\"]+)\"").find(bytes.toString(Charsets.ISO_8859_1))!!.groupValues[1]
                        val request = count.incrementAndGet()
                        Thread.sleep(if (request == 3 || request == 4) 6500 else 150)
                        val body = if (request == 2) """{"error":{"code":"BUSY","message":"diagnostic HTTP failure"}}""" else
                            """{"apiVersion":"1.0","frameId":"$frameId","detections":[],"image":{"width":1080,"height":1920},"model":{"modelId":"$model","modelVersion":"1","modelSha256":"$hash","device":"diagnostic","inputSize":640},"timing":{"queueMs":0,"decodeMs":0,"preprocessMs":0,"inferenceMs":1,"postprocessMs":0,"totalServerMs":1},"serverReceiveTimestampMs":1,"serverCompleteTimestampMs":2}"""
                        val payload = body.toByteArray()
                        val status = if (request == 2) 503 else 200
                        socket.getOutputStream().write("HTTP/1.1 $status Test\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n".toByteArray() + payload)
                    } }
                }
            }
        }
        lateinit var vm: AcquisitionViewModel
        try {
            compose.runOnUiThread {
                vm = ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory.getInstance(context.applicationContext as Application))[AcquisitionViewModel::class.java]
            }
            val config = AcquisitionConfig.default().copy(offloadingStrategy = OffloadingStrategy.ALWAYS_OFFLOAD,
                runtime = Runtime.REMOTE_SERVER, remoteHost = "127.0.0.1", remotePort = server.localPort,
                remoteModelId = model, remoteModelVersion = "1", remoteModelSha256 = hash,
                countdownSeconds = 2, durationSeconds = null)
            compose.setContent { AcquisitionScreen(config, viewModel = vm) }
            compose.onNodeWithText("Start").performClick()
            assertEquals(AcquisitionState.COUNTDOWN, vm.acquisitionState)
            Thread.sleep(500)
            assertEquals(0, count.get())
            assertNull(vm.currentAcquisition)
            runCatching {
                compose.waitUntil(45000) { vm.frameCounter >= 1 && vm.failedFrameCounter >= 2 && count.get() >= 4 }
            }.getOrElse { failure ->
                fail("Camera fixture did not reach four requests: state=${vm.acquisitionState}, " +
                    "success=${vm.frameCounter}, failed=${vm.failedFrameCounter}, requests=${count.get()}, " +
                    "error=${vm.inferenceError}; ${failure.message}")
            }
            compose.onNodeWithText("Stop").performClick()
            val firstId = vm.currentAcquisition!!.acquisitionId
            fun rows(id: String) = File(context.filesDir, "exports/$id/frames.jsonl").readLines().map(::JSONObject)
            compose.waitUntil(15000) { !vm.exportInProgress && File(context.filesDir, "exports/$firstId/frames.jsonl").isFile }
            val firstRows = rows(firstId)
            assertEquals(listOf("SUCCESS", "ERROR", "TIMEOUT", "CANCELLED"), firstRows.map { it.getString("outcome") })
            assertEquals("SOCKET_TIMEOUT", firstRows[2].getJSONObject("failure").getString("code"))
            assertEquals(503, firstRows[1].getJSONObject("failure").getInt("httpStatus"))
            compose.onNodeWithText("Start").performClick()
            compose.waitUntil(15000) { vm.frameCounter >= 2 }
            Thread.sleep(7000) // Let the preceding session's socket timeout/late response finish.
            compose.onNodeWithText("Stop").performClick()
            val secondId = vm.currentAcquisition!!.acquisitionId
            compose.waitUntil(15000) { !vm.exportInProgress && File(context.filesDir, "exports/$secondId/frames.jsonl").isFile }
            assertNotEquals(firstId, secondId)
            val secondRows = rows(secondId)
            assertEquals(4, rows(firstId).size)
            assertTrue(secondRows.none { it.getString("outcome") in setOf("ERROR", "TIMEOUT") })
            for ((index, row) in secondRows.withIndex()) assertEquals("frame_${index.toString().padStart(6, '0')}", row.getString("frameId"))
            val folder = File(context.filesDir, "diagnostics").apply { mkdirs() }
            File(folder, "camera_attempt_lifecycle.json").writeText(JSONObject().put("fixture", "loopback-not-YOLO")
                .put("firstAcquisition", firstId).put("secondAcquisition", secondId).toString(2))
        } finally {
            compose.runOnUiThread { store.clear() }
            server.close()
            accepting.join(2000)
        }
    }
}
