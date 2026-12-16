package com.oncesnap

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.UUID

object SnapRepository {

    data class SessionInfo(val pin: String, val joinedAt: Long, val isolatedNewSession: Boolean = false)
    data class IncomingSessionSnap(val snapId: String, val keyBase64Url: String)

    private class Reply(val code: Int, val body: String, val etag: String?)

    private fun http(
        method: String,
        base: String,
        path: String,
        body: String? = null,
        headers: Map<String, String> = emptyMap()
    ): Reply {
        val con = URL("${base.trimEnd('/')}/$path.json").openConnection() as HttpURLConnection
        try {
            con.requestMethod = method
            con.connectTimeout = 15000
            con.readTimeout = 30000
            con.useCaches = false
            headers.forEach { (name, value) -> con.setRequestProperty(name, value) }
            if (body != null) {
                con.doOutput = true
                con.setRequestProperty("Content-Type", "application/json")
                con.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = con.responseCode
            val stream = if (code < 400) con.inputStream else con.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code >= 400 && code != 412) throw IllegalStateException("Server error $code: $text")
            return Reply(code, text, con.getHeaderField("ETag"))
        } finally {
            con.disconnect()
        }
    }

    private fun serverTime() = JSONObject().put(".sv", "timestamp")

    // Read, then delete only if nobody else has taken it in between
    private fun takeOnce(base: String, path: String): String {
        val got = http("GET", base, path, headers = mapOf("X-Firebase-ETag" to "true"))
        if (got.body == "null") throw IllegalStateException("Photo already opened or not found")
        val etag = got.etag ?: throw IllegalStateException("Could not lock photo")
        val deleted = http("DELETE", base, path, headers = mapOf("if-match" to etag))
        if (deleted.code == 412) throw IllegalStateException("Photo already opened")
        return JSONObject(got.body).getString("d")
    }

    suspend fun uploadEncryptedSnap(baseUrl: String, cipherBase64: String): String =
        withContext(Dispatchers.IO) {
            // No '-' allowed: the share code is split on the first '-'
            val id = UUID.randomUUID().toString().replace("-", "")
            http("PUT", baseUrl, "oncesnap_snaps/$id", JSONObject().put("d", cipherBase64).toString())
            id
        }

    suspend fun fetchAndBurnSnap(baseUrl: String, snapId: String): String =
        withContext(Dispatchers.IO) {
            require(snapId.all { it.isLetterOrDigit() }) { "Invalid code" }
            takeOnce(baseUrl, "oncesnap_snaps/$snapId")
        }

    suspend fun createLiveSession(baseUrl: String, deviceId: String): SessionInfo =
        withContext(Dispatchers.IO) {
            var pin: String
            do {
                pin = (100000 + SecureRandom().nextInt(900000)).toString()
            } while (http("GET", baseUrl, "oncesnap_sessions/$pin/members").body != "null")
            SessionInfo(pin, addMember(baseUrl, pin, deviceId))
        }

    private fun addMember(base: String, pin: String, deviceId: String): Long =
        http("PUT", base, "oncesnap_sessions/$pin/members/$deviceId", serverTime().toString())
            .body.trim().toLong()

    suspend fun joinLiveSession(baseUrl: String, pin: String, deviceId: String): SessionInfo =
        withContext(Dispatchers.IO) {
            require(pin.length == 6 && pin.all { it.isDigit() }) { "Invalid PIN" }
            val members = http("GET", baseUrl, "oncesnap_sessions/$pin/members").body
            if (members == "null") throw IllegalStateException("Session not found")
            if (JSONObject(members).length() >= 2) {
                createLiveSession(baseUrl, deviceId).copy(isolatedNewSession = true)
            } else {
                SessionInfo(pin, addMember(baseUrl, pin, deviceId))
            }
        }

    suspend fun sendSnapToSession(
        baseUrl: String,
        pin: String,
        senderId: String,
        cipherBase64: String,
        keyBase64Url: String
    ) = withContext(Dispatchers.IO) {
        val id = UUID.randomUUID().toString().replace("-", "")
        val root = "oncesnap_sessions/$pin"
        http("PUT", baseUrl, "$root/data/$id", JSONObject().put("d", cipherBase64).toString())
        val meta = JSONObject().put("s", senderId).put("k", keyBase64Url).put("t", serverTime())
        http("PUT", baseUrl, "$root/meta/$id", meta.toString())
        Unit
    }

    suspend fun pollLatestSessionSnap(
        baseUrl: String,
        pin: String,
        myDeviceId: String,
        joinedAt: Long,
        alreadyHandledIds: Set<String> = emptySet()
    ): IncomingSessionSnap? = withContext(Dispatchers.IO) {
        try {
            val body = http("GET", baseUrl, "oncesnap_sessions/$pin/meta").body
            if (body == "null") return@withContext null
            val all = JSONObject(body)
            val latest = all.keys().asSequence()
                .filter { it !in alreadyHandledIds }
                .filter {
                    val m = all.getJSONObject(it)
                    m.getString("s") != myDeviceId && m.getLong("t") >= joinedAt
                }
                .maxByOrNull { all.getJSONObject(it).getLong("t") }
            latest?.let { IncomingSessionSnap(it, all.getJSONObject(it).getString("k")) }
        } catch (e: Exception) {
            null // network problem: try again on next poll
        }
    }

    suspend fun fetchAndBurnSessionSnap(baseUrl: String, pin: String, snapId: String): String =
        withContext(Dispatchers.IO) {
            val data = takeOnce(baseUrl, "oncesnap_sessions/$pin/data/$snapId")
            http("DELETE", baseUrl, "oncesnap_sessions/$pin/meta/$snapId")
            data
        }
}
