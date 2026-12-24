package it.polito.ppemobile.storage

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class RemoteServerSettings(
    val host: String,
    val port: Int
) {
    val baseUrl: String get() = "http://$host:$port"
}

class AppSettingsStore(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun loadRemoteServer(): RemoteServerSettings = RemoteServerSettings(
        host = preferences.getString(KEY_REMOTE_HOST, DEFAULT_REMOTE_HOST) ?: DEFAULT_REMOTE_HOST,
        port = preferences.getInt(KEY_REMOTE_PORT, DEFAULT_REMOTE_PORT)
    )

    fun loadRemoteServers(): List<RemoteServerSettings> {
        val primary = loadRemoteServer()
        val stored = runCatching {
            val array = JSONArray(preferences.getString(KEY_REMOTE_ENDPOINTS, "[]"))
            (0 until array.length()).mapNotNull { index ->
                val value = array.optJSONObject(index) ?: return@mapNotNull null
                val host = value.optString("host").trim()
                val port = value.optInt("port")
                if (host.isBlank() || port !in 1..65535) null else RemoteServerSettings(host, port)
            }
        }.getOrDefault(emptyList())
        return (listOf(primary) + stored).distinct()
    }

    fun saveRemoteServer(host: String, port: Int) {
        require(host.isNotBlank()) { "Server host cannot be empty" }
        require(port in 1..65535) { "Server port must be between 1 and 65535" }
        val endpoints = (loadRemoteServers() + RemoteServerSettings(host.trim(), port)).distinct()
        preferences.edit()
            .putString(KEY_REMOTE_HOST, host.trim())
            .putInt(KEY_REMOTE_PORT, port)
            .putString(KEY_REMOTE_ENDPOINTS, JSONArray(endpoints.map { endpoint ->
                JSONObject().put("host", endpoint.host).put("port", endpoint.port)
            }).toString())
            .apply()
    }

    fun removeRemoteServer(endpoint: RemoteServerSettings) {
        val remaining = loadRemoteServers().filterNot { it == endpoint }
        val primary = remaining.firstOrNull() ?: RemoteServerSettings(DEFAULT_REMOTE_HOST, DEFAULT_REMOTE_PORT)
        preferences.edit()
            .putString(KEY_REMOTE_HOST, primary.host)
            .putInt(KEY_REMOTE_PORT, primary.port)
            .putString(KEY_REMOTE_ENDPOINTS, JSONArray(remaining.map { value ->
                JSONObject().put("host", value.host).put("port", value.port)
            }).toString())
            .apply()
    }

    private companion object {
        const val PREFERENCES_NAME = "app_settings"
        const val KEY_REMOTE_HOST = "remote_host"
        const val KEY_REMOTE_PORT = "remote_port"
        const val KEY_REMOTE_ENDPOINTS = "remote_endpoints"
        const val DEFAULT_REMOTE_HOST = "192.168.2.126"
        const val DEFAULT_REMOTE_PORT = 8081
    }
}
