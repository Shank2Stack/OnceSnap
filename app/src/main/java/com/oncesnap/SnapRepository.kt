package com.oncesnap

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

object SnapRepository {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private const val ID_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private const val PIN_CHARS = "0123456789"

    data class SessionJoinResult(
        val pin: String,
        val joinedAt: Long,
        val isolatedNewSession: Boolean
    )

    data class IncomingSessionSnap(
        val snapId: String,
        val keyBase64Url: String,
        val timestamp: Long
    )

    private fun generateSnapId(): String {
        val rnd = SecureRandom()
        return buildString(8) {
            repeat(8) { append(ID_CHARS[rnd.nextInt(ID_CHARS.length)]) }
        }
    }

    fun generateSessionPin(): String {
        val rnd = SecureRandom()
        return buildString(6) {
            repeat(6) { append(PIN_CHARS[rnd.nextInt(PIN_CHARS.length)]) }
        }
    }

    // =========================================================================
    // 1. DIRECT ONE-TIME SNAP (Code / WhatsApp Link)
    // =========================================================================
    suspend fun uploadEncryptedSnap(baseUrl: String, cipherBase64: String): String =
        withContext(Dispatchers.IO) {
            val snapId = generateSnapId()
            val payload = JSONObject().apply {
                put("d", cipherBase64)
                put("t", System.currentTimeMillis())
            }.toString()

            val request = Request.Builder()
                .url("$baseUrl/snaps/$snapId.json")
                .put(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IllegalStateException("Upload failed (HTTP ${response.code}). Publish Firebase Rules first.")
                }
            }
            snapId
        }

    suspend fun fetchAndBurnSnap(baseUrl: String, snapId: String): String =
        withContext(Dispatchers.IO) {
            val url = "$baseUrl/snaps/$snapId.json"

            val getRequest = Request.Builder().url(url).get().build()
            val bodyText = client.newCall(getRequest).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IllegalStateException("Server error (HTTP ${response.code}).")
                }
                response.body?.string().orEmpty().trim()
            }

            if (bodyText.isEmpty() || bodyText == "null") {
                throw IllegalStateException("Snap already viewed or expired.")
            }

            // Delete immediately from server before showing to viewer
            val deleteRequest = Request.Builder().url(url).delete().build()
            client.newCall(deleteRequest).execute().close()

            val json = JSONObject(bodyText)
            val cipherBase64 = json.optString("d", "")
            if (cipherBase64.isEmpty()) {
                throw IllegalStateException("Snap data is empty.")
            }
            cipherBase64
        }

    // =========================================================================
    // 2. PRIVATE LIVE SESSION (Strict Mid-Session Isolation)
    // =========================================================================
    suspend fun createLiveSession(baseUrl: String, deviceId: String): SessionJoinResult =
        withContext(Dispatchers.IO) {
            val pin = generateSessionPin()
            val now = System.currentTimeMillis()
            val meta = JSONObject().apply {
                put("hostId", deviceId)
                put("guestId", "")
                put("createdAt", now)
            }.toString()

            val req = Request.Builder()
                .url("$baseUrl/sessions/$pin/meta.json")
                .put(meta.toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Could not create session (HTTP ${resp.code}).")
                }
            }
            SessionJoinResult(pin = pin, joinedAt = now, isolatedNewSession = false)
        }

    suspend fun joinLiveSession(
        baseUrl: String,
        requestedPin: String,
        deviceId: String
    ): SessionJoinResult = withContext(Dispatchers.IO) {
        val metaUrl = "$baseUrl/sessions/$requestedPin/meta.json"
        val getReq = Request.Builder().url(metaUrl).get().build()
        val body = client.newCall(getReq).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Session check failed (HTTP ${resp.code}).")
            }
            resp.body?.string().orEmpty().trim()
        }

        val now = System.currentTimeMillis()

        // If session doesn't exist yet, initialize it cleanly at `now`
        if (body.isEmpty() || body == "null") {
            val meta = JSONObject().apply {
                put("hostId", deviceId)
                put("guestId", "")
                put("createdAt", now)
            }.toString()
            val putReq = Request.Builder()
                .url(metaUrl)
                .put(meta.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(putReq).execute().close()
            return@withContext SessionJoinResult(requestedPin, now, isolatedNewSession = false)
        }

        val json = JSONObject(body)
        val hostId = json.optString("hostId", "")
        val guestId = json.optString("guestId", "")

        // If a 3rd person/device logs into an already active 2-person session mid-session,
        // isolate them into a fresh blank session so past photos are 100% invisible!
        if (hostId.isNotEmpty() && guestId.isNotEmpty() &&
            deviceId != hostId && deviceId != guestId
        ) {
            val isolated = createLiveSession(baseUrl, deviceId)
            return@withContext isolated.copy(isolatedNewSession = true)
        }

        // Bind this device as the guest if slot is free
        if (hostId != deviceId && guestId.isEmpty()) {
            val patch = JSONObject().apply {
                put("guestId", deviceId)
                put("guestJoinedAt", now)
            }.toString()
            val patchReq = Request.Builder()
                .url(metaUrl)
                .patch(patch.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(patchReq).execute().close()
        }

        // Record exact join timestamp so ANY snap sent prior to this moment is ignored!
        SessionJoinResult(pin = requestedPin, joinedAt = now, isolatedNewSession = false)
    }

    suspend fun sendSnapToSession(
        baseUrl: String,
        pin: String,
        senderId: String,
        cipherBase64: String,
        keyBase64Url: String
    ): String = withContext(Dispatchers.IO) {
        val snapId = generateSnapId()
        val payload = JSONObject().apply {
            put("d", cipherBase64)
            put("k", keyBase64Url)
            put("s", senderId)
            put("t", System.currentTimeMillis())
        }.toString()

        val req = Request.Builder()
            .url("$baseUrl/sessions/$pin/snaps/$snapId.json")
            .put(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Session send failed (HTTP ${resp.code}).")
            }
        }
        snapId
    }

    suspend fun pollLatestSessionSnap(
        baseUrl: String,
        pin: String,
        myDeviceId: String,
        joinedAt: Long
    ): IncomingSessionSnap? = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$baseUrl/sessions/$pin/snaps.json")
            .get()
            .build()

        val body = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@withContext null
            resp.body?.string().orEmpty().trim()
        }

        if (body.isEmpty() || body == "null") return@withContext null

        val root = JSONObject(body)
        val keys = root.keys()
        var newest: IncomingSessionSnap? = null

        while (keys.hasNext()) {
            val snapId = keys.next()
            val item = root.optJSONObject(snapId) ?: continue
            val sender = item.optString("s", "")
            val ts = item.optLong("t", 0L)
            val key = item.optString("k", "")

            // Ignore our own sent snaps AND strictly ignore anything sent BEFORE we joined!
            if (sender != myDeviceId && ts >= joinedAt && key.isNotEmpty()) {
                if (newest == null || ts > newest!!.timestamp) {
                    newest = IncomingSessionSnap(snapId, key, ts)
                }
            }
        }
        newest
    }

    suspend fun fetchAndBurnSessionSnap(
        baseUrl: String,
        pin: String,
        snapId: String
    ): String = withContext(Dispatchers.IO) {
        val url = "$baseUrl/sessions/$pin/snaps/$snapId.json"
        val getReq = Request.Builder().url(url).get().build()
        val body = client.newCall(getReq).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Server error (HTTP ${resp.code}).")
            }
            resp.body?.string().orEmpty().trim()
        }

        if (body.isEmpty() || body == "null") {
            throw IllegalStateException("Photo already viewed or deleted.")
        }

        // Delete immediately from Firebase upon opening
        val delReq = Request.Builder().url(url).delete().build()
        client.newCall(delReq).execute().close()

        val json = JSONObject(body)
        val cipherBase64 = json.optString("d", "")
        if (cipherBase64.isEmpty()) {
            throw IllegalStateException("Empty photo data.")
        }
        cipherBase64
    }
}
