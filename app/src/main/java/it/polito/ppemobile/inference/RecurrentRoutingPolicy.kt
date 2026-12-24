package it.polito.ppemobile.inference

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.math.tanh

/** Frozen SB3 MlpLstmPolicy actor, with train-only VecNormalize observation statistics.
 * The critic and reward normalization are intentionally absent from inference.
 * One instance belongs to one acquisition; [reset] clears the recurrent state.
 */
class RecurrentRoutingPolicy private constructor(private val config: JSONObject) {
    data class Decision(val remoteProbability: Double, val remote: Boolean)

    val checkpointSha256: String = config.getString("checkpoint_sha256")
    val normalizerSha256: String = config.getString("normalizer_sha256")
    val featureNames: List<String> = config.getJSONArray("features").asStrings()

    private val mean = config.getJSONArray("obs_mean").asVector()
    private val variance = config.getJSONArray("obs_var").asVector()
    private val epsilon = config.getDouble("obs_epsilon")
    private val clip = config.getDouble("obs_clip")
    private val weights = config.getJSONObject("weights")
    private val inputWeights = weights.getJSONArray("lstm_actor.weight_ih_l0").asMatrix()
    private val recurrentWeights = weights.getJSONArray("lstm_actor.weight_hh_l0").asMatrix()
    private val inputBias = weights.getJSONArray("lstm_actor.bias_ih_l0").asVector()
    private val recurrentBias = weights.getJSONArray("lstm_actor.bias_hh_l0").asVector()
    private val mlpWeights = weights.getJSONArray("mlp_extractor.policy_net.0.weight").asMatrix()
    private val mlpBias = weights.getJSONArray("mlp_extractor.policy_net.0.bias").asVector()
    private val actionWeights = weights.getJSONArray("action_net.weight").asMatrix()
    private val actionBias = weights.getJSONArray("action_net.bias").asVector()
    private val hidden = DoubleArray(32)
    private val cell = DoubleArray(32)

    init {
        require(featureNames.size == 21 && mean.size == 21 && variance.size == 21)
        require(inputWeights.size == 128 && inputWeights.all { it.size == 21 })
        require(recurrentWeights.size == 128 && recurrentWeights.all { it.size == 32 })
        require(mlpWeights.size == 32 && mlpWeights.all { it.size == 32 })
        require(actionWeights.size == 2 && actionWeights.all { it.size == 32 })
    }

    fun reset() {
        hidden.fill(0.0)
        cell.fill(0.0)
    }

    @Synchronized fun decide(raw: DoubleArray): Decision {
        require(raw.size == 21 && raw.all { it.isFinite() }) { "Expected 21 finite observations" }
        val input = DoubleArray(21) { i ->
            ((raw[i] - mean[i]) / sqrt(variance[i] + epsilon)).coerceIn(-clip, clip)
        }
        // PyTorch LSTM gate order is input, forget, candidate, output.
        val gates = DoubleArray(128) { row ->
            inputBias[row] + recurrentBias[row] +
                dot(inputWeights[row], input) + dot(recurrentWeights[row], hidden)
        }
        for (i in 0 until 32) {
            val inputGate = sigmoid(gates[i])
            val forgetGate = sigmoid(gates[32 + i])
            val candidate = tanh(gates[64 + i])
            val outputGate = sigmoid(gates[96 + i])
            cell[i] = forgetGate * cell[i] + inputGate * candidate
            hidden[i] = outputGate * tanh(cell[i])
        }
        val latent = DoubleArray(32) { i -> tanh(dot(mlpWeights[i], hidden) + mlpBias[i]) }
        val localLogit = dot(actionWeights[0], latent) + actionBias[0]
        val remoteLogit = dot(actionWeights[1], latent) + actionBias[1]
        val probability = sigmoid(remoteLogit - localLogit)
        return Decision(probability, probability >= 0.5)
    }

    private fun dot(a: DoubleArray, b: DoubleArray): Double {
        var result = 0.0
        for (i in a.indices) result += a[i] * b[i]
        return result
    }

    private fun sigmoid(x: Double): Double = if (x >= 0) 1.0 / (1.0 + exp(-x))
        else { val e = exp(x); e / (1.0 + e) }

    companion object {
        const val ASSET = "policy/ppe_recurrent_ppo_21f_seed10_price004.json"

        fun load(context: Context): RecurrentRoutingPolicy =
            RecurrentRoutingPolicy(JSONObject(context.assets.open(ASSET).bufferedReader().use { it.readText() }))
    }
}

private fun JSONArray.asVector() = DoubleArray(length()) { getDouble(it) }
private fun JSONArray.asMatrix() = Array(length()) { getJSONArray(it).asVector() }
private fun JSONArray.asStrings() = List(length()) { getString(it) }
