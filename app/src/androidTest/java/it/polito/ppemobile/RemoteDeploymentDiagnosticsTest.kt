package it.polito.ppemobile

import androidx.test.platform.app.InstrumentationRegistry
import it.polito.ppemobile.remote.RemoteInferenceClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import java.io.File

/** Read-only deployment snapshot. Reachability is reported, not asserted as a unit-test property. */
class RemoteDeploymentDiagnosticsTest {
    @Test fun snapshotPrivateEndpoints() {
        val rows = JSONArray()
        for (port in 8081..8085) {
            val row = JSONObject().put("port", port)
            runCatching { RemoteInferenceClient("http://192.168.2.126:$port", 3000, 3000).status() }
                .onSuccess {
                    row.put("ready", it.ready).put("modelId", it.modelId)
                        .put("inputSize", it.inputSize).put("modelSha256", it.modelSha256)
                }.onFailure { row.put("error", it.message ?: it.javaClass.simpleName) }
            rows.put(row)
        }
        val folder = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "diagnostics").apply { mkdirs() }
        File(folder, "remote_deployments.json").writeText(rows.toString(2))
    }
}
