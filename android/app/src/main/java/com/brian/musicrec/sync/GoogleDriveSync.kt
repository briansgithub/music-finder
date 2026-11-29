package com.brian.musicrec.sync

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.brian.musicrec.core.DebugLog
import com.brian.musicrec.core.engine.ArchiveExporter
import com.brian.musicrec.core.engine.LocalEngine
import com.brian.musicrec.core.engine.SyncSnapshot
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.tasks.await
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Cross-device Google Profile Sync using Google Drive's private, hidden `appDataFolder`.
 *
 *  - Scopes: ONLY `drive.appdata` + `userinfo.email` (never touches personal Drive files or YouTube).
 *  - Performs conflict-free two-way merge before uploading `musicfinder_sync_v1.json.gz`,
 *    so ratings, learned weights, manual seeds, Friends mode profiles, video corrections,
 *    and settings stay consistent across all your Android devices.
 */
object GoogleDriveSync {
    private const val SCOPE_DRIVE_APPDATA = "https://www.googleapis.com/auth/drive.appdata"
    private const val SCOPE_DRIVE_FILE = "https://www.googleapis.com/auth/drive.file"
    private const val SCOPE_EMAIL = "https://www.googleapis.com/auth/userinfo.email"
    private const val FILE_NAME = "musicfinder_sync_v1.json.gz"
    private const val VISIBLE_FOLDER_NAME = "Music Finder"
    private const val VISIBLE_SNAPSHOTS_FOLDER = "Monthly_Snapshots"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()

    sealed class AuthResult {
        data class Authorized(val accessToken: String) : AuthResult()
        data class NeedsResolution(val pendingIntent: PendingIntent) : AuthResult()
        data class Failed(val message: String, val needsCloudSetup: Boolean = false) : AuthResult()
    }

    data class SyncOutcome(
        val email: String,
        val merged: SyncSnapshot.MergeSummary?,
        val uploadedBytes: Int,
        val syncedAtMs: Long,
    )

    private fun buildAuthRequest(includeVisibleDrive: Boolean = false): AuthorizationRequest {
        val scopes = ArrayList<Scope>().apply {
            add(Scope(SCOPE_DRIVE_APPDATA))
            add(Scope(SCOPE_EMAIL))
            if (includeVisibleDrive) add(Scope(SCOPE_DRIVE_FILE))
        }
        return AuthorizationRequest.builder().setRequestedScopes(scopes).build()
    }

    /** Request an OAuth access token for Google Drive `appDataFolder` (and optionally narrow `drive.file`). */
    suspend fun authorize(context: Context, includeVisibleDrive: Boolean = false): AuthResult = try {
        val result = Identity.getAuthorizationClient(context)
            .authorize(buildAuthRequest(includeVisibleDrive))
            .await()
        val pi = result.pendingIntent
        val token = result.accessToken
        when {
            result.hasResolution() && pi != null -> AuthResult.NeedsResolution(pi)
            !token.isNullOrBlank() -> AuthResult.Authorized(token)
            else -> AuthResult.Failed("Google authorization returned no access token.")
        }
    } catch (e: Exception) {
        val msg = e.message.orEmpty()
        val setup = "10:" in msg || "DEVELOPER_ERROR" in msg || "28444" in msg || "client" in msg.lowercase()
        DebugLog.error("GoogleDriveSync.authorize failed", e)
        AuthResult.Failed(
            if (setup) {
                "Google Cloud OAuth Android Client ID not registered for this package/SHA-1 yet ($msg)."
            } else {
                "Google Sign-In failed: $msg"
            },
            needsCloudSetup = setup,
        )
    }

    /** Extract access token after the user completes the Google consent dialog. */
    fun parseResolutionIntent(context: Context, data: Intent?): AuthResult = try {
        if (data == null) {
            AuthResult.Failed("Google sign-in cancelled.")
        } else {
            val res = Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data)
            val token = res.accessToken
            if (!token.isNullOrBlank()) AuthResult.Authorized(token)
            else AuthResult.Failed("No access token granted.")
        }
    } catch (e: Exception) {
        DebugLog.error("GoogleDriveSync.parseResolutionIntent failed", e)
        AuthResult.Failed("Google authorization failed: ${e.message}")
    }

    /** Full two-way sync: download remote snapshot → merge locally → upload merged snapshot. */
    fun syncNow(
        accessToken: String,
        engine: LocalEngine,
        localSettings: Map<String, String>,
        settingsUpdatedAt: Double,
    ): SyncOutcome {
        val email = fetchUserEmail(accessToken).orEmpty()
        val existingId = findRemoteFileId(accessToken)
        var merged: SyncSnapshot.MergeSummary? = null

        if (existingId != null) {
            val remoteBytes = downloadFile(accessToken, existingId)
            if (remoteBytes != null && remoteBytes.isNotEmpty()) {
                val remoteJson = gunzipOrUtf8(remoteBytes)
                if (SyncSnapshot.isSyncSnapshot(remoteJson)) {
                    merged = engine.mergeSyncSnapshot(remoteJson)
                }
            }
        }

        val mergedJson = engine.exportSyncSnapshot(localSettings, settingsUpdatedAt)
        val payloadGz = gzip(mergedJson)
        if (existingId != null) {
            updateFile(accessToken, existingId, payloadGz)
        } else {
            createFile(accessToken, FILE_NAME, payloadGz, "appDataFolder")
        }

        // Rolling immutable monthly checkpoint inside appDataFolder (posterity safeguard, zero extra scopes!)
        val ym = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM"))
        if (engine.store.meta("drive_checkpoint_ym") != ym) {
            runCatching {
                val cpName = "musicfinder_checkpoint_$ym.json.gz"
                if (findRemoteFileId(accessToken, cpName) == null) {
                    createFile(accessToken, cpName, payloadGz, "appDataFolder")
                }
                engine.store.setMeta("drive_checkpoint_ym", ym)
                DebugLog.info("Google Drive monthly checkpoint verified: $cpName")
            }.onFailure { DebugLog.error("Monthly checkpoint failed (non-fatal)", it) }
        }

        val nowMs = System.currentTimeMillis()
        DebugLog.info("Google Drive sync complete ($email): merged=${merged ?: "initial upload"}, uploaded=${payloadGz.size} B")
        return SyncOutcome(email, merged, payloadGz.size, nowMs)
    }

    /**
     * Maintain a human-visible posterity folder `My Drive/Music Finder/` (using narrow `drive.file` scope —
     * only ever touches files created by Music Finder): live CSVs, full profile JSON, and monthly snapshots.
     */
    fun backupVisiblePosterityFolder(
        accessToken: String,
        engine: LocalEngine,
        localSettings: Map<String, String>,
        settingsUpdatedAt: Double,
    ): String {
        val rootId = findOrCreateVisibleFolder(accessToken, VISIBLE_FOLDER_NAME, parentId = null)
        val snapFolderId = findOrCreateVisibleFolder(accessToken, VISIBLE_SNAPSHOTS_FOLDER, parentId = rootId)
        val likedCsv = ArchiveExporter.exportCsv(engine.store, "liked_and_loved")
        val friendsCsv = ArchiveExporter.exportCsv(engine.store, "friends")
        val fullJson = engine.exportSyncSnapshot(localSettings, settingsUpdatedAt)

        upsertVisibleFile(accessToken, rootId, "Liked_and_Loved_Songs.csv", "text/csv", likedCsv.toByteArray(Charsets.UTF_8))
        upsertVisibleFile(accessToken, rootId, "Friends_Songs.csv", "text/csv", friendsCsv.toByteArray(Charsets.UTF_8))
        upsertVisibleFile(accessToken, rootId, "Full_Profile_Backup.json", "application/json", fullJson.toByteArray(Charsets.UTF_8))

        val ym = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM"))
        val cpName = "musicfinder-$ym.json.gz"
        if (findVisibleFileId(accessToken, snapFolderId, cpName) == null) {
            createVisibleFile(accessToken, snapFolderId, cpName, "application/gzip", gzip(fullJson))
        }
        DebugLog.info("Visible Google Drive posterity backup updated in My Drive/$VISIBLE_FOLDER_NAME")
        return "Backed up CSVs + full profile to My Drive/$VISIBLE_FOLDER_NAME"
    }

    private fun findOrCreateVisibleFolder(token: String, name: String, parentId: String?): String {
        val parentClause = if (parentId != null) "'$parentId' in parents and " else "'root' in parents and "
        val q = "${parentClause}name='$name' and mimeType='application/vnd.google-apps.folder' and trashed=false"
        val url = "https://www.googleapis.com/drive/v3/files?fields=files(id,name)&pageSize=5&q=${java.net.URLEncoder.encode(q, "UTF-8")}"
        val req = Request.Builder().url(url).header("Authorization", "Bearer $token").get().build()
        http.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (res.isSuccessful) {
                val files = json.parseToJsonElement(body).jsonObject["files"] as? JsonArray
                val id = (files?.firstOrNull() as? JsonObject)?.get("id")?.let { (it as? JsonPrimitive)?.contentOrNull }
                if (!id.isNullOrBlank()) return id
            }
        }
        val parents = if (parentId != null) ""","parents":["$parentId"]""" else ""
        val meta = """{"name":"$name","mimeType":"application/vnd.google-apps.folder"$parents}"""
        val createReq = Request.Builder()
            .url("https://www.googleapis.com/drive/v3/files")
            .header("Authorization", "Bearer $token")
            .post(meta.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        http.newCall(createReq).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) error("Drive folder create HTTP ${res.code}: $body")
            return (json.parseToJsonElement(body).jsonObject["id"] as? JsonPrimitive)?.contentOrNull
                ?: error("Missing created folder id")
        }
    }

    private fun findVisibleFileId(token: String, parentId: String, name: String): String? {
        val q = "'$parentId' in parents and name='$name' and trashed=false"
        val url = "https://www.googleapis.com/drive/v3/files?fields=files(id,name)&pageSize=5&q=${java.net.URLEncoder.encode(q, "UTF-8")}"
        val req = Request.Builder().url(url).header("Authorization", "Bearer $token").get().build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return null
            val files = json.parseToJsonElement(res.body?.string().orEmpty()).jsonObject["files"] as? JsonArray ?: return null
            return (files.firstOrNull() as? JsonObject)?.get("id")?.let { (it as? JsonPrimitive)?.contentOrNull }
        }
    }

    private fun upsertVisibleFile(token: String, parentId: String, name: String, mime: String, bytes: ByteArray) {
        val existing = findVisibleFileId(token, parentId, name)
        if (existing != null) {
            val req = Request.Builder()
                .url("https://www.googleapis.com/upload/drive/v3/files/$existing?uploadType=media")
                .header("Authorization", "Bearer $token")
                .patch(bytes.toRequestBody(mime.toMediaType()))
                .build()
            http.newCall(req).execute().use { res ->
                if (!res.isSuccessful) error("Drive visible update HTTP ${res.code}: ${res.body?.string().orEmpty()}")
            }
        } else {
            createVisibleFile(token, parentId, name, mime, bytes)
        }
    }

    private fun createVisibleFile(token: String, parentId: String, name: String, mime: String, bytes: ByteArray) {
        val meta = """{"name":"$name","parents":["$parentId"]}"""
        val body = MultipartBody.Builder()
            .setType("multipart/related".toMediaType())
            .addPart(meta.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .addPart(bytes.toRequestBody(mime.toMediaType()))
            .build()
        val req = Request.Builder()
            .url("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart")
            .header("Authorization", "Bearer $token")
            .post(body)
            .build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) error("Drive visible create HTTP ${res.code}: ${res.body?.string().orEmpty()}")
        }
    }

    private fun fetchUserEmail(token: String): String? = runCatching {
        val req = Request.Builder()
            .url("https://www.googleapis.com/oauth2/v2/userinfo")
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return null
            val o = json.parseToJsonElement(res.body?.string().orEmpty()).jsonObject
            (o["email"] as? JsonPrimitive)?.contentOrNull
        }
    }.getOrNull()

    private fun findRemoteFileId(token: String, fileName: String = FILE_NAME): String? {
        val url = "https://www.googleapis.com/drive/v3/files" +
            "?spaces=appDataFolder&fields=files(id,name,modifiedTime)&pageSize=5" +
            "&q=name%3D'$fileName'%20and%20trashed%3Dfalse"
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        http.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) error("Drive list HTTP ${res.code}: $body")
            val files = (json.parseToJsonElement(body).jsonObject["files"] as? JsonArray) ?: return null
            val first = files.firstOrNull() as? JsonObject ?: return null
            return (first["id"] as? JsonPrimitive)?.contentOrNull
        }
    }

    private fun downloadFile(token: String, fileId: String): ByteArray? {
        val req = Request.Builder()
            .url("https://www.googleapis.com/drive/v3/files/$fileId?alt=media")
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) error("Drive download HTTP ${res.code}")
            return res.body?.bytes()
        }
    }

    private fun createFile(token: String, fileName: String, gzBytes: ByteArray, parent: String = "appDataFolder") {
        val meta = """{"name":"$fileName","parents":["$parent"]}"""
        val body = MultipartBody.Builder()
            .setType("multipart/related".toMediaType())
            .addPart(meta.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .addPart(gzBytes.toRequestBody("application/gzip".toMediaType()))
            .build()
        val req = Request.Builder()
            .url("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart")
            .header("Authorization", "Bearer $token")
            .post(body)
            .build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) error("Drive create HTTP ${res.code}: ${res.body?.string().orEmpty()}")
        }
    }

    private fun updateFile(token: String, fileId: String, gzBytes: ByteArray) {
        val req = Request.Builder()
            .url("https://www.googleapis.com/upload/drive/v3/files/$fileId?uploadType=media")
            .header("Authorization", "Bearer $token")
            .patch(gzBytes.toRequestBody("application/gzip".toMediaType()))
            .build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) error("Drive update HTTP ${res.code}: ${res.body?.string().orEmpty()}")
        }
    }

    private fun gzip(text: String): ByteArray {
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        return bos.toByteArray()
    }

    private fun gunzipOrUtf8(bytes: ByteArray): String =
        if (bytes.size > 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()) {
            GZIPInputStream(ByteArrayInputStream(bytes)).bufferedReader().readText()
        } else {
            String(bytes, Charsets.UTF_8)
        }
}
