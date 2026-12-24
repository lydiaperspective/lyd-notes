package com.lyd.notes

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI

data class ServerStatus(val setupRequired: Boolean, val registrationEnabled: Boolean)
data class User(val username: String, val role: String)
data class Note(val id: String, val title: String, val body: String, val version: Int, val updatedAt: Long)
data class Session(val user: User, val token: String)

class ApiException(val status: Int, message: String) : Exception(message)

fun normalizeAddress(input: String): String {
    val raw = input.trim()
    val uri = runCatching { URI(if (raw.contains("://")) raw else "http://$raw") }
        .getOrElse { throw IllegalArgumentException("Enter a valid server address, including its port if needed.") }
    require(uri.scheme in listOf("http", "https") && uri.host != null && uri.userInfo == null &&
        uri.rawQuery == null && uri.rawFragment == null && uri.rawPath in listOf("", "/") &&
        (uri.port == -1 || uri.port in 1..65535)) {
        "Use an HTTP or HTTPS server address without a path, such as http://192.168.1.10:8080."
    }
    return URI(uri.scheme, null, uri.host, uri.port, null, null, null).toString()
}

class Api(private val address: String, private val token: String? = null) {
    private suspend fun request(path: String, method: String = "GET", data: JSONObject? = null): JSONObject =
        withContext(Dispatchers.IO) {
            val connection = (URI(address + "/api" + path).toURL().openConnection() as HttpURLConnection)
            try {
                connection.requestMethod = method
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 8000
                connection.readTimeout = 15000
                connection.setRequestProperty("Accept", "application/json")
                connection.setRequestProperty("X-Lyd-Client", "android")
                token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
                if (data != null) {
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json")
                    val bytes = data.toString().toByteArray(Charsets.UTF_8)
                    connection.setFixedLengthStreamingMode(bytes.size)
                    connection.outputStream.use { it.write(bytes) }
                }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                val json = runCatching { JSONObject(body) }.getOrElse {
                    throw ApiException(code, "The address did not return a LYD Notes response.")
                }
                if (code !in 200..299) throw ApiException(code, json.optString("error", "Request failed ($code)."))
                json
            } finally { connection.disconnect() }
        }

    suspend fun status(): ServerStatus {
        val json = request("/status")
        require(json.optString("service") == "lyd-notes" && json.optInt("api_version") == 1) {
            "This is not a compatible LYD Notes server."
        }
        return ServerStatus(json.getBoolean("setup_required"), json.getBoolean("registration_enabled"))
    }
    suspend fun authenticate(mode: String, name: String, password: String): Session {
        val json = request("/auth/$mode", "POST", JSONObject().put("username", name.trim()).put("password", password))
        return Session(user(json.getJSONObject("user")), json.getString("token"))
    }
    suspend fun me(): User = user(request("/me").getJSONObject("user"))
    suspend fun notes(): List<Note> {
        val array = request("/notes").getJSONArray("notes")
        return List(array.length()) { note(array.getJSONObject(it)) }
    }
    suspend fun save(existing: Note?, title: String, body: String): Note {
        val data = JSONObject().put("title", title).put("body", body).put("version", existing?.version ?: 0)
        return note(request(if (existing == null) "/notes" else "/notes/${existing.id}",
            if (existing == null) "POST" else "PUT", data))
    }
    suspend fun delete(note: Note) {
        request("/notes/${note.id}", "DELETE", JSONObject().put("version", note.version))
    }
    suspend fun logout() { request("/auth/logout", "POST", JSONObject()) }

    private fun user(json: JSONObject) = User(json.getString("username"), json.getString("role"))
    private fun note(json: JSONObject) = Note(json.getString("id"),json.getString("title"),json.getString("body"),
        json.getInt("version"),json.getLong("updated_at"))
}
