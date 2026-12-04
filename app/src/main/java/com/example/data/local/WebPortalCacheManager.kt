package com.example.data.local

import android.content.Context
import android.net.Uri
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CachedPortalMeta(
    val host: String,
    val serverName: String,
    val baseUrl: String,
    val lastVisitedUrl: String,
    val lastPageTitle: String = "",
    val targetPathUrl: String? = null,
    val username: String = "",
    val isAplusWifi: Boolean = false,
    val isMikroTikWebFig: Boolean = false,
    val archiveFilePath: String? = null,
    val lastSavedTime: Long = 0L,
    val recentActions: List<String> = emptyList()
) {
    val hasValidArchive: Boolean
        get() = !archiveFilePath.isNullOrBlank() && File(archiveFilePath).let { it.exists() && it.length() > 0L }
}

data class PlatformBridgeSavedConfig(
    val platformHost: String,
    val routerHost: String,
    val apiPort: Int = 8728,
    val username: String = "",
    val password: String = "",
    val useHttps: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis(),
    val endpointsJson: String = "",
    val authTokensJson: String = "",
    val cookieHeader: String = "",
    val connectionKind: String = "AUTO_MIKROTIK"
)

object WebPortalCacheManager {

    private const val TAG = "WebPortalCacheManager"
    private const val DIR_NAME = "portal_cache"
    private const val META_FILE = "meta.json"
    private const val ARCHIVE_FILE = "archive_latest.mht"
    private const val BRIDGE_FILE = "bridge_config.json"
    private const val MAX_RECENT_ACTIONS = 30

    fun extractHostKey(hostOrUrl: String): String {
        val trimmed = hostOrUrl.trim()
        val parsedHost = runCatching {
            val uri = Uri.parse(if (trimmed.contains("://")) trimmed else "https://$trimmed")
            uri.host
        }.getOrNull()
        val raw = (parsedHost ?: trimmed.substringBefore("/").substringBefore(":")).lowercase()
        return raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "default_portal" }
    }

    private fun getHostDir(context: Context, hostOrUrl: String): File {
        return File(File(context.filesDir, DIR_NAME), extractHostKey(hostOrUrl)).apply { mkdirs() }
    }

    fun getArchiveTargetFile(context: Context, hostOrUrl: String): File {
        return File(getHostDir(context, hostOrUrl), ARCHIVE_FILE)
    }

    @Synchronized
    fun saveMeta(context: Context, meta: CachedPortalMeta) {
        try {
            val existing = loadMeta(context, meta.host.ifBlank { meta.baseUrl })
            val mergedActions = if (meta.recentActions.isNotEmpty()) {
                meta.recentActions.take(MAX_RECENT_ACTIONS)
            } else {
                existing?.recentActions.orEmpty().take(MAX_RECENT_ACTIONS)
            }
            val dir = getHostDir(context, meta.host.ifBlank { meta.baseUrl })
            val target = File(dir, META_FILE)
            val tmp = File(dir, "$META_FILE.tmp")
            val json = JSONObject().apply {
                put("host", meta.host)
                put("serverName", meta.serverName)
                put("baseUrl", meta.baseUrl)
                put("lastVisitedUrl", meta.lastVisitedUrl)
                put("lastPageTitle", meta.lastPageTitle)
                put("targetPathUrl", meta.targetPathUrl ?: "")
                put("username", meta.username)
                put("isAplusWifi", meta.isAplusWifi)
                put("isMikroTikWebFig", meta.isMikroTikWebFig)
                put("archiveFilePath", meta.archiveFilePath ?: "")
                put("lastSavedTime", meta.lastSavedTime)
                put("recentActions", JSONArray().apply {
                    mergedActions.forEach { put(it) }
                })
            }
            tmp.writeText(json.toString())
            if (tmp.exists()) {
                if (target.exists()) target.delete()
                tmp.renameTo(target)
            }
        } catch (e: Exception) {
            Log.w(TAG, "saveMeta failed for ${meta.host}: ${e.message}")
        }
    }

    @Synchronized
    fun updateLastVisitedUrl(
        context: Context,
        hostOrUrl: String,
        visitedUrl: String,
        pageTitle: String = ""
    ) {
        if (hostOrUrl.isBlank() || visitedUrl.isBlank() || visitedUrl.startsWith("file://", ignoreCase = true)) {
            return
        }
        val existing = loadMeta(context, hostOrUrl)
        val cleanTitle = pageTitle.trim().take(60)
        val pathSummary = runCatching { Uri.parse(visitedUrl).path?.ifBlank { "/" } }.getOrNull() ?: visitedUrl
        val timestampedEntry = "${SimpleDateFormat("MM/dd HH:mm", Locale.getDefault()).format(Date())} • " +
            if (cleanTitle.isNotBlank() && !cleanTitle.equals(visitedUrl, ignoreCase = true)) {
                "$cleanTitle ($pathSummary)"
            } else {
                pathSummary
            }
        val currentActions = existing?.recentActions.orEmpty().toMutableList()
        if (currentActions.firstOrNull()?.substringAfter(" • ") != timestampedEntry.substringAfter(" • ")) {
            currentActions.add(0, timestampedEntry)
        }
        val updated = (existing ?: CachedPortalMeta(
            host = extractHostKey(hostOrUrl),
            serverName = cleanTitle.ifBlank { extractHostKey(hostOrUrl) },
            baseUrl = hostOrUrl,
            lastVisitedUrl = visitedUrl
        )).copy(
            lastVisitedUrl = visitedUrl,
            lastPageTitle = cleanTitle.ifBlank { existing?.lastPageTitle.orEmpty() },
            recentActions = currentActions.take(MAX_RECENT_ACTIONS)
        )
        saveMeta(context, updated)
    }

    @Synchronized
    fun appendPortalActivity(
        context: Context,
        hostOrUrl: String,
        activitySummary: String
    ) {
        if (hostOrUrl.isBlank() || activitySummary.isBlank()) return
        val existing = loadMeta(context, hostOrUrl) ?: return
        val formatted = "${SimpleDateFormat("MM/dd HH:mm", Locale.getDefault()).format(Date())} • ${activitySummary.trim()}"
        val updatedActions = (listOf(formatted) + existing.recentActions).take(MAX_RECENT_ACTIONS)
        saveMeta(context, existing.copy(recentActions = updatedActions))
    }

    @Synchronized
    fun loadMeta(context: Context, hostOrUrl: String): CachedPortalMeta? {
        if (hostOrUrl.isBlank()) return null
        return try {
            val dir = File(File(context.filesDir, DIR_NAME), extractHostKey(hostOrUrl))
            val file = File(dir, META_FILE)
            if (!file.exists()) return null
            parseMeta(file)
        } catch (e: Exception) {
            Log.w(TAG, "loadMeta failed for $hostOrUrl: ${e.message}")
            null
        }
    }

    @Synchronized
    fun clearMeta(context: Context, hostOrUrl: String) {
        if (hostOrUrl.isBlank()) return
        try {
            val dir = File(File(context.filesDir, DIR_NAME), extractHostKey(hostOrUrl))
            if (dir.exists()) {
                dir.deleteRecursively()
            }
        } catch (e: Exception) {
            Log.w(TAG, "clearMeta failed for $hostOrUrl: ${e.message}")
        }
    }

    @Synchronized
    fun saveBridgeConfig(context: Context, config: PlatformBridgeSavedConfig) {
        if (config.platformHost.isBlank()) return
        val resolvedRouterHost = config.routerHost.ifBlank { config.platformHost }
        try {
            val dir = getHostDir(context, config.platformHost)
            val target = File(dir, BRIDGE_FILE)
            val tmp = File(dir, "$BRIDGE_FILE.tmp")
            val json = JSONObject().apply {
                put("platformHost", config.platformHost)
                put("routerHost", resolvedRouterHost)
                put("apiPort", config.apiPort)
                put("username", config.username)
                put("password", LocalSecretCipher.encryptLocal(config.password))
                put("useHttps", config.useHttps)
                put("updatedAt", config.updatedAt)
                put("endpointsJson", config.endpointsJson)
                put("authTokensJson", LocalSecretCipher.encryptLocal(config.authTokensJson))
                put("cookieHeader", LocalSecretCipher.encryptLocal(config.cookieHeader))
                put("connectionKind", config.connectionKind)
            }
            tmp.writeText(json.toString())
            if (tmp.exists()) {
                if (target.exists()) target.delete()
                tmp.renameTo(target)
            }
        } catch (e: Exception) {
            Log.w(TAG, "saveBridgeConfig failed for ${config.platformHost}: ${e.message}")
        }
    }

    @Synchronized
    fun loadBridgeConfig(context: Context, hostOrUrl: String): PlatformBridgeSavedConfig? {
        if (hostOrUrl.isBlank()) return null
        return try {
            val dir = File(File(context.filesDir, DIR_NAME), extractHostKey(hostOrUrl))
            val file = File(dir, BRIDGE_FILE)
            if (!file.exists()) return null
            val json = JSONObject(file.readText())
            val platformHost = json.optString("platformHost").ifBlank { extractHostKey(hostOrUrl) }
            val routerHost = json.optString("routerHost").trim().ifBlank { platformHost }
            PlatformBridgeSavedConfig(
                platformHost = platformHost,
                routerHost = routerHost,
                apiPort = json.optInt("apiPort", 8728).takeIf { it in 1..65535 } ?: 8728,
                username = json.optString("username"),
                password = LocalSecretCipher.decryptLocal(json.optString("password")),
                useHttps = json.optBoolean("useHttps", false),
                updatedAt = json.optLong("updatedAt", 0L),
                endpointsJson = json.optString("endpointsJson"),
                authTokensJson = LocalSecretCipher.decryptLocal(json.optString("authTokensJson")),
                cookieHeader = LocalSecretCipher.decryptLocal(json.optString("cookieHeader")),
                connectionKind = json.optString("connectionKind").ifBlank { "AUTO_MIKROTIK" }
            )
        } catch (e: Exception) {
            Log.w(TAG, "loadBridgeConfig failed for $hostOrUrl: ${e.message}")
            null
        }
    }

    @Synchronized
    fun getLatestCachedPortal(context: Context): CachedPortalMeta? {
        return try {
            val root = File(context.filesDir, DIR_NAME)
            if (!root.exists()) return null
            val dirs = root.listFiles()?.filter { it.isDirectory }.orEmpty()
            dirs.mapNotNull { dir ->
                val metaFile = File(dir, META_FILE)
                if (metaFile.exists()) parseMeta(metaFile) else null
            }.maxByOrNull { it.lastSavedTime }
        } catch (e: Exception) {
            Log.w(TAG, "getLatestCachedPortal failed: ${e.message}")
            null
        }
    }

    private fun parseMeta(file: File): CachedPortalMeta? {
        return try {
            val json = JSONObject(file.readText())
            val archivePath = json.optString("archiveFilePath").takeIf { it.isNotBlank() }
            val host = json.optString("host")
            val baseUrl = json.optString("baseUrl")
            if (host.isBlank() && baseUrl.isBlank()) return null
            val actionsArr = json.optJSONArray("recentActions")
            val actions = buildList {
                if (actionsArr != null) {
                    for (i in 0 until actionsArr.length()) {
                        val item = actionsArr.optString(i).trim()
                        if (item.isNotBlank()) add(item)
                    }
                }
            }
            CachedPortalMeta(
                host = host,
                serverName = json.optString("serverName").ifBlank { host },
                baseUrl = baseUrl,
                lastVisitedUrl = json.optString("lastVisitedUrl").ifBlank { baseUrl },
                lastPageTitle = json.optString("lastPageTitle"),
                targetPathUrl = json.optString("targetPathUrl").takeIf { it.isNotBlank() },
                username = json.optString("username"),
                isAplusWifi = json.optBoolean("isAplusWifi", false),
                isMikroTikWebFig = json.optBoolean("isMikroTikWebFig", false),
                archiveFilePath = archivePath,
                lastSavedTime = json.optLong("lastSavedTime", 0L),
                recentActions = actions
            )
        } catch (_: Exception) {
            null
        }
    }

    fun formatSavedTimeAr(timestamp: Long): String {
        if (timestamp <= 0L) return "غير محفوظ بعد"
        val diffMs = (System.currentTimeMillis() - timestamp).coerceAtLeast(0L)
        val mins = diffMs / 60_000L
        val hours = mins / 60L
        val exact = SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.getDefault()).format(Date(timestamp))
        return when {
            mins < 1 -> "الآن ($exact)"
            mins < 60 -> "منذ $mins دقيقة ($exact)"
            hours < 24 -> "منذ $hours ساعة ($exact)"
            else -> exact
        }
    }
}
