package it.polito.ppemobile

import androidx.test.platform.app.InstrumentationRegistry
import it.polito.ppemobile.inference.RecurrentRoutingPolicy
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test

class RecurrentRoutingPolicyParityTest {
    @Test fun frozenActorMatchesPythonGoldenSequence() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val policy = RecurrentRoutingPolicy.load(context)
        val golden = JSONArray(context.assets.open(
            "policy/ppe_recurrent_ppo_21f_seed10_golden.json").bufferedReader().use { it.readText() })
        policy.reset()
        for (i in 0 until golden.length()) {
            val sample = golden.getJSONObject(i)
            val rawJson = sample.getJSONArray("raw")
            val raw = DoubleArray(rawJson.length()) { rawJson.getDouble(it) }
            val actual = policy.decide(raw)
            assertEquals("P(REMOTE) at recurrent step $i", sample.getDouble("p_remote"),
                actual.remoteProbability, 1e-4)
            assertEquals("Route at recurrent step $i", sample.getInt("action") == 1,
                actual.remote)
        }
    }
}
