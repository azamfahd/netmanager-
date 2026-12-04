package com.example.data.network

import android.util.Log
import com.example.data.model.AdminUser
import com.example.data.model.AuditLogEntry
import com.example.data.model.BatchCardGenerationResult
import com.example.data.model.BatchGenerationConfig
import com.example.data.model.CodeCharType
import com.example.data.model.HotspotActiveUser
import com.example.data.model.HotspotCard
import com.example.data.model.HotspotProfile
import com.example.data.local.SystemEventLogEntity
import com.example.data.model.IpBinding
import com.example.data.model.RouterConnectionConfig
import com.example.data.model.RouterResource
import com.example.data.util.StockActivationResult
import com.example.data.util.VoucherSerialEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import kotlin.random.Random

data class UserKnownTelemetry(
    val macAddress: String,
    val ipAddress: String,
    val hostName: String,
    val nodeName: String,
    val deviceInfo: com.example.data.model.DeviceIdentification,
    val lastSeenTimestamp: Long = System.currentTimeMillis()
)

class MikrotikRepository(
    private val appDao: com.example.data.local.AppDao? = null
) {

    private val repositoryScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.SupervisorJob())
    private val cardTimestampCache = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val umEarliestSessionTimestamps = java.util.concurrent.ConcurrentHashMap<String, Long>()
    @Volatile
    private var lastUmHistoryFetchMs: Long = 0L
    @Volatile
    private var lastSyncedUmSessionsSignature: Int = 0

    fun getCardCreationTimestamp(card: HotspotCard): Long {
        val cached = cardTimestampCache[card.name]
        val explicit = extractExplicitTimestamp(card)
        if (explicit != null && (cached == null || explicit < cached)) {
            cardTimestampCache[card.name] = explicit
            return explicit
        }
        if (cached != null && cached > 0L) return cached

        val resolved = resolveCardTimestamp(card)
        cardTimestampCache[card.name] = resolved
        return resolved
    }

    private fun extractExplicitTimestamp(card: HotspotCard): Long? {
        if (card.createdAtHint in 1577836800000L..2082758400000L) {
            return card.createdAtHint
        }

        val id = card.id
        val match = Regex("""(?:gen_|card_|c_|tum_|um_)?(\d{10,13})""").find(id)
        if (match != null) {
            val numStr = match.groupValues[1]
            val parsed = if (numStr.length == 10) numStr.toLongOrNull()?.times(1000L) else numStr.toLongOrNull()
            if (parsed != null && parsed in 1577836800000L..2082758400000L) {
                return parsed
            }
        }

        if (card.comment.isNotBlank()) {
            NetworkUtils.parseRouterDateToEpoch(card.comment)?.let { return it }
        }

        val umTs = umEarliestSessionTimestamps[card.name.trim().lowercase()]
        if (umTs != null && umTs in 1577836800000L..2082758400000L) {
            return umTs
        }

        return null
    }

    private fun resolveCardTimestamp(card: HotspotCard): Long {
        extractExplicitTimestamp(card)?.let { return it }

        val uptimeSec = parseUptimeToSeconds(card.uptime)
        if (uptimeSec > 0L) {
            return System.currentTimeMillis() - (uptimeSec * 1000L)
        }

        return System.currentTimeMillis()
    }

    fun sortCardsByNewestFirst(cards: List<HotspotCard>): List<HotspotCard> {
        return cards.sortedWith(
            compareByDescending<HotspotCard> { getCardCreationTimestamp(it) }
                .thenByDescending { it.id }
        )
    }

    private fun hasLocalCardChanged(
        prev: com.example.data.local.LocalCardEntity?,
        next: com.example.data.local.LocalCardEntity
    ): Boolean {
        if (prev == null) return true
        return prev.cardId != next.cardId ||
            prev.password != next.password ||
            prev.profile != next.profile ||
            prev.uptime != next.uptime ||
            prev.bytesIn != next.bytesIn ||
            prev.bytesOut != next.bytesOut ||
            prev.limitUptime != next.limitUptime ||
            prev.limitBytesTotal != next.limitBytesTotal ||
            prev.comment != next.comment ||
            prev.disabled != next.disabled ||
            prev.price != next.price ||
            prev.cardType != next.cardType ||
            prev.createdTimestamp != next.createdTimestamp ||
            prev.sourceSystem != next.sourceSystem
    }

    suspend fun syncCardsToRoom(cards: List<HotspotCard>, routerIp: String = currentRouterIp()) {
        val dao = appDao ?: return
        val cleanIp = routerIp.trim()
        try {
            val existing = if (cleanIp.isNotBlank()) {
                dao.getLocalCardsByRouterSync(cleanIp).associateBy { it.name }
            } else {
                dao.getAllLocalCardsSync().associateBy { it.name }
            }
            val legacyByName = if (cleanIp.isNotBlank()) {
                dao.getLocalCardsByRouterSync("").associateBy { it.name }
            } else {
                emptyMap()
            }
            val changedEntities = ArrayList<com.example.data.local.LocalCardEntity>()
            cards.forEach { card ->
                val prevEntity = existing[card.name]
                val legacyEntity = if (prevEntity == null) legacyByName[card.name] else null
                val explicitTs = extractExplicitTimestamp(card)
                val prevTs = prevEntity?.createdTimestamp?.takeIf { it > 0L }
                    ?: legacyEntity?.createdTimestamp?.takeIf { it > 0L }
                val createdTs = when {
                    explicitTs != null && (prevTs == null || explicitTs < prevTs) -> explicitTs
                    prevTs != null -> prevTs
                    else -> getCardCreationTimestamp(card)
                }
                cardTimestampCache[card.name] = createdTs
                val candidate = com.example.data.local.LocalCardEntity.fromHotspotCard(
                    card = card,
                    existingCreatedTs = createdTs,
                    source = if (card.isUserManagerCard) "usermanager" else "hotspot",
                    routerIp = cleanIp
                )
                if (hasLocalCardChanged(prevEntity, candidate)) {
                    changedEntities.add(candidate)
                }
            }
            if (changedEntities.isNotEmpty()) {
                changedEntities.chunked(500).forEach { chunk ->
                    dao.insertOrUpdateLocalCards(chunk)
                }
            }
            if (cleanIp.isNotBlank() && legacyByName.isNotEmpty()) {
                dao.deleteLegacyUnscopedCards()
            }
            if (cards.isEmpty()) {
                if (existing.isNotEmpty()) {
                    if (cleanIp.isNotBlank()) {
                        dao.clearLocalCardsForRouter(cleanIp)
                    } else {
                        dao.clearAllLocalCards()
                    }
                }
            } else {
                val liveNames = cards.map { it.name }.toSet()
                existing.keys.filter { !liveNames.contains(it) }.forEach { staleName ->
                    if (cleanIp.isNotBlank()) {
                        dao.deleteLocalCardByNameAndRouter(staleName, cleanIp)
                    } else {
                        dao.deleteLocalCardByName(staleName)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w("MikrotikRepository", "syncCardsToRoom failed for router=$cleanIp: ${e.message}")
        }
    }

    private suspend fun processHistoricalUmSessions(sessions: List<com.example.data.local.SessionArchiveEntity>) {
        if (sessions.isEmpty()) return
        try {
            var earliestChanged = false
            for (s in sessions) {
                val uKey = s.username.trim().lowercase()
                if (uKey.isBlank() || s.timestamp !in 1577836800000L..2082758400000L) continue
                val prev = umEarliestSessionTimestamps[uKey]
                if (prev == null || s.timestamp < prev) {
                    umEarliestSessionTimestamps[uKey] = s.timestamp
                    earliestChanged = true
                }
                val cached = cardTimestampCache[s.username]
                if (cached == null || s.timestamp < cached) {
                    cardTimestampCache[s.username] = s.timestamp
                }
            }
            val sig = sessions.size * 31 + (sessions.firstOrNull()?.sessionId?.hashCode() ?: 0) + (sessions.lastOrNull()?.timestamp?.hashCode() ?: 0)
            if (sig != lastSyncedUmSessionsSignature || earliestChanged) {
                lastSyncedUmSessionsSignature = sig
                appDao?.insertOrUpdateSessions(sessions)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("MikrotikRepo", "processHistoricalUmSessions failed: ${e.message}")
        }
    }

    private fun fetchRestUmUserProfiles(baseUrl: String, credential: String): Map<String, Pair<String, String>> {
        val result = mutableMapOf<String, Pair<String, String>>()
        val endpoints = listOf(
            "$baseUrl/rest/user-manager/user-profile",
            "$baseUrl/rest/tool/user-manager/user-profile"
        )
        for (url in endpoints) {
            try {
                val req = Request.Builder().url(url).header("Authorization", credential).build()
                clientForUrl(url).newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val arr = JSONArray(resp.body?.string() ?: "[]")
                        for (i in 0 until arr.length()) {
                            val obj = arr.optJSONObject(i) ?: continue
                            val uName = obj.optString("user").ifBlank { obj.optString("username") }.trim()
                            val pName = obj.optString("profile").trim()
                            val endRaw = obj.optString("end-time").ifBlank { obj.optString("till-time") }.trim()
                            val state = obj.optString("state").lowercase()
                            if (uName.isNotBlank() && pName.isNotBlank()) {
                                val key = uName.lowercase()
                                val existing = result[key]
                                if (existing == null || state == "running-active" || state == "running") {
                                    result[key] = pName to endRaw
                                }
                            }
                        }
                        if (result.isNotEmpty()) return result
                    }
                }
            } catch (e: Exception) {
                Log.w("MikrotikRepo", "fetchRestUmUserProfiles failed at $url: ${e.message}")
            }
        }
        return result
    }

    private suspend fun fetchRestUserManagerSessions(baseUrl: String, credential: String) {
        if (appDao == null) return
        val endpoints = listOf(
            "$baseUrl/rest/user-manager/session",
            "$baseUrl/rest/tool/user-manager/session"
        )
        for (url in endpoints) {
            try {
                val req = Request.Builder().url(url).header("Authorization", credential).build()
                clientForUrl(url).newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val arr = JSONArray(resp.body?.string() ?: "[]")
                        if (arr.length() > 0) {
                            val parsed = mutableListOf<com.example.data.local.SessionArchiveEntity>()
                            for (i in 0 until arr.length()) {
                                val obj = arr.optJSONObject(i) ?: continue
                                val username = obj.optString("user").ifBlank { obj.optString("username") }.trim()
                                if (username.isBlank()) continue
                                val fromRaw = obj.optString("from-time").ifBlank { obj.optString("started").ifBlank { obj.optString("start-time") } }
                                val tillRaw = obj.optString("till-time").ifBlank { obj.optString("ended").ifBlank { obj.optString("end-time") } }
                                val isActive = obj.optBoolean("active", false) || obj.optString("active").equals("true", true)
                                val ts = NetworkUtils.parseRouterDateToEpoch(fromRaw)
                                    ?: NetworkUtils.parseRouterDateToEpoch(tillRaw)
                                    ?: if (isActive) System.currentTimeMillis() else 0L
                                if (ts <= 0L) continue
                                val downUsed = NetworkUtils.parseSizeToBytes(
                                    obj.optString("download").ifBlank { obj.optString("download-used").ifBlank { obj.optString("bytes-out", "0") } }
                                )
                                val upUsed = NetworkUtils.parseSizeToBytes(
                                    obj.optString("upload").ifBlank { obj.optString("upload-used").ifBlank { obj.optString("bytes-in", "0") } }
                                )
                                val rawId = obj.optString(".id").ifBlank { "${fromRaw}_${tillRaw}_$i" }
                                parsed.add(
                                    com.example.data.local.SessionArchiveEntity(
                                        sessionId = "um_sess_${username}_$rawId",
                                        username = username,
                                        ipAddress = obj.optString("user-ip").ifBlank { obj.optString("ip-address") },
                                        macAddress = obj.optString("calling-station-id").ifBlank { obj.optString("mac-address") }.uppercase(),
                                        isOnline = isActive,
                                        loginTime = if (fromRaw.isNotBlank()) NetworkUtils.formatArabicFullDateTimeFromString(fromRaw, ts) else NetworkUtils.formatArabicFullDateTime(ts),
                                        logoutTime = if (isActive) "متصل حالياً" else if (tillRaw.isNotBlank()) NetworkUtils.formatArabicFullDateTimeFromString(tillRaw, ts) else "جلسة مكتملة",
                                        duration = obj.optString("uptime", "0s"),
                                        bytesIn = upUsed,
                                        bytesOut = downUsed,
                                        totalBytes = upUsed + downUsed,
                                        terminateReason = obj.optString("terminate-cause").ifBlank { obj.optString("status").ifBlank { if (isActive) "جلسة نشطة" else "جلسة يوزرمانجر" } },
                                        profile = obj.optString("profile").ifBlank { obj.optString("actual-profile") },
                                        nodeName = obj.optString("nas-ip-address").ifBlank { "UserManager" },
                                        timestamp = ts
                                    )
                                )
                            }
                            if (parsed.isNotEmpty()) {
                                processHistoricalUmSessions(parsed)
                                return
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("MikrotikRepo", "fetchRestUserManagerSessions failed at $url: ${e.message}")
            }
        }
    }

    suspend fun upsertLocalCardPreservingTimestamp(
        card: HotspotCard,
        source: String = if (card.isUserManagerCard) "usermanager" else "hotspot",
        routerIp: String = currentRouterIp()
    ) {
        val dao = appDao ?: return
        val cleanIp = routerIp.trim()
        try {
            val existingEntity = if (cleanIp.isNotBlank()) {
                dao.getLocalCardByNameAndRouter(card.name, cleanIp) ?: dao.getLocalCardByName(card.name)
            } else {
                dao.getLocalCardByName(card.name)
            }
            val existingTs = cardTimestampCache[card.name]?.takeIf { it > 0L }
                ?: existingEntity?.createdTimestamp?.takeIf { it > 0L }
                ?: getCardCreationTimestamp(card)
            cardTimestampCache[card.name] = existingTs
            dao.insertOrUpdateLocalCard(
                com.example.data.local.LocalCardEntity.fromHotspotCard(
                    card = card,
                    existingCreatedTs = existingTs,
                    source = source,
                    routerIp = cleanIp
                )
            )
        } catch (e: Exception) {
            Log.w("MikrotikRepository", "upsertLocalCardPreservingTimestamp failed: ${e.message}")
        }
    }

    suspend fun initializeFromLocalDatabase(
        skipInMemoryRestore: Boolean = false,
        routerIp: String = currentRouterIp()
    ) {
        val dao = appDao ?: return
        val cleanIp = routerIp.trim()
        try {
            dao.purgeDemoNodes()
            dao.deleteUnscopedLegacyNodes()

            if (!skipInMemoryRestore) {
                // Fallback Local Cards Cache scoped to active router when known
                val localCards = if (cleanIp.isNotBlank()) {
                    dao.getLocalCardsByRouterSync(cleanIp).ifEmpty { dao.getLocalCardsByRouterSync("") }
                } else {
                    dao.getAllLocalCardsSync()
                }
                if (localCards.isNotEmpty()) {
                    localCards.forEach {
                        if (it.createdTimestamp > 0L) {
                            cardTimestampCache[it.name] = it.createdTimestamp
                        }
                    }
                    val cardsList = sortCardsByNewestFirst(localCards.map { it.toHotspotCard() })
                    if (_cards.value.isEmpty()) {
                        _cards.value = cardsList
                    }
                }
            }

            // Cached Materialized Summary
            val cachedSummary = dao.getMaterializedSummary()
            if (cachedSummary != null) {
                Log.d("MikrotikRepository", "Loaded cached materialized summary: rev=${cachedSummary.totalEstimatedRevenue}")
            }
        } catch (e: Exception) {
            Log.e("MikrotikRepository", "Error initializing from local database: ${e.message}")
        }
    }

    private val lastKnownUserTelemetry = java.util.concurrent.ConcurrentHashMap<String, UserKnownTelemetry>()

    private fun buildRouterOkHttpClient(): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
        try {
            val tmf = javax.net.ssl.TrustManagerFactory.getInstance(
                javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm()
            )
            tmf.init(null as java.security.KeyStore?)
            val defaultTm = tmf.trustManagers
                .filterIsInstance<javax.net.ssl.X509TrustManager>()
                .firstOrNull()
            if (defaultTm != null) {
                val localAwareTm = object : javax.net.ssl.X509ExtendedTrustManager() {
                    private fun isPrivatePeer(socket: java.net.Socket?): Boolean {
                        val addr = socket?.inetAddress?.hostAddress.orEmpty()
                        return RouterConnectionParser.isPrivateOrLocalIpv4(addr)
                    }

                    override fun checkClientTrusted(
                        chain: Array<java.security.cert.X509Certificate>?,
                        authType: String?
                    ) = defaultTm.checkClientTrusted(chain, authType)

                    override fun checkClientTrusted(
                        chain: Array<java.security.cert.X509Certificate>?,
                        authType: String?,
                        socket: java.net.Socket?
                    ) = defaultTm.checkClientTrusted(chain, authType)

                    override fun checkClientTrusted(
                        chain: Array<java.security.cert.X509Certificate>?,
                        authType: String?,
                        engine: javax.net.ssl.SSLEngine?
                    ) = defaultTm.checkClientTrusted(chain, authType)

                    override fun checkServerTrusted(
                        chain: Array<java.security.cert.X509Certificate>?,
                        authType: String?
                    ) = defaultTm.checkServerTrusted(chain, authType)

                    override fun checkServerTrusted(
                        chain: Array<java.security.cert.X509Certificate>?,
                        authType: String?,
                        socket: java.net.Socket?
                    ) {
                        if (isPrivatePeer(socket)) return
                        defaultTm.checkServerTrusted(chain, authType)
                    }

                    override fun checkServerTrusted(
                        chain: Array<java.security.cert.X509Certificate>?,
                        authType: String?,
                        engine: javax.net.ssl.SSLEngine?
                    ) {
                        val host = engine?.peerHost.orEmpty()
                        if (RouterConnectionParser.isPrivateOrLocalIpv4(host)) return
                        defaultTm.checkServerTrusted(chain, authType)
                    }

                    override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> =
                        defaultTm.acceptedIssuers
                }
                val sslCtx = javax.net.ssl.SSLContext.getInstance("TLS")
                sslCtx.init(null, arrayOf<javax.net.ssl.TrustManager>(localAwareTm), java.security.SecureRandom())
                builder.sslSocketFactory(sslCtx.socketFactory, localAwareTm)
                builder.hostnameVerifier { hostname, session ->
                    RouterConnectionParser.isPrivateOrLocalIpv4(hostname) ||
                        javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier().verify(hostname, session)
                }
            }
        } catch (e: Exception) {
            Log.w("MikrotikRepo", "buildRouterOkHttpClient SSL setup failed: ${e.message}")
        }
        return builder.build()
    }

    private fun encSeg(value: String): String {
        return try {
            java.net.URLEncoder.encode(value.trim(), "UTF-8").replace("+", "%20")
        } catch (_: Exception) {
            value.trim()
        }
    }

    private val httpClient = buildRouterOkHttpClient()

    private val probeHttpClient = httpClient.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(14, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private fun extractHostFromUrl(url: String): String {
        val afterScheme = url.substringAfter("://", url)
        val authority = afterScheme.substringBefore('/')
        return if (authority.startsWith("[")) {
            authority.substringAfter("[").substringBefore("]")
        } else {
            authority.substringBefore(':')
        }.trim()
    }

    private fun clientForHost(host: String, isProbe: Boolean = false): OkHttpClient {
        val base = if (isProbe) probeHttpClient else httpClient
        if (!RouterConnectionParser.isPrivateOrLocalIpv4(host)) return base
        val lanNet = NetworkUtils.findLanNetwork(targetHost = host) ?: return base
        return try {
            base.newBuilder().socketFactory(lanNet.socketFactory).build()
        } catch (e: Exception) {
            Log.w("MikrotikRepo", "clientForHost socketFactory failed: ${e.message}")
            base
        }
    }

    private fun clientForUrl(url: String, isProbe: Boolean = false): OkHttpClient =
        clientForHost(extractHostFromUrl(url), isProbe)

    private fun routerCall(request: Request, isProbe: Boolean = false): okhttp3.Call =
        clientForUrl(request.url.toString(), isProbe).newCall(request)

    private val routerOsApiClient = RouterOsApiClient()
    @Volatile
    private var isApiSocketMode = false

    @Volatile
    private var activeConfig: RouterConnectionConfig? = null
    @Volatile
    private var activeRouterIp: String = ""
    private val syncMutex = Mutex()
    private var initialSyncJob: Job? = null
    @Volatile
    private var connectionSessionId: Long = 0L
    @Volatile
    private var lastFullSyncTimeMs: Long = 0L
    @Volatile
    private var lastHeartbeatSnapshotDiskSaveMs: Long = 0L
    @Volatile
    private var cachedMacToHostName: Map<String, String> = emptyMap()
    @Volatile
    private var cachedIpToHostName: Map<String, String> = emptyMap()
    @Volatile
    private var cachedMacToInterface: Map<String, String> = emptyMap()
    @Volatile
    private var cachedMacToServer: Map<String, String> = emptyMap()
    private val customAddedNodes = java.util.concurrent.CopyOnWriteArrayList<com.example.data.model.NetworkNode>()
    private val deletedNodeIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val deletedNodeKeys = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun currentRouterIp(): String {
        return activeConfig?.ipAddress?.trim().orEmpty().ifBlank { activeRouterIp }
    }

    var onDataRefreshedListener: ((com.example.data.local.RouterSnapshot) -> Unit)? = null

    fun restoreFromSnapshot(snapshot: com.example.data.local.RouterSnapshot) {
        activeRouterIp = snapshot.ipAddress.trim()
        _resourceState.value = snapshot.resource
        _routerBoardInfo.value = snapshot.routerBoard
        _cards.value = snapshot.cards
        _profiles.value = snapshot.profiles
        _activeUsers.value = snapshot.activeUsers
        _hotspotServers.value = snapshot.servers
        _networkNodes.value = snapshot.nodes
        _systemLogs.value = snapshot.logs
        _ipBindings.value = snapshot.ipBindings
    }

    fun getCurrentSnapshot(ipAddress: String, routerName: String): com.example.data.local.RouterSnapshot {
        return com.example.data.local.RouterSnapshot(
            ipAddress = ipAddress,
            routerName = routerName,
            resource = _resourceState.value,
            routerBoard = _routerBoardInfo.value,
            cards = _cards.value,
            profiles = _profiles.value,
            activeUsers = _activeUsers.value,
            servers = _hotspotServers.value,
            nodes = _networkNodes.value,
            logs = _systemLogs.value,
            ipBindings = _ipBindings.value
        )
    }

    fun notifyDataRefreshed() {
        val config = activeConfig ?: return
        onDataRefreshedListener?.invoke(getCurrentSnapshot(config.ipAddress, config.name.ifBlank { "راوتر MikroTik" }))
    }

    // State Holders
    private val _resourceState = MutableStateFlow(RouterResource())
    val resourceState: StateFlow<RouterResource> = _resourceState.asStateFlow()

    private val _routerBoardInfo = MutableStateFlow(com.example.data.model.RouterBoardInfo())
    val routerBoardInfo: StateFlow<com.example.data.model.RouterBoardInfo> = _routerBoardInfo.asStateFlow()

    private val _hotspotServers = MutableStateFlow<List<com.example.data.model.HotspotServerInfo>>(emptyList())
    val hotspotServers: StateFlow<List<com.example.data.model.HotspotServerInfo>> = _hotspotServers.asStateFlow()

    private val _systemLogs = MutableStateFlow<List<com.example.data.model.SystemLogEntry>>(emptyList())
    val systemLogs: StateFlow<List<com.example.data.model.SystemLogEntry>> = _systemLogs.asStateFlow()

    private val _ipPools = MutableStateFlow<List<com.example.data.model.IpPoolInfo>>(emptyList())
    val ipPools: StateFlow<List<com.example.data.model.IpPoolInfo>> = _ipPools.asStateFlow()

    private val _interfaceStats = MutableStateFlow<List<com.example.data.model.InterfaceStats>>(emptyList())
    val interfaceStats: StateFlow<List<com.example.data.model.InterfaceStats>> = _interfaceStats.asStateFlow()

    // Real-Time Traffic Calculation Tracking (Professional Sliding Window Smoothing)
    @Volatile
    private var lastTrafficCalculationTimeMs: Long = 0L
    private val lastInterfaceBytesMap = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Long>>() // name -> (rxBytes, txBytes)
    private val rxSpeedWindow = mutableListOf<Double>()
    private val txSpeedWindow = mutableListOf<Double>()
    private val WINDOW_SIZE = 4 // Average over last 4 polls to smooth out jitter

    private fun resetTrafficCalculationState() {
        lastTrafficCalculationTimeMs = 0L
        lastInterfaceBytesMap.clear()
        synchronized(rxSpeedWindow) { rxSpeedWindow.clear() }
        synchronized(txSpeedWindow) { txSpeedWindow.clear() }
    }

    private val _activeUsers = MutableStateFlow<List<HotspotActiveUser>>(emptyList())
    val activeUsers: StateFlow<List<HotspotActiveUser>> = _activeUsers.asStateFlow()

    private val _cards = MutableStateFlow<List<HotspotCard>>(emptyList())
    val cards: StateFlow<List<HotspotCard>> = _cards.asStateFlow()

    fun updateLocalCard(updatedCard: HotspotCard) {
        _cards.value = _cards.value.map {
            if (it.id == updatedCard.id || it.name == updatedCard.name) updatedCard else it
        }
    }

    fun deleteLocalCard(cardId: String, cardName: String = "") {
        val targetName = cardName.trim().ifBlank { _cards.value.find { it.id == cardId }?.name.orEmpty() }
        _cards.value = _cards.value.filter { it.id != cardId && (targetName.isBlank() || it.name != targetName) }
        if (targetName.isNotBlank()) {
            cardTimestampCache.remove(targetName)
        }
    }

    fun restoreLocalCard(card: HotspotCard) {
        val exists = _cards.value.any { it.id == card.id || (card.name.isNotBlank() && it.name == card.name) }
        _cards.value = if (exists) {
            _cards.value.map { if (it.id == card.id || (card.name.isNotBlank() && it.name == card.name)) card else it }
        } else {
            sortCardsByNewestFirst(listOf(card) + _cards.value)
        }
    }

    private val _profiles = MutableStateFlow<List<HotspotProfile>>(emptyList())
    val profiles: StateFlow<List<HotspotProfile>> = _profiles.asStateFlow()

    fun updateLocalProfile(profile: HotspotProfile) {
        val current = _profiles.value.toMutableList()
        val idx = current.indexOfFirst { it.id == profile.id || it.name.equals(profile.name, ignoreCase = true) }
        if (idx >= 0) {
            current[idx] = profile
        } else {
            current.add(profile)
        }
        _profiles.value = current
    }

    fun removeLocalProfile(profile: HotspotProfile) {
        _profiles.value = _profiles.value.filter { it.id != profile.id && !it.name.equals(profile.name, ignoreCase = true) }
    }

    fun removeLocalActiveUser(userId: String, username: String = "") {
        _activeUsers.value = _activeUsers.value.filter {
            it.id != userId && (username.isBlank() || !it.user.equals(username, ignoreCase = true))
        }
    }

    fun mergePlatformDelta(
        cards: List<HotspotCard>,
        profiles: List<HotspotProfile>,
        activeUsers: List<HotspotActiveUser>,
        nodes: List<com.example.data.model.NetworkNode>
    ) {
        if (cards.isNotEmpty()) {
            val byName = _cards.value.associateBy { it.name }.toMutableMap()
            cards.forEach { incoming ->
                if (incoming.name.isNotBlank()) {
                    byName[incoming.name] = incoming
                }
            }
            _cards.value = sortCardsByNewestFirst(byName.values.toList())
        }
        if (profiles.isNotEmpty()) {
            val byName = _profiles.value.associateBy { it.name.lowercase() }.toMutableMap()
            profiles.forEach { incoming ->
                if (incoming.name.isNotBlank()) {
                    byName[incoming.name.lowercase()] = incoming
                }
            }
            _profiles.value = byName.values.toList()
        }
        if (activeUsers.isNotEmpty()) {
            _activeUsers.value = activeUsers
        }
        if (nodes.isNotEmpty()) {
            val byId = _networkNodes.value.associateBy { it.id }.toMutableMap()
            nodes.forEach { incoming ->
                byId[incoming.id] = incoming
            }
            _networkNodes.value = byId.values.toList()
        }
    }

    private val _ipBindings = MutableStateFlow<List<IpBinding>>(emptyList())
    val ipBindings: StateFlow<List<IpBinding>> = _ipBindings.asStateFlow()

    private val _networkNodes = MutableStateFlow<List<com.example.data.model.NetworkNode>>(emptyList())
    val networkNodes: StateFlow<List<com.example.data.model.NetworkNode>> = _networkNodes.asStateFlow()

    private val _userSessions = MutableStateFlow<List<com.example.data.model.UserSessionRecord>>(emptyList())
    val userSessions: StateFlow<List<com.example.data.model.UserSessionRecord>> = _userSessions.asStateFlow()

    private val _activityEvents = MutableStateFlow<List<com.example.data.model.UserActivityEvent>>(emptyList())
    val activityEvents: StateFlow<List<com.example.data.model.UserActivityEvent>> = _activityEvents.asStateFlow()

    private val _adminUsers = MutableStateFlow<List<com.example.data.model.AdminUser>>(emptyList())
    val adminUsers: StateFlow<List<com.example.data.model.AdminUser>> = _adminUsers.asStateFlow()

    private val _auditLogs = MutableStateFlow<List<com.example.data.model.AuditLogEntry>>(emptyList())
    val auditLogs: StateFlow<List<com.example.data.model.AuditLogEntry>> = _auditLogs.asStateFlow()

    private val _bandwidthHistory = MutableStateFlow<List<com.example.data.model.BandwidthPoint>>(emptyList())
    val bandwidthHistory: StateFlow<List<com.example.data.model.BandwidthPoint>> = _bandwidthHistory.asStateFlow()

    fun recordBandwidthPoint(rxKbps: Double, txKbps: Double) {
        val now = System.currentTimeMillis()
        val current = _bandwidthHistory.value.toMutableList()
        current.add(com.example.data.model.BandwidthPoint(now, rxKbps, txKbps))
        if (current.size > 30) {
            _bandwidthHistory.value = current.takeLast(30)
        } else {
            _bandwidthHistory.value = current
        }
    }

    fun logAdminAction(adminUsername: String, actionType: String, description: String, severity: String = "INFO") {
        val entry = com.example.data.model.AuditLogEntry(
            id = "log_${System.currentTimeMillis()}",
            adminUsername = adminUsername,
            actionType = actionType,
            description = description,
            timestamp = "الآن ${java.text.SimpleDateFormat("hh:mm a", java.util.Locale("ar")).format(java.util.Date())}",
            ipAddress = activeConfig?.ipAddress?.trim()?.ifBlank { "محلي" } ?: "محلي",
            severity = severity
        )
        val updated = mutableListOf(entry)
        updated.addAll(_auditLogs.value)
        _auditLogs.value = updated
    }

    fun getLastKnownTelemetryForUser(username: String): UserKnownTelemetry? {
        return lastKnownUserTelemetry[username]
            ?: lastKnownUserTelemetry.values.firstOrNull {
                it.deviceInfo.modelName.contains(username, ignoreCase = true) || it.hostName == username
            }
    }


    fun addAdminUser(admin: com.example.data.model.AdminUser) {
        val updated = mutableListOf(admin)
        updated.addAll(_adminUsers.value)
        _adminUsers.value = updated
        logAdminAction("admin", "إضافة مستخدم إداري", "تم إضافة مدير جديد: ${admin.fullName} (@${admin.username}) بصلاحيات: ${admin.permissions.joinToString()}", "INFO")

        if (activeConfig?.isDemoMode != true) {
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    routerOsApiClient.addRouterUser(
                        username = admin.username,
                        password = admin.password.ifBlank { "1234" },
                        group = admin.role,
                        comment = admin.fullName
                    )
                } catch (_: Exception) {}
            }
        }
    }

    init {
        _profiles.value = emptyList()
        _cards.value = emptyList()
        _activeUsers.value = emptyList()
    }

    fun populateDemoData() {
        _resourceState.value = RouterResource(
            uptime = "5d 14h 22m",
            version = "7.14.2 (stable)",
            boardName = "MikroTik RB4011iGS+ (Demo)",
            cpuLoad = 18,
            freeMemoryBytes = 512L * 1024L * 1024L,
            totalMemoryBytes = 1024L * 1024L * 1024L,
            architecture = "arm64",
            cpuFrequency = "1400 MHz",
            hddFreeBytes = 420L * 1024L * 1024L,
            voltage = "24.1 V",
            temperature = "42°C",
            rxSpeedKbps = 8400.0,
            txSpeedKbps = 3200.0
        )
        _routerBoardInfo.value = com.example.data.model.RouterBoardInfo(
            model = "RB4011iGS+5HacQ2HnD",
            serialNumber = "DEMO99887766",
            currentFirmware = "7.14.2",
            upgradeFirmware = "7.14.2",
            routerboard = true
        )
        // Initialize default realistic profiles
        _profiles.value = listOf(
            HotspotProfile("1", "1 Hour - 500MB", rateLimit = "2M/2M", sharedUsers = 1, sessionTimeout = "1h", price = "200 ر.ي"),
            HotspotProfile("2", "Daily - 2000MB", rateLimit = "4M/4M", sharedUsers = 1, sessionTimeout = "1d", price = "500 ر.ي"),
            HotspotProfile("3", "Weekly - 10GB", rateLimit = "6M/6M", sharedUsers = 2, sessionTimeout = "7d", price = "2000 ر.ي"),
            HotspotProfile("4", "Monthly - VIP 30GB", rateLimit = "10M/10M", sharedUsers = 3, sessionTimeout = "30d", price = "6000 ر.ي")
        )
        populateInitialSampleData()
    }

    private fun populateInitialSampleData() {
        val sampleCards = mutableListOf<HotspotCard>()
        val sampleProfiles = _profiles.value

        sampleCards.add(HotspotCard("c1", "784912", "784912", sampleProfiles[1].name, uptime = "2h 15m", bytesIn = 145 * 1024 * 1024L, bytesOut = 620 * 1024 * 1024L, limitUptime = "1d", limitBytesTotal = 2048 * 1024 * 1024L, price = "500 ر.ي"))
        sampleCards.add(HotspotCard("c2", "319405", "319405", sampleProfiles[0].name, uptime = "42m", bytesIn = 35 * 1024 * 1024L, bytesOut = 280 * 1024 * 1024L, limitUptime = "1h", limitBytesTotal = 500 * 1024 * 1024L, price = "200 ر.ي"))
        sampleCards.add(HotspotCard("c3", "849201", "849201", sampleProfiles[2].name, uptime = "1d 4h", bytesIn = 420 * 1024 * 1024L, bytesOut = 2450 * 1024 * 1024L, limitUptime = "7d", limitBytesTotal = 10240 * 1024 * 1024L, price = "2000 ر.ي"))
        sampleCards.add(HotspotCard("c4", "651829", "651829", sampleProfiles[1].name, uptime = "5h 10m", bytesIn = 80 * 1024 * 1024L, bytesOut = 890 * 1024 * 1024L, limitUptime = "1d", limitBytesTotal = 2048 * 1024 * 1024L, price = "500 ر.ي"))

        sampleCards.add(HotspotCard("c5", "492018", "492018", sampleProfiles[1].name, uptime = "0s", bytesIn = 0, bytesOut = 0, limitUptime = "1d", limitBytesTotal = 2048 * 1024 * 1024L, price = "500 ر.ي"))
        sampleCards.add(HotspotCard("c6", "910283", "910283", sampleProfiles[1].name, uptime = "0s", bytesIn = 0, bytesOut = 0, limitUptime = "1d", limitBytesTotal = 2048 * 1024 * 1024L, price = "500 ر.ي"))
        sampleCards.add(HotspotCard("c7", "182940", "182940", sampleProfiles[0].name, uptime = "0s", bytesIn = 0, bytesOut = 0, limitUptime = "1h", limitBytesTotal = 500 * 1024 * 1024L, price = "200 ر.ي"))
        sampleCards.add(HotspotCard("c8", "502914", "502914", sampleProfiles[2].name, uptime = "0s", bytesIn = 0, bytesOut = 0, limitUptime = "7d", limitBytesTotal = 10240 * 1024 * 1024L, price = "2000 ر.ي"))

        sampleCards.add(HotspotCard("c9", "390124", "390124", sampleProfiles[0].name, uptime = "1h", bytesIn = 95 * 1024 * 1024L, bytesOut = 415 * 1024 * 1024L, limitUptime = "1h", limitBytesTotal = 500 * 1024 * 1024L, price = "200 ر.ي"))

        _cards.value = sampleCards

        _activeUsers.value = listOf(
            HotspotActiveUser("a1", "784912", "192.168.88.210", "D4:6A:A8:12:34:56", "2h 15m", 145 * 1024 * 1024L, 620 * 1024 * 1024L, "http-chap", "21h 45m", "Galaxy S23"),
            HotspotActiveUser("a2", "319405", "192.168.88.145", "BC:D1:D3:55:66:77", "42m", 35 * 1024 * 1024L, 280 * 1024 * 1024L, "http-chap", "18m", "iPhone 14"),
            HotspotActiveUser("a3", "849201", "192.168.88.199", "70:85:C2:88:99:AA", "1d 4h", 420 * 1024 * 1024L, 2450 * 1024 * 1024L, "http-chap", "5d 20h", "Laptop Dell"),
            HotspotActiveUser("a4", "651829", "192.168.88.172", "38:F9:D3:BB:CC:DD", "5h 10m", 80 * 1024 * 1024L, 890 * 1024 * 1024L, "http-chap", "18h 50m", "Redmi Note 12")
        )

        _ipBindings.value = listOf(
            IpBinding("b1", "E8:48:B8:11:22:33", "192.168.88.250", "bypassed", "كاميرا المراقبة الرئيسية"),
            IpBinding("b2", "40:B0:76:44:55:66", "192.168.88.251", "bypassed", "سيرفر المحاسبة")
        )

        // Initialize realistic Network Nodes & Access Points with towers, distribution nodes, and clustered home nodes
        _networkNodes.value = listOf(
            com.example.data.model.NetworkNode(
                id = "node_ap_main",
                name = "برج الإرسال المركزي 1 (الرئيسي)",
                ipAddress = "192.168.88.2",
                macAddress = "D4:CA:6D:AA:11:01",
                interfaceName = "ether2",
                model = "MikroTik NetMetal 5 / Omni",
                role = "برج إرسال رئيسي (Omni)",
                nodeType = com.example.data.model.NetworkNodeType.MAIN_TOWER,
                status = com.example.data.model.NodeStatus.ACTIVE,
                isOnline = true,
                pingMs = 2L,
                connectedUsers = 18,
                uptime = "5d 14h",
                rxSpeedKbps = 8400.0,
                txSpeedKbps = 3200.0,
                totalBytesConsumed = 45_200_000_000L,
                signalDbm = "-54 dBm",
                location = "برج الإرسال المركزي",
                cpuLoadPercent = 38,
                memoryUsagePercent = 42,
                temperature = "44°C",
                voltage = "24.1 V",
                frequency = "5 GHz (5200 MHz)",
                channelWidth = "20/40/80 MHz",
                ssid = "YemenNet_Tower_AP1",
                connectedClients = listOf(
                    com.example.data.model.NodeConnectedClient(
                        id = "nc_1", cardName = "784912", ipAddress = "192.168.88.210", macAddress = "D4:6A:A8:12:34:56",
                        signalDbm = "-52 dBm", ccqRate = "99%", rxRateMbps = 120.0, txRateMbps = 86.0, uptime = "2h 15m",
                        bytesUsed = 765 * 1024 * 1024L,
                        deviceInfo = com.example.data.util.DeviceDetector.detectDevice("D4:6A:A8:12:34:56", "Galaxy S23 Ultra", "784912")
                    ),
                    com.example.data.model.NodeConnectedClient(
                        id = "nc_2", cardName = "319405", ipAddress = "192.168.88.145", macAddress = "BC:D1:D3:55:66:77",
                        signalDbm = "-58 dBm", ccqRate = "95%", rxRateMbps = 72.0, txRateMbps = 54.0, uptime = "4h 10m",
                        bytesUsed = 1250 * 1024 * 1024L,
                        deviceInfo = com.example.data.util.DeviceDetector.detectDevice("BC:D1:D3:55:66:77", "iPhone 15 Pro", "319405")
                    ),
                    com.example.data.model.NodeConnectedClient(
                        id = "nc_3", cardName = "901824", ipAddress = "192.168.88.188", macAddress = "00:E0:4C:88:99:AA",
                        signalDbm = "-61 dBm", ccqRate = "92%", rxRateMbps = 54.0, txRateMbps = 36.0, uptime = "1h 05m",
                        bytesUsed = 430 * 1024 * 1024L,
                        deviceInfo = com.example.data.util.DeviceDetector.detectDevice("00:E0:4C:88:99:AA", "Redmi Note 12", "901824")
                    )
                )
            ),
            com.example.data.model.NetworkNode(
                id = "node_ap_east",
                name = "أكسس بوينت الحارة الشرقية",
                ipAddress = "192.168.88.3",
                macAddress = "D4:CA:6D:BB:22:02",
                interfaceName = "ether3",
                model = "MikroTik cAP ac",
                role = "نقطة توزيع بث (AP)",
                nodeType = com.example.data.model.NetworkNodeType.DISTRIBUTION,
                status = com.example.data.model.NodeStatus.ACTIVE,
                parentTowerId = "node_ap_main",
                parentTowerName = "برج الإرسال المركزي 1",
                isOnline = true,
                pingMs = 3L,
                connectedUsers = 11,
                uptime = "3d 21h",
                rxSpeedKbps = 5200.0,
                txSpeedKbps = 2100.0,
                totalBytesConsumed = 28_100_000_000L,
                signalDbm = "-62 dBm",
                location = "المربع الشرقي",
                cpuLoadPercent = 24,
                memoryUsagePercent = 32,
                temperature = "41°C",
                voltage = "23.8 V",
                frequency = "2.4 GHz (Channel 6)",
                channelWidth = "20/40 MHz",
                ssid = "YemenNet_East_AP",
                connectedClients = listOf(
                    com.example.data.model.NodeConnectedClient(
                        id = "nc_4", cardName = "551209", ipAddress = "192.168.88.132", macAddress = "18:82:A8:77:88:99",
                        signalDbm = "-59 dBm", ccqRate = "96%", rxRateMbps = 65.0, txRateMbps = 45.0, uptime = "3h 40m",
                        bytesUsed = 890 * 1024 * 1024L,
                        deviceInfo = com.example.data.util.DeviceDetector.detectDevice("18:82:A8:77:88:99", "Dell XPS 15", "551209")
                    )
                )
            ),
            com.example.data.model.NetworkNode(
                id = "node_home_1",
                name = "نقطة منزل الشيخ عبد الله",
                ipAddress = "192.168.88.21",
                macAddress = "D4:CA:6D:AA:21:01",
                interfaceName = "wlan1-sta",
                model = "TP-Link Archer C6 (CPE)",
                role = "نقطة منزلية (عميل)",
                nodeType = com.example.data.model.NetworkNodeType.HOME_NODE,
                status = com.example.data.model.NodeStatus.ACTIVE,
                parentTowerId = "node_ap_main",
                parentTowerName = "برج الإرسال المركزي 1",
                isOnline = true,
                pingMs = 5L,
                connectedUsers = 4,
                uptime = "4d 08h",
                rxSpeedKbps = 3200.0,
                txSpeedKbps = 1100.0,
                totalBytesConsumed = 15_400_000_000L,
                signalDbm = "-56 dBm",
                location = "منزل الشيخ عبد الله",
                cpuLoadPercent = 18,
                memoryUsagePercent = 30,
                temperature = "39°C",
                voltage = "12.0 V",
                frequency = "5 GHz",
                channelWidth = "40 MHz",
                ssid = "Home_Abdullah",
                connectedClients = emptyList()
            ),
            com.example.data.model.NetworkNode(
                id = "node_home_2",
                name = "محطة منزل المهندس طارق",
                ipAddress = "192.168.88.22",
                macAddress = "D4:CA:6D:AA:22:02",
                interfaceName = "wlan1-sta",
                model = "MikroTik hEX lite",
                role = "نقطة منزلية (مقطوع النت)",
                nodeType = com.example.data.model.NetworkNodeType.HOME_NODE,
                status = com.example.data.model.NodeStatus.NO_INTERNET,
                parentTowerId = "node_ap_main",
                parentTowerName = "برج الإرسال المركزي 1",
                isOnline = true,
                pingMs = 12L,
                connectedUsers = 2,
                uptime = "1d 04h",
                rxSpeedKbps = 240.0,
                txSpeedKbps = 80.0,
                totalBytesConsumed = 4_200_000_000L,
                signalDbm = "-68 dBm",
                location = "منزل م. طارق",
                cpuLoadPercent = 32,
                memoryUsagePercent = 40,
                temperature = "43°C",
                voltage = "12.1 V",
                frequency = "2.4 GHz",
                channelWidth = "20 MHz",
                ssid = "Home_Tariq_Net",
                connectedClients = emptyList()
            ),
            com.example.data.model.NetworkNode(
                id = "node_home_3",
                name = "نقطة منزل عمار اليرموك",
                ipAddress = "192.168.88.23",
                macAddress = "D4:CA:6D:AA:23:03",
                interfaceName = "ether2",
                model = "Tenda F3 (Station)",
                role = "نقطة منزلية (طافية/مغلقة)",
                nodeType = com.example.data.model.NetworkNodeType.HOME_NODE,
                status = com.example.data.model.NodeStatus.OFFLINE,
                parentTowerId = "node_ap_main",
                parentTowerName = "برج الإرسال المركزي 1",
                isOnline = false,
                pingMs = 0L,
                connectedUsers = 0,
                uptime = "0s (مغلق)",
                rxSpeedKbps = 0.0,
                txSpeedKbps = 0.0,
                totalBytesConsumed = 9_800_000_000L,
                signalDbm = "لا توجد إشارة",
                location = "حي اليرموك - منزل عمار",
                cpuLoadPercent = 0,
                memoryUsagePercent = 0,
                temperature = "--",
                voltage = "0 V",
                frequency = "--",
                channelWidth = "--",
                ssid = "Offline_Node",
                connectedClients = emptyList()
            ),
            com.example.data.model.NetworkNode(
                id = "node_starlink",
                name = "سيرفر Starlink الرئيسي (WAN)",
                ipAddress = "192.168.1.1",
                macAddress = "94:10:3E:11:22:33",
                interfaceName = "ether1-WAN",
                model = "Starlink Terminal Gen 3",
                role = "مصدر الإنترنت الرئيسي (Starlink)",
                nodeType = com.example.data.model.NetworkNodeType.MAIN_TOWER,
                status = com.example.data.model.NodeStatus.ACTIVE,
                isOnline = true,
                pingMs = 24L,
                connectedUsers = 4,
                uptime = "12d 8h",
                rxSpeedKbps = 24500.0,
                txSpeedKbps = 6800.0,
                totalBytesConsumed = 180_000_000_000L,
                signalDbm = "-48 dBm",
                location = "السطح الرئيسي",
                cpuLoadPercent = 15,
                memoryUsagePercent = 28,
                temperature = "39°C",
                voltage = "48.0 V",
                frequency = "Gigabit Ethernet",
                channelWidth = "Full Duplex",
                ssid = "Starlink_Bridge",
                connectedClients = emptyList()
            ),
            com.example.data.model.NetworkNode(
                id = "node_ap_west",
                name = "برج القطاع الغربي 2 (Sector)",
                ipAddress = "192.168.88.4",
                macAddress = "D4:CA:6D:CC:33:03",
                interfaceName = "ether4",
                model = "MikroTik BaseBox 2",
                role = "برج قطاعي رئيسي (Sector)",
                nodeType = com.example.data.model.NetworkNodeType.MAIN_TOWER,
                status = com.example.data.model.NodeStatus.ACTIVE,
                isOnline = true,
                pingMs = 4L,
                connectedUsers = 8,
                uptime = "2d 06h",
                rxSpeedKbps = 3800.0,
                txSpeedKbps = 1400.0,
                totalBytesConsumed = 19_400_000_000L,
                signalDbm = "-66 dBm",
                location = "المربع الغربي",
                cpuLoadPercent = 55,
                memoryUsagePercent = 60,
                temperature = "48°C",
                voltage = "23.5 V",
                frequency = "5 GHz (5180 MHz)",
                channelWidth = "20/40 MHz",
                ssid = "YemenNet_Sector2",
                connectedClients = emptyList()
            ),
            com.example.data.model.NetworkNode(
                id = "node_home_4",
                name = "نقطة منزل بقالة النور",
                ipAddress = "192.168.88.31",
                macAddress = "D4:CA:6D:CC:44:11",
                interfaceName = "wlan1-sta",
                model = "Tenda Nova Mesh",
                role = "نقطة منزلية (عميل)",
                nodeType = com.example.data.model.NetworkNodeType.HOME_NODE,
                status = com.example.data.model.NodeStatus.ACTIVE,
                parentTowerId = "node_ap_west",
                parentTowerName = "برج القطاع الغربي 2",
                isOnline = true,
                pingMs = 7L,
                connectedUsers = 5,
                uptime = "2d 02h",
                rxSpeedKbps = 1850.0,
                txSpeedKbps = 620.0,
                totalBytesConsumed = 8_900_000_000L,
                signalDbm = "-61 dBm",
                location = "بقالة النور - الشارع الغربي",
                cpuLoadPercent = 20,
                memoryUsagePercent = 34,
                temperature = "40°C",
                voltage = "12.0 V",
                frequency = "2.4 GHz",
                channelWidth = "20 MHz",
                ssid = "Baqala_AlNoor",
                connectedClients = emptyList()
            ),
            com.example.data.model.NetworkNode(
                id = "node_ap_north",
                name = "موجه الفرع الشمالي (Point to Point)",
                ipAddress = "192.168.88.5",
                macAddress = "D4:CA:6D:DD:44:04",
                interfaceName = "wlan1-bridge",
                model = "MikroTik SXTsq 5",
                role = "نقطة توزيع (Point to Point)",
                nodeType = com.example.data.model.NetworkNodeType.DISTRIBUTION,
                status = com.example.data.model.NodeStatus.ACTIVE,
                parentTowerId = "node_ap_west",
                parentTowerName = "برج القطاع الغربي 2",
                isOnline = true,
                pingMs = 5L,
                connectedUsers = 6,
                uptime = "1d 18h",
                rxSpeedKbps = 2600.0,
                txSpeedKbps = 900.0,
                totalBytesConsumed = 12_800_000_000L,
                signalDbm = "-59 dBm",
                location = "الفرع الشمالي",
                cpuLoadPercent = 18,
                memoryUsagePercent = 25,
                temperature = "40°C",
                voltage = "24.0 V",
                frequency = "5 GHz (5745 MHz)",
                channelWidth = "40 MHz",
                ssid = "PTP_North_Link",
                connectedClients = emptyList()
            )
        )

        // Initialize detailed user session logs (Active + Inactive/Disconnected)
        _userSessions.value = listOf(
            com.example.data.model.UserSessionRecord(
                id = "sess_1",
                username = "784912",
                ipAddress = "192.168.88.210",
                macAddress = "D4:6A:A8:12:34:56",
                isOnline = true,
                loginTime = "اليوم 10:15 ص",
                logoutTime = "متصل الآن (جلسة نشطة)",
                duration = "2h 15m",
                bytesIn = 145 * 1024 * 1024L,
                bytesOut = 620 * 1024 * 1024L,
                totalBytes = (145 + 620) * 1024 * 1024L,
                terminateReason = "جلسة نشطة حالياً",
                profile = "فئة 500 (يومي 2.5GB)",
                price = "500 ر.ي",
                deviceInfo = com.example.data.util.DeviceDetector.detectDevice("D4:6A:A8:12:34:56", "Galaxy S23 Ultra", "784912"),
                comment = "مستخدم متصل - برج 1"
            ),
            com.example.data.model.UserSessionRecord(
                id = "sess_2",
                username = "319405",
                ipAddress = "192.168.88.145",
                macAddress = "BC:D1:D3:55:66:77",
                isOnline = true,
                loginTime = "اليوم 11:48 ص",
                logoutTime = "متصل الآن (جلسة نشطة)",
                duration = "42m",
                bytesIn = 35 * 1024 * 1024L,
                bytesOut = 280 * 1024 * 1024L,
                totalBytes = (35 + 280) * 1024 * 1024L,
                terminateReason = "جلسة نشطة حالياً",
                profile = "فئة 200 (ساعتان 500MB)",
                price = "200 ر.ي",
                deviceInfo = com.example.data.util.DeviceDetector.detectDevice("BC:D1:D3:55:66:77", "iPhone 14 Pro", "319405"),
                comment = "مستخدم متصل - أكسس بوينت شرق"
            ),
            com.example.data.model.UserSessionRecord(
                id = "sess_3",
                username = "849201",
                ipAddress = "192.168.88.199",
                macAddress = "70:85:C2:88:99:AA",
                isOnline = true,
                loginTime = "أمس 08:30 ص",
                logoutTime = "متصل الآن (جلسة نشطة)",
                duration = "1d 4h",
                bytesIn = 420 * 1024 * 1024L,
                bytesOut = 2450 * 1024 * 1024L,
                totalBytes = (420 + 2450) * 1024 * 1024L,
                terminateReason = "جلسة نشطة حالياً",
                profile = "فئة 2000 (أسبوعي VIP)",
                price = "2000 ر.ي",
                deviceInfo = com.example.data.util.DeviceDetector.detectDevice("70:85:C2:88:99:AA", "Dell XPS 15 Laptop", "849201"),
                comment = "مستخدم دائم VIP"
            ),
            com.example.data.model.UserSessionRecord(
                id = "sess_4",
                username = "651829",
                ipAddress = "192.168.88.172",
                macAddress = "38:F9:D3:BB:CC:DD",
                isOnline = true,
                loginTime = "اليوم 07:20 ص",
                logoutTime = "متصل الآن (جلسة نشطة)",
                duration = "5h 10m",
                bytesIn = 80 * 1024 * 1024L,
                bytesOut = 890 * 1024 * 1024L,
                totalBytes = (80 + 890) * 1024 * 1024L,
                terminateReason = "جلسة نشطة حالياً",
                profile = "فئة 500 (يومي 2.5GB)",
                price = "500 ر.ي",
                deviceInfo = com.example.data.util.DeviceDetector.detectDevice("38:F9:D3:BB:CC:DD", "Xiaomi Redmi Note 12", "651829"),
                comment = "مستخدم متصل - نقطة الغرب"
            ),
            // Disconnected / Inactive Sessions (users who used the card or part of it)
            com.example.data.model.UserSessionRecord(
                id = "sess_disc_1",
                username = "390124",
                ipAddress = "192.168.88.160",
                macAddress = "00:EC:0A:99:AA:BB",
                isOnline = false,
                loginTime = "اليوم 09:10 ص",
                logoutTime = "اليوم 10:10 ص",
                duration = "1h 00m",
                bytesIn = 95 * 1024 * 1024L,
                bytesOut = 415 * 1024 * 1024L,
                totalBytes = 510 * 1024 * 1024L,
                terminateReason = "انتهاء وقت الباقة المحدد (1 ساعة)",
                profile = "فئة 200 (ساعتان 500MB)",
                price = "200 ر.ي",
                deviceInfo = com.example.data.util.DeviceDetector.detectDevice("00:EC:0A:99:AA:BB", "Infinix Hot 30", "390124"),
                comment = "كرت منتهي - مستخدم غير متصل"
            ),
            com.example.data.model.UserSessionRecord(
                id = "sess_disc_2",
                username = "481029",
                ipAddress = "192.168.88.163",
                macAddress = "A4:99:9B:44:55:66",
                isOnline = false,
                loginTime = "أمس 18:20 م",
                logoutTime = "أمس 22:45 م",
                duration = "4h 25m",
                bytesIn = 110 * 1024 * 1024L,
                bytesOut = 1240 * 1024 * 1024L,
                totalBytes = 1350 * 1024 * 1024L,
                terminateReason = "تسجيل خروج يدوي من المستخدم (رصيد متبقي 700MB)",
                profile = "فئة 500 (يومي 2.5GB)",
                price = "500 ر.ي",
                deviceInfo = com.example.data.util.DeviceDetector.detectDevice("A4:99:9B:44:55:66", "Huawei Nova 11", "481029"),
                comment = "كرت مستخدم جزئياً - رصيد صالح"
            ),
            com.example.data.model.UserSessionRecord(
                id = "sess_disc_3",
                username = "950281",
                ipAddress = "192.168.88.188",
                macAddress = "24:4B:FE:77:88:99",
                isOnline = false,
                loginTime = "أمس 14:00 م",
                logoutTime = "أمس 19:30 م",
                duration = "5h 30m",
                bytesIn = 230 * 1024 * 1024L,
                bytesOut = 2330 * 1024 * 1024L,
                totalBytes = 2560 * 1024 * 1024L,
                terminateReason = "استهلاك كامل حجم البيانات (2.5 GB)",
                profile = "فئة 500 (يومي 2.5GB)",
                price = "500 ر.ي",
                deviceInfo = com.example.data.util.DeviceDetector.detectDevice("24:4B:FE:77:88:99", "Realme 11 Pro", "950281"),
                comment = "كرت منتهي الاستهلاك"
            ),
            com.example.data.model.UserSessionRecord(
                id = "sess_disc_4",
                username = "172948",
                ipAddress = "192.168.88.155",
                macAddress = "B4:2E:99:11:00:22",
                isOnline = false,
                loginTime = "قبل يومين 16:00",
                logoutTime = "قبل يومين 18:30",
                duration = "2h 30m",
                bytesIn = 65 * 1024 * 1024L,
                bytesOut = 540 * 1024 * 1024L,
                totalBytes = 605 * 1024 * 1024L,
                terminateReason = "انقطاع إشارة الواي فاي / خروج من التغطية",
                profile = "فئة 300 (6 ساعات 1GB)",
                price = "300 ر.ي",
                deviceInfo = com.example.data.util.DeviceDetector.detectDevice("B4:2E:99:11:00:22", "HP Laptop Windows 11", "172948"),
                comment = "كرت مستخدم جزئياً"
            )
        )

        // Activity Events Log
        _activityEvents.value = listOf(
            com.example.data.model.UserActivityEvent(
                id = "evt_1",
                username = "319405",
                eventType = "تسجيل دخول",
                timestamp = "اليوم 11:48 ص",
                details = "تسجيل دخول ناجح عبر HTTP-CHAP (باقة 200 ر.ي)",
                ipAddress = "192.168.88.145",
                macAddress = "BC:D1:D3:55:66:77",
                deviceInfo = com.example.data.util.DeviceDetector.detectDevice("BC:D1:D3:55:66:77", "iPhone 14 Pro", "319405")
            ),
            com.example.data.model.UserActivityEvent(
                id = "evt_2",
                username = "784912",
                eventType = "تسجيل دخول",
                timestamp = "اليوم 10:15 ص",
                details = "تسجيل دخول ناجح (باقة 500 ر.ي - يوم كامل)",
                ipAddress = "192.168.88.210",
                macAddress = "D4:6A:A8:12:34:56",
                deviceInfo = com.example.data.util.DeviceDetector.detectDevice("D4:6A:A8:12:34:56", "Galaxy S23 Ultra", "784912")
            ),
            com.example.data.model.UserActivityEvent(
                id = "evt_3",
                username = "390124",
                eventType = "تسجيل خروج",
                timestamp = "اليوم 10:10 ص",
                details = "انتهاء مدة الجلسة المحددة (1 ساعة) واستهلاك 510MB",
                ipAddress = "192.168.88.160",
                macAddress = "00:EC:0A:99:AA:BB",
                deviceInfo = com.example.data.util.DeviceDetector.detectDevice("00:EC:0A:99:AA:BB", "Infinix Hot 30", "390124")
            ),
            com.example.data.model.UserActivityEvent(
                id = "evt_4",
                username = "651829",
                eventType = "تسجيل دخول",
                timestamp = "اليوم 07:20 ص",
                details = "تسجيل دخول نشط عبر البرج الغربي",
                ipAddress = "192.168.88.172",
                macAddress = "38:F9:D3:BB:CC:DD",
                deviceInfo = com.example.data.util.DeviceDetector.detectDevice("38:F9:D3:BB:CC:DD", "Xiaomi Redmi Note 12", "651829")
            ),
            com.example.data.model.UserActivityEvent(
                id = "evt_5",
                username = "481029",
                eventType = "تسجيل خروج",
                timestamp = "أمس 22:45 م",
                details = "تسجيل خروج من المستخدم، رصيد متبقي 700MB",
                ipAddress = "192.168.88.163",
                macAddress = "A4:99:9B:44:55:66",
                deviceInfo = com.example.data.util.DeviceDetector.detectDevice("A4:99:9B:44:55:66", "Huawei Nova 11", "481029")
            )
        )
    }

    sealed class VerifyConnectOutcome {
        data class MikroTikSuccess(val resolvedConfig: RouterConnectionConfig) : VerifyConnectOutcome()
        data class WebPortalDetected(
            val url: String,
            val serverName: String,
            val isAplusWifi: Boolean,
            val description: String,
            val port: Int,
            val useHttps: Boolean,
            val targetPathUrl: String? = null,
            val isMikroTikWebFig: Boolean = false
        ) : VerifyConnectOutcome()
        data class Failure(
            val message: String,
            val fallbackPortalUrl: String? = null
        ) : VerifyConnectOutcome()
    }

    private enum class CandidateProto {
        SOCKET_API,
        REST_HTTP
    }

    private data class EndpointCandidate(
        val proto: CandidateProto,
        val port: Int,
        val useHttps: Boolean
    )

    private sealed class RaceProtocolWinner {
        data class SocketSuccess(val config: RouterConnectionConfig) : RaceProtocolWinner()
        data class RestSuccess(
            val config: RouterConnectionConfig,
            val baseUrl: String,
            val credential: String,
            val resourceBody: String
        ) : RaceProtocolWinner()
    }

    private sealed class WebEndpointInspection {
        data class CloudWebPortal(
            val url: String,
            val port: Int,
            val useHttps: Boolean,
            val isAplusWifi: Boolean,
            val title: String,
            val targetPathUrl: String? = null
        ) : WebEndpointInspection()
        data class MikroTikWebFig(val url: String, val port: Int, val useHttps: Boolean) : WebEndpointInspection()
        data object None : WebEndpointInspection()
    }

    private fun inspectWebEndpoint(
        host: String,
        openPorts: List<Int>,
        preferredPort: Int,
        preferredHttps: Boolean,
        preferredPath: String? = null
    ): WebEndpointInspection {
        val candidatePorts = buildList {
            if (preferredPort !in listOf(8728, 8729) && preferredPort > 0) add(preferredPort to preferredHttps)
            if (443 in openPorts || preferredHttps) add(443 to true)
            if (80 in openPorts) add(80 to false)
            if (8080 in openPorts) add(8080 to false)
            if (openPorts.isEmpty()) {
                add(443 to true)
                add(80 to false)
            }
        }.distinct()

        val cleanPath = preferredPath?.trim()?.takeIf { it.isNotBlank() && it != "/" }?.let {
            if (it.startsWith("/")) it else "/$it"
        }

        val isAplusHost = host.contains("apluswifi.com", ignoreCase = true)
        for ((p, isHttps) in candidatePorts) {
            val scheme = if (isHttps) "https" else "http"
            val defaultPort = (isHttps && p == 443) || (!isHttps && p == 80)
            val origin = if (defaultPort) "$scheme://$host" else "$scheme://$host:$p"
            val candidateUrls = if (cleanPath != null) {
                listOf("$origin$cleanPath", "$origin/")
            } else {
                listOf("$origin/")
            }
            val expectedTargetUrl = if (cleanPath != null) "$origin$cleanPath" else null

            for (url in candidateUrls) {
                try {
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", "Mozilla/5.0 (Android) NetManager/1.0")
                        .build()
                    clientForHost(host, isProbe = true).newCall(req).execute().use { resp ->
                        val code = resp.code
                        val contentType = resp.header("Content-Type").orEmpty()
                        val bodySnippet = runCatching { resp.peekBody(8192L).string() }.getOrDefault("")
                        val finalUrl = resp.request.url.toString()
                        val isHtmlOrWeb = contentType.contains("html", ignoreCase = true) ||
                            bodySnippet.contains("<html", ignoreCase = true) ||
                            bodySnippet.contains("<!doctype", ignoreCase = true) ||
                            code in 200..399

                        if (isHtmlOrWeb && bodySnippet.isNotBlank()) {
                            val lower = bodySnippet.lowercase()
                            val isWebFig = lower.contains("routeros router configuration") ||
                                lower.contains("webfig") ||
                                (lower.contains("mikrotik") && lower.contains("winbox"))
                            if (isWebFig) {
                                return WebEndpointInspection.MikroTikWebFig(finalUrl.ifBlank { url }, p, isHttps)
                            }
                            val titleMatch = Regex("""(?is)<title>(.*?)</title>""").find(bodySnippet)?.groupValues?.getOrNull(1)?.trim().orEmpty()
                            val isAplus = isAplusHost || lower.contains("apluswifi") || lower.contains("aplus")
                            return WebEndpointInspection.CloudWebPortal(
                                url = finalUrl.ifBlank { url },
                                port = p,
                                useHttps = isHttps,
                                isAplusWifi = isAplus,
                                title = titleMatch,
                                targetPathUrl = expectedTargetUrl
                            )
                        }
                    }
                } catch (_: Exception) {}
            }
        }

        if (isAplusHost) {
            val baseTarget = cleanPath?.let { "https://$host$it" } ?: "https://$host/"
            return WebEndpointInspection.CloudWebPortal(
                url = baseTarget,
                port = 443,
                useHttps = true,
                isAplusWifi = true,
                title = "APlusWiFi Control Panel",
                targetPathUrl = cleanPath?.let { "https://$host$it" }
            )
        }
        return WebEndpointInspection.None
    }

    private fun buildWebPortalOutcome(
        inspection: WebEndpointInspection,
        cleanConfig: RouterConnectionConfig
    ): VerifyConnectOutcome? {
        return when (inspection) {
            is WebEndpointInspection.CloudWebPortal -> {
                val label = if (inspection.isAplusWifi) {
                    "لوحة تحكم APlusWiFi السحابية"
                } else {
                    inspection.title.ifBlank { "لوحة تحكم السيرفر عبر الويب" }
                }
                VerifyConnectOutcome.WebPortalDetected(
                    url = inspection.url,
                    serverName = cleanConfig.name.ifBlank { cleanConfig.ipAddress },
                    isAplusWifi = inspection.isAplusWifi,
                    description = "تم التعرف على السيرفر (${cleanConfig.ipAddress}) كـ $label.",
                    port = inspection.port,
                    useHttps = inspection.useHttps,
                    targetPathUrl = inspection.targetPathUrl,
                    isMikroTikWebFig = false
                )
            }
            is WebEndpointInspection.MikroTikWebFig -> {
                VerifyConnectOutcome.WebPortalDetected(
                    url = inspection.url,
                    serverName = cleanConfig.name.ifBlank { "راوتر ${cleanConfig.ipAddress}" },
                    isAplusWifi = false,
                    description = "تم الوصول إلى واجهة WebFig لراوتر ميكروتك (${cleanConfig.ipAddress}) وفتحها مباشرة.",
                    port = inspection.port,
                    useHttps = inspection.useHttps,
                    targetPathUrl = inspection.url,
                    isMikroTikWebFig = true
                )
            }
            WebEndpointInspection.None -> null
        }
    }

    suspend fun verifyAndConnect(config: RouterConnectionConfig): Result<Boolean> {
        return when (val outcome = verifyAndConnectSmart(config)) {
            is VerifyConnectOutcome.MikroTikSuccess -> Result.success(true)
            is VerifyConnectOutcome.WebPortalDetected -> Result.failure(Exception(outcome.description))
            is VerifyConnectOutcome.Failure -> Result.failure(Exception(outcome.message))
        }
    }

    suspend fun verifyAndConnectSmart(config: RouterConnectionConfig): VerifyConnectOutcome {
        return withContext(Dispatchers.IO) {
            try {
                initialSyncJob?.cancel()
                val sessionId = ++connectionSessionId
                lastUmHistoryFetchMs = 0L
                lastSyncedUmSessionsSignature = 0
                cardTimestampCache.clear()
                umEarliestSessionTimestamps.clear()
                resetTrafficCalculationState()
                _lastSyncError.value = null

                lastFullSyncTimeMs = 0L
                val parsedHost = RouterConnectionParser.normalizeHostInput(config.ipAddress)
                val resolvedHost = parsedHost.host.ifBlank { config.ipAddress.trim() }
                val resolvedPort = parsedHost.explicitPort ?: config.port
                val resolvedHttps = parsedHost.inferredHttps ?: config.useHttps || (resolvedPort == 443 || resolvedPort == 8729)

                val effectivePath = parsedHost.rawPath ?: config.preferredPath
                val cleanConfig = config.copy(
                    ipAddress = resolvedHost,
                    port = resolvedPort,
                    useHttps = resolvedHttps,
                    preferredPath = effectivePath,
                    username = RouterConnectionParser.stripInvisibleAndChatPrefix(config.username),
                    password = config.password.trim()
                )
                val isDifferentRouter = activeRouterIp.isNotBlank() &&
                    !activeRouterIp.equals(cleanConfig.ipAddress, ignoreCase = true)
                activeConfig = cleanConfig
                activeRouterIp = cleanConfig.ipAddress

                if (cleanConfig.isDemoMode) {
                    routerOsApiClient.disconnect()
                    isApiSocketMode = false
                    customAddedNodes.clear()
                    deletedNodeIds.clear()
                    deletedNodeKeys.clear()
                    delay(300)
                    populateDemoData()
                    adaptDataToConfig(cleanConfig)
                    return@withContext VerifyConnectOutcome.MikroTikSuccess(cleanConfig)
                }

                if (cleanConfig.ipAddress.isBlank()) {
                    return@withContext VerifyConnectOutcome.Failure("يرجى إدخال عنوان IP أو اسم الدومين الخاص بالراوتر أو السيرفر.")
                }

                // Clear state if switching away from demo mode or connecting to a different router IP
                val isPreviousDemo = _resourceState.value.boardName.contains("Demo", ignoreCase = true) ||
                    _cards.value.any { it.id.startsWith("demo_") } ||
                    _networkNodes.value.any { it.id.startsWith("node_home_") || it.id == "node_ap_main" }
                if (isPreviousDemo || isDifferentRouter) {
                    _resourceState.value = RouterResource()
                    _routerBoardInfo.value = com.example.data.model.RouterBoardInfo()
                    _cards.value = emptyList()
                    _activeUsers.value = emptyList()
                    _profiles.value = emptyList()
                    _ipBindings.value = emptyList()
                    _networkNodes.value = emptyList()
                    _hotspotServers.value = emptyList()
                    _ipPools.value = emptyList()
                    _interfaceStats.value = emptyList()
                    _userSessions.value = emptyList()
                    _activityEvents.value = emptyList()
                    _adminUsers.value = emptyList()
                    _auditLogs.value = emptyList()
                    _systemLogs.value = emptyList()
                    _bandwidthHistory.value = emptyList()
                    customAddedNodes.clear()
                    deletedNodeIds.clear()
                    deletedNodeKeys.clear()
                    lastKnownUserTelemetry.clear()
                }
                try {
                    appDao?.purgeDemoNodes()
                    appDao?.deleteUnscopedLegacyNodes()
                } catch (_: Exception) {}

                // Explicit Direct RouterOS API Mode (Auto MikroTik Mode): bypasses all cloud/web portal inspection and browser redirects
                if (cleanConfig.directApiOnly) {
                    return@withContext connectDirectViaRouterOsApiInternal(cleanConfig, sessionId)
                }

                val isAplusDomain = cleanConfig.ipAddress.contains("apluswifi.com", ignoreCase = true)
                val isExplicitCloudWebUrl = (isAplusDomain ||
                    ((parsedHost.rawScheme == "https" || parsedHost.rawScheme == "http") &&
                        !effectivePath.isNullOrBlank() &&
                        !effectivePath.startsWith("/rest", ignoreCase = true))) &&
                    cleanConfig.port !in listOf(8728, 8729)

                // Fast path when user explicitly picks Custom Domain / Platform Browser mode or known cloud SaaS portals
                if (cleanConfig.preferWebPortal || isExplicitCloudWebUrl) {
                    routerOsApiClient.disconnect()
                    isApiSocketMode = false
                    val preferredWebPort = if (cleanConfig.port in listOf(8728, 8729)) {
                        if (cleanConfig.useHttps) 443 else 80
                    } else {
                        cleanConfig.port
                    }
                    val preferredWebHttps = parsedHost.inferredHttps ?: (preferredWebPort == 443 || (cleanConfig.useHttps && preferredWebPort != 80))
                    val directInspection = inspectWebEndpoint(
                        host = cleanConfig.ipAddress,
                        openPorts = emptyList(),
                        preferredPort = preferredWebPort,
                        preferredHttps = preferredWebHttps,
                        preferredPath = cleanConfig.preferredPath
                    )
                    buildWebPortalOutcome(directInspection, cleanConfig)?.let {
                        return@withContext it
                    }
                    if (isAplusDomain || cleanConfig.preferWebPortal) {
                        val cleanPath = effectivePath?.trim()?.takeIf { it.isNotBlank() && it != "/" }?.let {
                            if (it.startsWith("/")) it else "/$it"
                        }.orEmpty()
                        val scheme = if (preferredWebHttps) "https" else "http"
                        val defaultPort = (preferredWebHttps && preferredWebPort == 443) || (!preferredWebHttps && preferredWebPort == 80)
                        val origin = if (defaultPort || preferredWebPort <= 0) {
                            "$scheme://${cleanConfig.ipAddress}"
                        } else {
                            "$scheme://${cleanConfig.ipAddress}:$preferredWebPort"
                        }
                        val fullUrl = "$origin${if (cleanPath.isNotBlank()) cleanPath else "/"}"
                        return@withContext VerifyConnectOutcome.WebPortalDetected(
                            url = fullUrl,
                            serverName = cleanConfig.name.ifBlank { cleanConfig.ipAddress },
                            isAplusWifi = isAplusDomain,
                            description = if (isAplusDomain) {
                                "تم التعرف على السيرفر (${cleanConfig.ipAddress}) كـ لوحة تحكم APlusWiFi السحابية."
                            } else {
                                "تم فتح عنوان المنصة (${cleanConfig.ipAddress}) عبر المتصفح المدمج."
                            },
                            port = if (preferredWebPort > 0) preferredWebPort else if (preferredWebHttps) 443 else 80,
                            useHttps = preferredWebHttps,
                            targetPathUrl = cleanPath.takeIf { it.isNotBlank() }?.let { "$origin$it" },
                            isMikroTikWebFig = false
                        )
                    }
                }

                // Direct, single-stage protocol candidates (no sequential DNS/port-scan pre-stage so MikroTik PSD never triggers)
                val socketCandidates = mutableListOf<EndpointCandidate>()
                val restCandidates = mutableListOf<EndpointCandidate>()
                fun addSocketCandidate(port: Int, useTls: Boolean) {
                    val c = EndpointCandidate(CandidateProto.SOCKET_API, port, useTls)
                    if (c !in socketCandidates) socketCandidates.add(c)
                }
                fun addRestCandidate(port: Int, useHttps: Boolean) {
                    val c = EndpointCandidate(CandidateProto.REST_HTTP, port, useHttps)
                    if (c !in restCandidates) restCandidates.add(c)
                }

                when (cleanConfig.port) {
                    8728 -> addSocketCandidate(8728, false)
                    8729 -> addSocketCandidate(8729, true)
                    443 -> addRestCandidate(443, true)
                    80, 8080 -> {
                        addRestCandidate(cleanConfig.port, cleanConfig.useHttps)
                        if (cleanConfig.useHttps) addRestCandidate(cleanConfig.port, false)
                    }
                    else -> {
                        if (cleanConfig.useHttps) {
                            addRestCandidate(cleanConfig.port, true)
                            addSocketCandidate(cleanConfig.port, true)
                        } else {
                            addSocketCandidate(cleanConfig.port, false)
                            addRestCandidate(cleanConfig.port, false)
                        }
                    }
                }

                if (cleanConfig.autoDetectProtocol) {
                    addSocketCandidate(8728, false)
                    addSocketCandidate(8729, true)
                    addRestCandidate(443, true)
                    addRestCandidate(80, false)
                }

                val isLocalTarget = RouterConnectionParser.isPrivateOrLocalIpv4(cleanConfig.ipAddress)
                val socketTimeoutMs = if (isLocalTarget) 4500 else 9500

                val authRejectedRef = java.util.concurrent.atomic.AtomicReference<String?>(null)
                val lastSslRef = java.util.concurrent.atomic.AtomicReference<String?>(null)
                val dnsFailedRef = java.util.concurrent.atomic.AtomicBoolean(false)
                val winnerClaimed = java.util.concurrent.atomic.AtomicBoolean(false)
                val winnerRef = java.util.concurrent.atomic.AtomicReference<RaceProtocolWinner?>(null)
                val webInspectionRef = java.util.concurrent.atomic.AtomicReference<WebEndpointInspection?>(null)
                val raceStartMs = System.currentTimeMillis()

                // Race Socket API worker, OkHttp REST worker, and Web Endpoint inspector in parallel
                coroutineScope {
                    var socketJob: Job? = null
                    var restJob: Job? = null
                    var webJob: Job? = null

                    socketJob = launch(Dispatchers.IO) {
                        for ((idx, candidate) in socketCandidates.withIndex()) {
                            if (winnerClaimed.get() || authRejectedRef.get() != null) break
                            val socketResult = routerOsApiClient.connectAndLogin(
                                host = cleanConfig.ipAddress,
                                port = candidate.port,
                                username = cleanConfig.username,
                                password = cleanConfig.password,
                                timeoutMs = socketTimeoutMs,
                                useTls = candidate.useHttps || candidate.port == 8729
                            )
                            if (socketResult.isSuccess) {
                                val workingConfig = cleanConfig.copy(
                                    port = candidate.port,
                                    useHttps = candidate.useHttps || candidate.port == 8729
                                )
                                if (winnerClaimed.compareAndSet(false, true)) {
                                    winnerRef.set(RaceProtocolWinner.SocketSuccess(workingConfig))
                                    restJob?.cancel()
                                    webJob?.cancel()
                                } else {
                                    routerOsApiClient.disconnect()
                                }
                                break
                            } else {
                                val throwable = socketResult.exceptionOrNull()
                                if (throwable is java.net.UnknownHostException) {
                                    dnsFailedRef.set(true)
                                    break
                                }
                                val err = throwable?.message.orEmpty()
                                val timedOut = throwable is java.net.SocketTimeoutException ||
                                    err.contains("timed out", ignoreCase = true) ||
                                    err.contains("انتهى وقت", ignoreCase = true)
                                if (!timedOut &&
                                    (err.contains("بيانات الدخول") ||
                                        err.contains("المصادقة") ||
                                        err.contains("كلمة المرور") ||
                                        err.contains("invalid user", ignoreCase = true))
                                ) {
                                    authRejectedRef.compareAndSet(null, err)
                                    restJob?.cancel()
                                    webJob?.cancel()
                                    break
                                }
                                if (err.contains("SSL", ignoreCase = true)) {
                                    lastSslRef.compareAndSet(null, err)
                                }
                                // Only skip 8729 if plain 8728 timed out AND autoDetectProtocol was disabled
                                if (timedOut && idx == 0 && !cleanConfig.autoDetectProtocol && !cleanConfig.useHttps && cleanConfig.port != 8729) {
                                    break
                                }
                            }
                        }
                    }

                    restJob = launch(Dispatchers.IO) {
                        val credential = Credentials.basic(cleanConfig.username, cleanConfig.password)
                        coroutineScope {
                            restCandidates.forEach { candidate ->
                                launch {
                                    if (winnerClaimed.get() || authRejectedRef.get() != null) return@launch
                                    val protocol = if (candidate.useHttps) "https" else "http"
                                    val baseUrl = "$protocol://${cleanConfig.ipAddress}:${candidate.port}"
                                    try {
                                        val request = Request.Builder()
                                            .url("$baseUrl/rest/system/resource")
                                            .header("Authorization", credential)
                                            .build()

                                        clientForHost(cleanConfig.ipAddress, isProbe = true).newCall(request).execute().use { response ->
                                            if (response.isSuccessful) {
                                                val body = response.body?.string().orEmpty()
                                                if (body.trimStart().startsWith("{")) {
                                                    val workingConfig = cleanConfig.copy(
                                                        port = candidate.port,
                                                        useHttps = candidate.useHttps
                                                    )
                                                    if (winnerClaimed.compareAndSet(false, true)) {
                                                        winnerRef.set(
                                                            RaceProtocolWinner.RestSuccess(
                                                                config = workingConfig,
                                                                baseUrl = baseUrl,
                                                                credential = credential,
                                                                resourceBody = body
                                                            )
                                                        )
                                                        socketJob?.cancel()
                                                        webJob?.cancel()
                                                    }
                                                    return@launch
                                                }
                                            } else if (response.code == 401 || response.code == 403) {
                                                val errBody = runCatching { response.peekBody(2048L).string().trimStart() }.getOrDefault("")
                                                if (errBody.startsWith("{") || response.header("WWW-Authenticate").orEmpty().contains("Basic", ignoreCase = true)) {
                                                    authRejectedRef.compareAndSet(
                                                        null,
                                                        "خطأ في بيانات الدخول: اسم المستخدم أو كلمة المرور غير صحيحة للاتصال بـ REST API في الراوتر."
                                                    )
                                                    socketJob?.cancel()
                                                    webJob?.cancel()
                                                    return@launch
                                                }
                                            }
                                        }
                                    } catch (e: javax.net.ssl.SSLException) {
                                        lastSslRef.compareAndSet(
                                            null,
                                            "فشل التفاوض الأمني HTTPS على المنفذ (${candidate.port}): شهادة غير موثوقة أو غير صالحة."
                                        )
                                    } catch (e: java.net.UnknownHostException) {
                                        dnsFailedRef.set(true)
                                    } catch (_: Exception) {}
                                }
                            }
                        }
                    }

                    webJob = launch(Dispatchers.IO) {
                        val inspected = inspectWebEndpoint(
                            host = cleanConfig.ipAddress,
                            openPorts = emptyList(),
                            preferredPort = cleanConfig.port,
                            preferredHttps = cleanConfig.useHttps,
                            preferredPath = cleanConfig.preferredPath
                        )
                        if (inspected !is WebEndpointInspection.None) {
                            webInspectionRef.compareAndSet(null, inspected)
                            // Never cancel MikroTik API socket attempts for local IPs or API ports (Hotspot login pages often respond HTTP 200 on port 80!)
                            val canShortCircuitSocket = !isLocalTarget &&
                                cleanConfig.port !in listOf(8728, 8729) &&
                                inspected is WebEndpointInspection.CloudWebPortal &&
                                !winnerClaimed.get()
                            if (canShortCircuitSocket) {
                                val elapsed = System.currentTimeMillis() - raceStartMs
                                val remainingGrace = (1100L - elapsed).coerceAtLeast(0L)
                                if (remainingGrace > 0L) delay(remainingGrace)
                                if (!winnerClaimed.get() && authRejectedRef.get() == null) {
                                    restJob?.join()
                                    if (!winnerClaimed.get() && authRejectedRef.get() == null) {
                                        socketJob?.cancel()
                                    }
                                }
                            }
                        }
                    }

                    socketJob.join()
                    restJob.join()
                    if (winnerRef.get() == null && authRejectedRef.get() == null) {
                        webJob.join()
                    } else {
                        webJob.cancel()
                    }
                }

                when (val winner = winnerRef.get()) {
                    is RaceProtocolWinner.SocketSuccess -> {
                        activeConfig = winner.config
                        isApiSocketMode = true
                        var initialSyncError: Exception? = null
                        syncMutex.withLock {
                            if (connectionSessionId == sessionId && activeConfig != null) {
                                try {
                                    fetchLiveRouterDataFromSocket()
                                } catch (e: Exception) {
                                    _lastSyncError.value = e.message
                                    initialSyncError = e
                                }
                            }
                        }
                        return@withContext if (initialSyncError != null) {
                            VerifyConnectOutcome.Failure(initialSyncError?.message ?: "تعذر جلب البيانات من الراوتر")
                        } else {
                            VerifyConnectOutcome.MikroTikSuccess(winner.config)
                        }
                    }
                    is RaceProtocolWinner.RestSuccess -> {
                        parseResource(winner.resourceBody)
                        routerOsApiClient.disconnect()
                        isApiSocketMode = false
                        activeConfig = winner.config
                        var restSyncError: Exception? = null
                        syncMutex.withLock {
                            if (connectionSessionId == sessionId && activeConfig != null) {
                                try {
                                    fetchLiveRouterData(winner.baseUrl, winner.credential)
                                } catch (e: Exception) {
                                    _lastSyncError.value = e.message
                                    restSyncError = e
                                }
                            }
                        }
                        return@withContext if (restSyncError != null) {
                            VerifyConnectOutcome.Failure(restSyncError?.message ?: "تعذر جلب بيانات REST من الراوتر")
                        } else {
                            VerifyConnectOutcome.MikroTikSuccess(winner.config)
                        }
                    }
                    null -> {}
                }

                val rejectedAuth = authRejectedRef.get()
                if (rejectedAuth != null) {
                    return@withContext VerifyConnectOutcome.Failure(rejectedAuth)
                }

                // Custom Server / Domain / Platform Mode fallback (directApiOnly == false):
                // Open WebPortal when API & REST did not succeed and a web platform or explicit HTTP/HTTPS portal responded.
                val webInspection = webInspectionRef.get() ?: inspectWebEndpoint(
                    host = cleanConfig.ipAddress,
                    openPorts = emptyList(),
                    preferredPort = cleanConfig.port,
                    preferredHttps = cleanConfig.useHttps,
                    preferredPath = cleanConfig.preferredPath
                )
                val isExplicitWebTarget = parsedHost.rawScheme in listOf("http", "https") ||
                    cleanConfig.port in listOf(80, 443, 8080) ||
                    !cleanConfig.autoDetectProtocol
                val shouldOpenPortalOutcome = when (webInspection) {
                    is WebEndpointInspection.CloudWebPortal ->
                        cleanConfig.port !in listOf(8728, 8729)
                    is WebEndpointInspection.MikroTikWebFig ->
                        cleanConfig.port !in listOf(8728, 8729) && isExplicitWebTarget
                    WebEndpointInspection.None -> false
                }
                val portalOutcome = buildWebPortalOutcome(webInspection, cleanConfig)
                if (shouldOpenPortalOutcome && portalOutcome != null) {
                    return@withContext portalOutcome
                }
                val fallbackPortalUrl = (portalOutcome as? VerifyConnectOutcome.WebPortalDetected)?.url

                val lastSslMsg = lastSslRef.get()
                val extraSslNote = if (lastSslMsg != null) "\n($lastSslMsg)" else ""
                val errorMsg = if (dnsFailedRef.get() && !RouterConnectionParser.isIpv4(cleanConfig.ipAddress)) {
                    "تعذر الوصول إلى النطاق (${cleanConfig.ipAddress}). تأكد من صحة اسم الدومين ومن توفر اتصال بالإنترنت أو الشبكة المحلية."
                } else {
                    "تعذر الاتصال بالسيرفر أو الراوتر (${cleanConfig.ipAddress}).$extraSslNote\nتأكد من اتصال جهازك بنفس شبكة الراوتر أو بالإنترنت، ومن صحة العنوان وبيانات الدخول."
                }
                return@withContext VerifyConnectOutcome.Failure(errorMsg, fallbackPortalUrl = fallbackPortalUrl)
            } catch (e: Exception) {
                VerifyConnectOutcome.Failure("فشل الاتصال: ${e.localizedMessage ?: e.message}")
            }
        }
    }

    /**
     * Direct RouterOS Binary API Connection (Port 8728 / 8729 or custom API port).
     * Strictly guarantees zero cloud/web portal fallback and fast IP timeouts.
     */
    suspend fun connectDirectViaRouterOsApi(config: RouterConnectionConfig): VerifyConnectOutcome {
        return withContext(Dispatchers.IO) {
            try {
                initialSyncJob?.cancel()
                val sessionId = ++connectionSessionId
                lastUmHistoryFetchMs = 0L
                lastSyncedUmSessionsSignature = 0
                cardTimestampCache.clear()
                umEarliestSessionTimestamps.clear()
                resetTrafficCalculationState()
                _lastSyncError.value = null
                lastFullSyncTimeMs = 0L

                val parsedHost = RouterConnectionParser.normalizeHostInput(config.ipAddress)
                val resolvedHost = parsedHost.host.ifBlank { config.ipAddress.trim() }
                val rawPort = parsedHost.explicitPort ?: config.port
                val effectivePort = if (rawPort in listOf(80, 443, 8080) || rawPort <= 0) {
                    if (config.useHttps) 8729 else 8728
                } else {
                    rawPort
                }
                val cleanConfig = config.copy(
                    ipAddress = resolvedHost,
                    port = effectivePort,
                    useHttps = effectivePort == 8729 || (config.useHttps && effectivePort != 8728),
                    username = RouterConnectionParser.stripInvisibleAndChatPrefix(config.username),
                    password = config.password.trim(),
                    directApiOnly = true
                )
                activeConfig = cleanConfig
                activeRouterIp = cleanConfig.ipAddress

                connectDirectViaRouterOsApiInternal(cleanConfig, sessionId)
            } catch (e: Exception) {
                VerifyConnectOutcome.Failure("فشل الاتصال المباشر عبر API: ${e.localizedMessage ?: e.message}")
            }
        }
    }

    private suspend fun connectDirectViaRouterOsApiInternal(
        cleanConfig: RouterConnectionConfig,
        sessionId: Long
    ): VerifyConnectOutcome {
        if (cleanConfig.ipAddress.isBlank()) {
            return VerifyConnectOutcome.Failure("يرجى إدخال عنوان IP أو اسم المضيف للراوتر للاتصال المباشر.")
        }

        // Disconnect any previous session cleanly before establishing a direct native API socket
        routerOsApiClient.disconnect()
        isApiSocketMode = false

        val originalPort = cleanConfig.port
        val isExplicitHttpPort = originalPort in listOf(80, 443, 8080, 8443)
        val primaryPort = when {
            isExplicitHttpPort || originalPort <= 0 ->
                if (cleanConfig.useHttps) 8729 else 8728
            else -> originalPort
        }
        val primaryTls = primaryPort == 8729 || (cleanConfig.useHttps && primaryPort != 8728)

        val apiCandidates = mutableListOf<EndpointCandidate>()
        apiCandidates.add(EndpointCandidate(CandidateProto.SOCKET_API, primaryPort, primaryTls))
        if (cleanConfig.autoDetectProtocol) {
            when (primaryPort) {
                8728 -> apiCandidates.add(EndpointCandidate(CandidateProto.SOCKET_API, 8729, true))
                8729 -> apiCandidates.add(EndpointCandidate(CandidateProto.SOCKET_API, 8728, false))
                else -> {
                    // Custom API port fallback: try alternate TLS on same custom port, then standard 8728/8729
                    apiCandidates.add(EndpointCandidate(CandidateProto.SOCKET_API, primaryPort, !primaryTls))
                    apiCandidates.add(EndpointCandidate(CandidateProto.SOCKET_API, 8728, false))
                    apiCandidates.add(EndpointCandidate(CandidateProto.SOCKET_API, 8729, true))
                }
            }
        }

        val isLocalTarget = RouterConnectionParser.isPrivateOrLocalIpv4(cleanConfig.ipAddress)
        val connectTimeoutMs = if (isLocalTarget) 4500 else 9500
        val restClient = clientForHost(cleanConfig.ipAddress, isProbe = true)
            .newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        suspend fun tryRestJsonDirect(candidates: List<Pair<Int, Boolean>>): VerifyConnectOutcome? {
            val credential = Credentials.basic(cleanConfig.username, cleanConfig.password)
            for ((rPort, rHttps) in candidates.distinct()) {
                var currentUrl = "${if (rHttps) "https" else "http"}://${cleanConfig.ipAddress}:$rPort/rest/system/resource"
                var currentPort = rPort
                var currentHttps = rHttps
                var hops = 0
                while (hops < 3) {
                    hops++
                    try {
                        val req = Request.Builder()
                            .url(currentUrl)
                            .header("Authorization", credential)
                            .build()
                        var nextRedirectUrl: String? = null
                        var matchedOutcome: VerifyConnectOutcome? = null
                        restClient.newCall(req).execute().use { resp ->
                            if (resp.code in listOf(301, 302, 303, 307, 308)) {
                                val location = resp.header("Location")?.trim().orEmpty()
                                val lowerLoc = location.lowercase()
                                if (location.isNotBlank() &&
                                    !lowerLoc.contains("hotspot") &&
                                    !lowerLoc.contains("/login")
                                ) {
                                    val resolved = resp.request.url.resolve(location)
                                    if (resolved != null && resolved.host.equals(cleanConfig.ipAddress, ignoreCase = true)) {
                                        currentHttps = resolved.isHttps
                                        currentPort = resolved.port
                                        nextRedirectUrl = resolved.toString()
                                    }
                                }
                            } else if (resp.isSuccessful) {
                                val body = resp.body?.string().orEmpty()
                                if (body.trimStart().startsWith("{")) {
                                    parseResource(body)
                                    routerOsApiClient.disconnect()
                                    isApiSocketMode = false
                                    val scheme = if (currentHttps) "https" else "http"
                                    val effectiveBaseUrl = "$scheme://${cleanConfig.ipAddress}:$currentPort"
                                    val restConfig = cleanConfig.copy(
                                        port = currentPort,
                                        useHttps = currentHttps,
                                        directApiOnly = true
                                    )
                                    activeConfig = restConfig
                                    var restSyncErr: Exception? = null
                                    syncMutex.withLock {
                                        if (connectionSessionId == sessionId && activeConfig != null) {
                                            try {
                                                fetchLiveRouterData(effectiveBaseUrl, credential)
                                            } catch (e: Exception) {
                                                _lastSyncError.value = e.message
                                                restSyncErr = e
                                            }
                                        }
                                    }
                                    matchedOutcome = if (restSyncErr != null) {
                                        VerifyConnectOutcome.Failure(
                                            message = restSyncErr?.message ?: "اتصل التطبيق بـ RouterOS REST ($currentPort) لكن تعذر جلب البيانات.",
                                            fallbackPortalUrl = null
                                        )
                                    } else {
                                        VerifyConnectOutcome.MikroTikSuccess(restConfig)
                                    }
                                }
                            } else if (resp.code == 401 || resp.code == 403) {
                                val errBody = runCatching { resp.peekBody(2048L).string().trimStart() }.getOrDefault("")
                                if (errBody.startsWith("{") || resp.header("WWW-Authenticate").orEmpty().contains("Basic", ignoreCase = true)) {
                                    matchedOutcome = VerifyConnectOutcome.Failure(
                                        message = "خطأ في بيانات الدخول: اسم المستخدم أو كلمة المرور غير صحيحة للاتصال بـ REST API في الراوتر.",
                                        fallbackPortalUrl = null
                                    )
                                }
                            }
                        }
                        if (matchedOutcome != null) return matchedOutcome
                        if (nextRedirectUrl != null) {
                            currentUrl = nextRedirectUrl!!
                            continue
                        }
                        break
                    } catch (_: Exception) {
                        break
                    }
                }
            }
            return null
        }

        // If user explicitly picked a web/REST port (80/443/8080/8443) in direct mode, test RouterOS v7 REST immediately
        if (isExplicitHttpPort) {
            val explicitRestHttps = cleanConfig.useHttps || originalPort == 443 || originalPort == 8443
            tryRestJsonDirect(listOf(originalPort to explicitRestHttps))?.let { return it }
        }

        var authErrorMsg: String? = null
        var dnsFailed = false
        var noRouteMsg: String? = null
        var sslErrorMsg: String? = null
        var timedOut = false
        var refused = false
        var lastErrorMsg: String? = null

        suspend fun attemptSocketCandidate(candidate: EndpointCandidate, timeoutMs: Int): VerifyConnectOutcome? {
            val socketResult = routerOsApiClient.connectAndLogin(
                host = cleanConfig.ipAddress,
                port = candidate.port,
                username = cleanConfig.username,
                password = cleanConfig.password,
                timeoutMs = timeoutMs,
                useTls = candidate.useHttps || candidate.port == 8729
            )

            if (socketResult.isSuccess) {
                val workingConfig = cleanConfig.copy(
                    port = candidate.port,
                    useHttps = candidate.useHttps || candidate.port == 8729,
                    directApiOnly = true
                )
                activeConfig = workingConfig
                isApiSocketMode = true

                var initialSyncError: Exception? = null
                syncMutex.withLock {
                    if (connectionSessionId == sessionId && activeConfig != null) {
                        try {
                            fetchLiveRouterDataFromSocket()
                        } catch (e: Exception) {
                            _lastSyncError.value = e.message
                            initialSyncError = e
                        }
                    }
                }
                return if (initialSyncError != null) {
                    VerifyConnectOutcome.Failure(
                        message = initialSyncError?.message ?: "اتصل التطبيق بمنفذ API (${candidate.port}) لكن تعذر جلب بيانات الراوتر."
                    )
                } else {
                    VerifyConnectOutcome.MikroTikSuccess(workingConfig)
                }
            }

            val throwable = socketResult.exceptionOrNull()
            val errMsg = throwable?.message.orEmpty()
            lastErrorMsg = errMsg.ifBlank { lastErrorMsg }

            val isTimeout = throwable is java.net.SocketTimeoutException ||
                errMsg.contains("timed out", ignoreCase = true) ||
                errMsg.contains("انتهى وقت", ignoreCase = true)
            if (!isTimeout &&
                (errMsg.contains("بيانات الدخول") ||
                    errMsg.contains("المصادقة") ||
                    errMsg.contains("كلمة المرور") ||
                    errMsg.contains("invalid user", ignoreCase = true))
            ) {
                authErrorMsg = errMsg
            } else if (throwable is java.net.UnknownHostException) {
                dnsFailed = true
            } else if (throwable is java.net.NoRouteToHostException) {
                noRouteMsg = "تعذر الوصول لشبكة الراوتر (${cleanConfig.ipAddress}:${candidate.port}) — تأكد أن الهاتف على نفس شبكة الراوتر أو وجود مسار (Route) صحيح."
            } else if (throwable is javax.net.ssl.SSLException || errMsg.contains("SSL", ignoreCase = true)) {
                sslErrorMsg = errMsg
            } else if (throwable is java.net.ConnectException || errMsg.contains("رفض الراوتر")) {
                refused = true
            }
            if (isTimeout) {
                timedOut = true
            }
            return null
        }

        for ((idx, candidate) in apiCandidates.withIndex()) {
            val candidateTimeout = if (idx == 0) connectTimeoutMs else minOf(connectTimeoutMs, if (isLocalTarget) 3500 else 7500)
            attemptSocketCandidate(candidate, candidateTimeout)?.let { return it }
            if (authErrorMsg != null || dnsFailed || noRouteMsg != null) break
            if (timedOut && idx == 0 && !cleanConfig.autoDetectProtocol && !cleanConfig.useHttps && candidate.port != 8729) {
                break
            }
        }

        if (authErrorMsg != null) {
            return VerifyConnectOutcome.Failure(message = authErrorMsg!!, fallbackPortalUrl = null)
        }
        if (dnsFailed && !RouterConnectionParser.isIpv4(cleanConfig.ipAddress)) {
            return VerifyConnectOutcome.Failure(
                message = "تعذر حل اسم النطاق (${cleanConfig.ipAddress}). في الاتصال المباشر API يُنصح بإدخال عنوان IP الخاص بالراوتر مباشرة.",
                fallbackPortalUrl = null
            )
        }
        if (noRouteMsg != null) {
            return VerifyConnectOutcome.Failure(message = noRouteMsg!!, fallbackPortalUrl = null)
        }

        // Native RouterOS v7 REST API JSON fallback inside direct mode when autoDetectProtocol=true:
        // connects inside the app UI (MikroTikSuccess), strictly rejects HTML/WebFig/cloud portal pages, never opens browser.
        if (cleanConfig.autoDetectProtocol) {
            val restCandidates = buildList {
                if (originalPort !in listOf(8728, 8729) && originalPort > 0) {
                    add(originalPort to (cleanConfig.useHttps || originalPort == 443 || originalPort == 8443))
                }
                add(443 to true)
                add(80 to false)
                add(8443 to true)
                add(8080 to false)
            }.distinct()
            tryRestJsonDirect(restCandidates)?.let { return it }

            // Gentle fallback for routers where api service was shifted to another common high port (PSD-safe weight <= 10)
            val triedSet = apiCandidates.map { it.port }.toSet()
            val commonCustomApiPorts = listOf(8727, 8730, 8292, 8777, 8828, 8726, 8028, 8128, 9728, 18728)
                .filter { it !in triedSet }
            val openCustomApiPorts = mutableListOf<Int>()
            for ((chunkIdx, chunk) in commonCustomApiPorts.chunked(5).withIndex()) {
                if (chunkIdx > 0) delay(90)
                val openInChunk = coroutineScope {
                    chunk.map { p -> async { p to NetworkUtils.testSocketConnection(cleanConfig.ipAddress, p, timeoutMs = 450) } }.awaitAll()
                }.filter { it.second }.map { it.first }
                openCustomApiPorts.addAll(openInChunk)
                if (openCustomApiPorts.isNotEmpty()) break
            }
            for (altPort in openCustomApiPorts) {
                attemptSocketCandidate(EndpointCandidate(CandidateProto.SOCKET_API, altPort, false), 2200)?.let { return it }
                if (authErrorMsg != null) return VerifyConnectOutcome.Failure(message = authErrorMsg!!, fallbackPortalUrl = null)
                if (sslErrorMsg != null || timedOut) {
                    attemptSocketCandidate(EndpointCandidate(CandidateProto.SOCKET_API, altPort, true), 2200)?.let { return it }
                    if (authErrorMsg != null) return VerifyConnectOutcome.Failure(message = authErrorMsg!!, fallbackPortalUrl = null)
                }
            }
        }

        val triedPorts = apiCandidates.map { it.port }.distinct().joinToString("/")
        val httpReachable = if (refused || timedOut) NetworkUtils.testSocketConnection(cleanConfig.ipAddress, 80, 600) else false
        val httpsReachable = if (refused || timedOut) NetworkUtils.testSocketConnection(cleanConfig.ipAddress, 443, 600) else false
        val winboxReachable = if (refused || timedOut) NetworkUtils.testSocketConnection(cleanConfig.ipAddress, 8291, 600) else false
        val webInspection = if (refused && (httpReachable || httpsReachable)) {
            runCatching {
                inspectWebEndpoint(
                    host = cleanConfig.ipAddress,
                    openPorts = buildList {
                        if (httpsReachable) add(443)
                        if (httpReachable) add(80)
                    },
                    preferredPort = if (httpsReachable) 443 else 80,
                    preferredHttps = httpsReachable && !httpReachable
                )
            }.getOrDefault(WebEndpointInspection.None)
        } else {
            WebEndpointInspection.None
        }
        val webFigUrl = (webInspection as? WebEndpointInspection.MikroTikWebFig)?.url
        val isHotspotCaptivePortal = (webInspection as? WebEndpointInspection.CloudWebPortal)?.let { cloud ->
            val t = "${cloud.url} ${cloud.title}".lowercase()
            t.contains("hotspot") || t.contains("/login") || t.contains("تسجيل الدخول")
        } ?: false

        val detailedFailure = when {
            isHotspotCaptivePortal ->
                "تم رصد بوابة دخول هوتسبوت على (${cleanConfig.ipAddress}) تعترض منفذ الويب، ومنفذ API ($triedPorts) مغلق أو محجوب.\n" +
                    "• تأكد من تسجيل الدخول بالشبكة أو تفعيل خدمة api من IP -> Services، أو أدخل رقم المنفذ المخصص من «الخيارات المتقدمة»."
            refused && (winboxReachable || httpReachable || httpsReachable) -> {
                val openServices = buildList {
                    if (winboxReachable) add("Winbox (8291)")
                    if (httpReachable) add("Web (80)")
                    if (httpsReachable) add("HTTPS (443)")
                }.joinToString(" و ")
                val webFigHint = if (webFigUrl != null) " (أو افتح لوحة WebFig بالأسفل)" else ""
                "الراوتر (${cleanConfig.ipAddress}) متصل ومنافذ $openServices مفتوحة، لكن خدمة API ($triedPorts) معطّلة أو على منفذ مختلف.\n" +
                    "• إذا غيّرت منفذ API، افتح «الخيارات المتقدمة» وأدخل الرقم الصحيح.\n" +
                    "• لتشغيل المزامنة الكاملة، فعّل api (8728) من Winbox ← IP -> Services$webFigHint."
            }
            refused ->
                "رفض الراوتر (${cleanConfig.ipAddress}) الاتصال المباشر على منفذ API ($triedPorts).\n" +
                    "افتح «الخيارات المتقدمة» إذا كان المنفذ مختلفاً، أو فعّل خدمة api (8728) / api-ssl (8729) من Winbox عبر: IP -> Services."
            timedOut ->
                "انتهى وقت الاتصال المباشر (${connectTimeoutMs}ms) عبر RouterOS API (${cleanConfig.ipAddress}:$triedPorts).\n" +
                    "تأكد أن المنفذ $primaryPort مفتوح في جدار الحماية (IP -> Firewall) وأن خدمة api مفعّلة في (IP -> Services)، أو جرّب تحديد المنفذ من «الخيارات المتقدمة»."
            sslErrorMsg != null -> sslErrorMsg!!
            !lastErrorMsg.isNullOrBlank() -> lastErrorMsg!!
            else ->
                "تعذر الاتصال المباشر بالراوتر (${cleanConfig.ipAddress}:$triedPorts) عبر RouterOS API."
        }
        return VerifyConnectOutcome.Failure(message = detailedFailure, fallbackPortalUrl = null)
    }

    private suspend fun performFastInitialHandshake() {
        try {
            val identityResult = routerOsApiClient.getSystemIdentity()
            val realIdentity = identityResult.getOrNull().orEmpty()
            val resResult = routerOsApiClient.getSystemResource()
            if (resResult.isSuccess) {
                val res = resResult.getOrThrow()
                val formattedBoard = when {
                    realIdentity.isNotBlank() && res.boardName.isNotBlank() -> "$realIdentity (${res.boardName})"
                    realIdentity.isNotBlank() -> realIdentity
                    else -> res.boardName
                }
                _resourceState.value = res.copy(
                    boardName = formattedBoard,
                    rxSpeedKbps = _resourceState.value.rxSpeedKbps,
                    txSpeedKbps = _resourceState.value.txSpeedKbps
                )
            }
        } catch (_: Exception) {}
    }

    private suspend fun fetchLiveRouterDataFromSocket() {
        withContext(Dispatchers.IO) {
            if (activeConfig == null) return@withContext

            // PHASE 1: Interactive & Essential Data (Fast)
            val identityResult = routerOsApiClient.getSystemIdentity()
            val realIdentity = identityResult.getOrNull().orEmpty()

            val resResult = routerOsApiClient.getSystemResource()
            val healthMap = routerOsApiClient.getSystemHealth().getOrDefault(emptyMap())
            val healthVolt = healthMap["voltage"]?.takeIf { it.isNotBlank() }?.let { "$it V" }
                ?: healthMap["voltage-sensor"]?.takeIf { it.isNotBlank() }?.let { "$it V" }
                ?: "غير متاح"
            val healthTemp = healthMap["temperature"]?.takeIf { it.isNotBlank() }?.let { "$it°C" }
                ?: healthMap["cpu-temperature"]?.takeIf { it.isNotBlank() }?.let { "$it°C" }
                ?: "غير متاح"

            if (resResult.isSuccess) {
                val res = resResult.getOrThrow()
                val formattedBoard = when {
                    realIdentity.isNotBlank() && res.boardName.isNotBlank() -> "$realIdentity (${res.boardName})"
                    realIdentity.isNotBlank() -> realIdentity
                    else -> res.boardName
                }
                _resourceState.value = res.copy(
                    boardName = formattedBoard,
                    voltage = healthVolt,
                    temperature = healthTemp,
                    rxSpeedKbps = _resourceState.value.rxSpeedKbps,
                    txSpeedKbps = _resourceState.value.txSpeedKbps
                )
            }

            routerOsApiClient.getRouterBoardInfo().getOrNull()?.let { _routerBoardInfo.value = it }

            routerOsApiClient.getHotspotServers().getOrNull()?.let { servers ->
                _hotspotServers.value = servers
            }
            routerOsApiClient.getIpPools().getOrNull()?.let { pools ->
                _ipPools.value = pools
            }
            val profilesRes = routerOsApiClient.getHotspotProfiles()
            profilesRes.getOrNull()?.let { profs ->
                _profiles.value = profs
            }
            routerOsApiClient.getIpBindings().getOrNull()?.let { bindings ->
                _ipBindings.value = bindings
            }
            routerOsApiClient.getRouterUsers().getOrNull()?.let { admins ->
                _adminUsers.value = admins
            }

            // Fetch DHCP leases & hosts early to enrich both Active Users and Topology (parity with REST mode)
            val dhcpLeases = routerOsApiClient.getDhcpLeases().getOrDefault(emptyList())
            val bridgeHosts = routerOsApiClient.getBridgeHosts().getOrDefault(emptyList())
            val hotspotHosts = routerOsApiClient.getHotspotHosts().getOrDefault(emptyList())

            val macToHostName = mutableMapOf<String, String>()
            val ipToHostName = mutableMapOf<String, String>()
            dhcpLeases.forEach { lease ->
                val mac = (lease["mac-address"] ?: "").uppercase().trim()
                val ip = (lease["address"] ?: "").trim()
                val host = (lease["host-name"] ?: "").ifBlank { lease["comment"] ?: "" }.trim()
                if (mac.isNotBlank() && host.isNotBlank()) macToHostName[mac] = host
                if (ip.isNotBlank() && host.isNotBlank()) ipToHostName[ip] = host
            }

            val socketMacToInterface = mutableMapOf<String, String>()
            val macToServer = mutableMapOf<String, String>()
            bridgeHosts.forEach { hostMap ->
                val mac = (hostMap["mac-address"] ?: "").uppercase().trim()
                val onIf = hostMap["on-interface"] ?: hostMap["interface"] ?: ""
                if (mac.isNotBlank() && onIf.isNotBlank()) {
                    socketMacToInterface[mac] = onIf
                }
            }
            hotspotHosts.forEach { hostMap ->
                val mac = (hostMap["mac-address"] ?: "").uppercase().trim()
                val onIf = hostMap["interface"] ?: hostMap["bridge-port"] ?: ""
                val server = (hostMap["server"] ?: "").trim()
                val comment = (hostMap["comment"] ?: "").trim()
                if (mac.isNotBlank() && onIf.isNotBlank()) {
                    socketMacToInterface[mac] = onIf
                }
                if (mac.isNotBlank() && server.isNotBlank()) {
                    macToServer[mac] = server
                }
                if (mac.isNotBlank() && comment.isNotBlank() && !macToHostName.containsKey(mac)) {
                    macToHostName[mac] = comment
                }
            }
            cachedMacToHostName = macToHostName.toMap()
            cachedIpToHostName = ipToHostName.toMap()
            cachedMacToInterface = socketMacToInterface.toMap()
            cachedMacToServer = macToServer.toMap()

            // Fetch Active Users (High priority for network management) & enrich host/device metadata
            val activeResult = routerOsApiClient.getActiveHotspotUsers()
            if (activeResult.isSuccess) {
                val enrichedActive = activeResult.getOrThrow().map { act ->
                    val normMac = act.macAddress.uppercase().trim()
                    val resolvedHost = act.hostName.ifBlank {
                        macToHostName[normMac] ?: ipToHostName[act.address] ?: act.comment
                    }
                    val resolvedNode = socketMacToInterface[normMac] ?: act.nodeName.ifBlank { "السيرفر الرئيسي" }
                    val resolvedServer = macToServer[normMac] ?: act.serverName.ifBlank { "hotspot1" }
                    val device = com.example.data.util.DeviceDetector.detectDevice(normMac, resolvedHost, act.user)
                    val detectedModel = "${device.brand} ${device.modelName}".trim()
                    act.copy(
                        macAddress = normMac.ifBlank { act.macAddress },
                        hostName = resolvedHost,
                        serverName = resolvedServer,
                        nodeName = resolvedNode,
                        deviceModel = act.deviceModel.ifBlank { detectedModel }
                    )
                }
                _activeUsers.value = enrichedActive
            }

            // PHASE 2: Bulk Data & Topology
            yield()

            val hotspotCardsRes = routerOsApiClient.getHotspotUsers()
            val umCardsRes = routerOsApiClient.getUserManagerUsers()
            val hotspotCards = hotspotCardsRes.getOrNull()
            val umCards = umCardsRes.getOrNull()

            if (hotspotCards != null || umCards != null) {
                val combinedCards = mutableListOf<HotspotCard>()
                if (hotspotCards != null) {
                    combinedCards.addAll(hotspotCards)
                } else {
                    // Preserve existing Hotspot cards if Hotspot fetch transiently failed
                    combinedCards.addAll(_cards.value.filter { !it.isUserManagerCard })
                }

                val existingCardNames = combinedCards.map { it.name }.toSet()
                if (umCards != null) {
                    umCards.forEach { umCard ->
                        if (!existingCardNames.contains(umCard.name)) {
                            combinedCards.add(umCard)
                        }
                    }
                } else {
                    // Preserve existing UserManager cards if UM fetch transiently failed
                    _cards.value.filter { it.isUserManagerCard }.forEach { umCard ->
                        if (!existingCardNames.contains(umCard.name)) {
                            combinedCards.add(umCard)
                        }
                    }
                }

                val enrichedCards = enrichCardsWithProfilePrices(combinedCards.distinctBy { it.name }, _profiles.value)
                val sortedCards = sortCardsByNewestFirst(enrichedCards)
                _cards.value = sortedCards
                syncCardsToRoom(sortedCards)
            }

            // 2. Fetch Network Nodes infrastructure & Interface traffic stats
            val interfaceStatsRes = routerOsApiClient.getInterfaceStats()
            if (interfaceStatsRes.isSuccess) {
                val ifList = interfaceStatsRes.getOrThrow()
                _interfaceStats.value = ifList
                if (ifList.isNotEmpty()) {
                    calculateAndUpdateLiveTrafficSpeeds(ifList)
                }
            }

            // Propagate failure if core resource/profiles/cards all failed (don't fake success with all-zero dashboard)
            val hasZeroUsableCoreData = _profiles.value.isEmpty() &&
                _cards.value.isEmpty() &&
                _activeUsers.value.isEmpty()
            val allCoreDataFailed = resResult.isFailure &&
                profilesRes.isFailure &&
                hotspotCardsRes.isFailure &&
                umCardsRes.isFailure &&
                activeResult.getOrDefault(emptyList()).isEmpty()
            if ((resResult.isFailure && activeResult.isFailure && interfaceStatsRes.isFailure) ||
                allCoreDataFailed ||
                (resResult.isFailure && hasZeroUsableCoreData)
            ) {
                throw (resResult.exceptionOrNull()
                    ?: hotspotCardsRes.exceptionOrNull()
                    ?: profilesRes.exceptionOrNull()
                    ?: umCardsRes.exceptionOrNull()
                    ?: activeResult.exceptionOrNull()
                    ?: interfaceStatsRes.exceptionOrNull()
                    ?: Exception("تعذر جلب البيانات الأساسية من الراوتر عبر منفذ API"))
            }

            // Update topology whenever interface stats were successfully retrieved (even if empty)
            if (interfaceStatsRes.isSuccess) {
                val wirelessRegs = routerOsApiClient.getWirelessRegistrations().getOrDefault(emptyList())
                val ipAddressesList = routerOsApiClient.getRouterAddresses().getOrDefault(emptyList())
                val wirelessList = routerOsApiClient.getWirelessInterfaces().getOrDefault(emptyList())
                val vlanList = routerOsApiClient.getVlanInterfaces().getOrDefault(emptyList())
                val neighborsList = routerOsApiClient.getDiscoveredNeighbors().getOrDefault(emptyList()).toMutableList()
                val romonNeighbors = routerOsApiClient.getRomonNeighbors().getOrDefault(emptyList())
                romonNeighbors.forEach { rn ->
                    val mac = rn["mac-address"].orEmpty()
                    if (mac.isNotBlank() && neighborsList.none { it["mac-address"].equals(mac, ignoreCase = true) }) {
                        neighborsList.add(rn)
                    }
                }

                activeConfig?.let {
                    syncLiveSessionsAndNodes(it, wirelessList, neighborsList, realIdentity, socketMacToInterface, wirelessRegs, vlanList, ipAddressesList)
                }
            }

            // 3. Fetch Logs (Limit for performance)
            routerOsApiClient.getSystemLogs(limit = 60).getOrNull()?.let { _systemLogs.value = it }

            lastFullSyncTimeMs = System.currentTimeMillis()
            notifyDataRefreshed()

            // Throttled non-blocking ingestion of historical UserManager sessions AFTER live state/nodes publish
            val nowMs = System.currentTimeMillis()
            if (lastUmHistoryFetchMs == 0L || (nowMs - lastUmHistoryFetchMs) >= 180_000L) {
                lastUmHistoryFetchMs = nowMs
                try {
                    val umSessions = routerOsApiClient.getUserManagerSessions().getOrNull().orEmpty()
                    if (umSessions.isNotEmpty()) {
                        processHistoricalUmSessions(umSessions)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("MikrotikRepo", "API UM history fetch failed: ${e.message}")
                }
            }
        }
    }

    private fun parseResource(jsonString: String) {
        try {
            val json = JSONObject(jsonString)
            _resourceState.value = RouterResource(
                uptime = json.optString("uptime", "0s"),
                version = json.optString("version", ""),
                boardName = json.optString("board-name", ""),
                cpuLoad = json.optInt("cpu-load", 0),
                freeMemoryBytes = json.optLong("free-memory", 0L),
                totalMemoryBytes = json.optLong("total-memory", 0L),
                architecture = json.optString("architecture-name", ""),
                cpuFrequency = json.optString("cpu-frequency", "").let { if (it.isNotBlank() && !it.endsWith("MHz", true)) "$it MHz" else it },
                hddFreeBytes = json.optLong("free-hdd-space", 0L),
                voltage = _resourceState.value.voltage,
                temperature = _resourceState.value.temperature,
                rxSpeedKbps = _resourceState.value.rxSpeedKbps,
                txSpeedKbps = _resourceState.value.txSpeedKbps
            )
        } catch (e: Exception) {
            Log.w("MikrotikRepo", "parseResource JSON failed: ${e.message}")
        }
    }

    private suspend fun fetchLiveRouterData(baseUrl: String, credential: String) {
        withContext(Dispatchers.IO) {
            val httpClient = clientForUrl(baseUrl, isProbe = false)
            try {
                // Fetch system identity, routerboard and health
                var realIdentity = ""
                try {
                    val idReq = Request.Builder().url("$baseUrl/rest/system/identity").header("Authorization", credential).build()
                    httpClient.newCall(idReq).execute().use { idResp ->
                        if (idResp.isSuccessful) {
                            val idObj = JSONObject(idResp.body?.string() ?: "{}")
                            realIdentity = idObj.optString("name", "")
                            if (realIdentity.isNotBlank()) {
                                val baseBoard = _resourceState.value.boardName
                                val formattedBoard = if (baseBoard.isNotBlank() && !baseBoard.startsWith("$realIdentity ")) {
                                    "$realIdentity ($baseBoard)"
                                } else {
                                    realIdentity
                                }
                                _resourceState.value = _resourceState.value.copy(
                                    boardName = formattedBoard
                                )
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("MikrotikRepo", "REST system identity fetch failed: ${e.message}")
                }

                // Fetch RouterBOARD info
                try {
                    val rbReq = Request.Builder().url("$baseUrl/rest/system/routerboard").header("Authorization", credential).build()
                    httpClient.newCall(rbReq).execute().use { rbResp ->
                        if (rbResp.isSuccessful) {
                            val rbObj = JSONObject(rbResp.body?.string() ?: "{}")
                            _routerBoardInfo.value = com.example.data.model.RouterBoardInfo(
                                model = rbObj.optString("model", ""),
                                serialNumber = rbObj.optString("serial-number", ""),
                                currentFirmware = rbObj.optString("current-firmware", ""),
                                upgradeFirmware = rbObj.optString("upgrade-firmware", ""),
                                routerboard = rbObj.optBoolean("routerboard", false)
                            )
                        }
                    }
                } catch (_: Exception) {}

                // Fetch Health Sensors
                try {
                    val hReq = Request.Builder().url("$baseUrl/rest/system/health").header("Authorization", credential).build()
                    httpClient.newCall(hReq).execute().use { hResp ->
                        if (hResp.isSuccessful) {
                            val hArr = JSONArray(hResp.body?.string() ?: "[]")
                            var volt = "غير متاح"
                            var temp = "غير متاح"
                            for (i in 0 until hArr.length()) {
                                val o = hArr.getJSONObject(i)
                                val name = o.optString("name", "")
                                val value = o.optString("value", "")
                                if (value.isNotBlank()) {
                                    if (name.contains("voltage", ignoreCase = true)) volt = "$value V"
                                    if (name.contains("temperature", ignoreCase = true)) temp = "$value°C"
                                }
                            }
                            _resourceState.value = _resourceState.value.copy(voltage = volt, temperature = temp)
                        }
                    }
                } catch (_: Exception) {}

                // Fetch System Logs
                try {
                    val lReq = Request.Builder().url("$baseUrl/rest/log").header("Authorization", credential).build()
                    httpClient.newCall(lReq).execute().use { lResp ->
                        if (lResp.isSuccessful) {
                            val lArr = JSONArray(lResp.body?.string() ?: "[]")
                            val logList = mutableListOf<com.example.data.model.SystemLogEntry>()
                            for (i in 0 until lArr.length()) {
                                val o = lArr.getJSONObject(i)
                                logList.add(
                                    com.example.data.model.SystemLogEntry(
                                        id = o.optString(".id", "l$i"),
                                        time = o.optString("time", ""),
                                        topics = o.optString("topics", "info"),
                                        message = o.optString("message", "")
                                    )
                                )
                            }
                            _systemLogs.value = logList.takeLast(40).reversed()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("MikrotikRepo", "REST system log fetch failed: ${e.message}")
                }

                // Fetch Router Users (/rest/user)
                try {
                    val uReq = Request.Builder().url("$baseUrl/rest/user").header("Authorization", credential).build()
                    httpClient.newCall(uReq).execute().use { uResp ->
                        if (uResp.isSuccessful) {
                            val uArr = JSONArray(uResp.body?.string() ?: "[]")
                            val userList = mutableListOf<com.example.data.model.AdminUser>()
                            for (i in 0 until uArr.length()) {
                                val o = uArr.getJSONObject(i)
                                val username = o.optString("name", "admin")
                                val group = o.optString("group", "full")
                                val roleName = when (group.lowercase()) {
                                    "full" -> "مدير عام (Full Admin)"
                                    "write" -> "مشرف كروت"
                                    "read" -> "مراقب"
                                    else -> group
                                }
                                val permissions = if (group.lowercase() == "full") {
                                    listOf("إدارة كاملة", "توليد كروت", "تعديل الأسعار", "إدارة السيرفرات", "تعديل الصلاحيات")
                                } else {
                                    listOf("عرض الجلسات", "مراقبة الاستهلاك")
                                }
                                userList.add(
                                    com.example.data.model.AdminUser(
                                        id = o.optString(".id", "u_$i"),
                                        username = username,
                                        fullName = o.optString("comment", "").ifBlank { username },
                                        role = roleName,
                                        permissions = permissions,
                                        lastActiveTime = o.optString("last-logged-in", "نشط"),
                                        ipAddress = o.optString("address", ""),
                                        isActive = !o.optBoolean("disabled", false),
                                        password = ""
                                    )
                                )
                            }
                            _adminUsers.value = userList
                        }
                    }
                } catch (_: Exception) {}

                // Fetch Hotspot Servers & IP Pools
                try {
                    val sReq = Request.Builder().url("$baseUrl/rest/ip/hotspot").header("Authorization", credential).build()
                    httpClient.newCall(sReq).execute().use { sResp ->
                        if (sResp.isSuccessful) {
                            val sArr = JSONArray(sResp.body?.string() ?: "[]")
                            val serverList = mutableListOf<com.example.data.model.HotspotServerInfo>()
                            for (i in 0 until sArr.length()) {
                                val o = sArr.getJSONObject(i)
                                serverList.add(
                                    com.example.data.model.HotspotServerInfo(
                                        id = o.optString(".id", "hs$i"),
                                        name = o.optString("name", "hotspot1"),
                                        interfaceName = o.optString("interface", "all"),
                                        profile = o.optString("profile", "default"),
                                        addressPool = o.optString("address-pool", ""),
                                        addressesPerMac = o.optInt("addresses-per-mac", 1),
                                        disabled = o.optBoolean("disabled", false)
                                    )
                                )
                            }
                            _hotspotServers.value = serverList
                        }
                    }
                } catch (_: Exception) {}

                try {
                    val pReq = Request.Builder().url("$baseUrl/rest/ip/pool").header("Authorization", credential).build()
                    httpClient.newCall(pReq).execute().use { pResp ->
                        if (pResp.isSuccessful) {
                            val pArr = JSONArray(pResp.body?.string() ?: "[]")
                            val poolList = mutableListOf<com.example.data.model.IpPoolInfo>()
                            for (i in 0 until pArr.length()) {
                                val o = pArr.getJSONObject(i)
                                poolList.add(
                                    com.example.data.model.IpPoolInfo(
                                        id = o.optString(".id", "pool$i"),
                                        name = o.optString("name", "pool"),
                                        ranges = o.optString("ranges", "")
                                    )
                                )
                            }
                            _ipPools.value = poolList
                        }
                    }
                } catch (_: Exception) {}

                // Fetch DHCP leases for hostname resolution
                val macToHostName = mutableMapOf<String, String>()
                val ipToHostName = mutableMapOf<String, String>()
                try {
                    val leaseReq = Request.Builder().url("$baseUrl/rest/ip/dhcp-server/lease").header("Authorization", credential).build()
                    httpClient.newCall(leaseReq).execute().use { leaseResp ->
                        if (leaseResp.isSuccessful) {
                            val arr = JSONArray(leaseResp.body?.string() ?: "[]")
                            for (i in 0 until arr.length()) {
                                val o = arr.getJSONObject(i)
                                val mac = o.optString("mac-address").uppercase()
                                val ip = o.optString("address")
                                val host = o.optString("host-name").ifBlank { o.optString("comment") }
                                if (mac.isNotBlank() && host.isNotBlank()) macToHostName[mac] = host
                                if (ip.isNotBlank() && host.isNotBlank()) ipToHostName[ip] = host
                            }
                        }
                    }
                } catch (_: Exception) {}

                // Fetch Bridge hosts and Hotspot hosts
                val macToInterface = mutableMapOf<String, String>()
                val macToServer = mutableMapOf<String, String>()
                try {
                    val bReq = Request.Builder().url("$baseUrl/rest/interface/bridge/host").header("Authorization", credential).build()
                    httpClient.newCall(bReq).execute().use { bResp ->
                        if (bResp.isSuccessful) {
                            val arr = JSONArray(bResp.body?.string() ?: "[]")
                            for (i in 0 until arr.length()) {
                                val o = arr.getJSONObject(i)
                                val mac = o.optString("mac-address").uppercase()
                                val onIf = o.optString("on-interface")
                                if (mac.isNotBlank() && onIf.isNotBlank()) {
                                    macToInterface[mac] = onIf
                                }
                            }
                        }
                    }
                } catch (_: Exception) {}
                try {
                    val hostReq = Request.Builder().url("$baseUrl/rest/ip/hotspot/host").header("Authorization", credential).build()
                    httpClient.newCall(hostReq).execute().use { hostResp ->
                        if (hostResp.isSuccessful) {
                            val arr = JSONArray(hostResp.body?.string() ?: "[]")
                            for (i in 0 until arr.length()) {
                                val o = arr.getJSONObject(i)
                                val mac = o.optString("mac-address").uppercase()
                                val ifName = o.optString("interface").ifBlank { o.optString("bridge-port") }
                                val server = o.optString("server")
                                val comment = o.optString("comment")
                                if (mac.isNotBlank() && ifName.isNotBlank()) macToInterface[mac] = ifName
                                if (mac.isNotBlank() && server.isNotBlank()) macToServer[mac] = server
                                if (mac.isNotBlank() && comment.isNotBlank() && !macToHostName.containsKey(mac)) {
                                    macToHostName[mac] = comment
                                }
                            }
                        }
                    }
                } catch (_: Exception) {}
                cachedMacToHostName = macToHostName.toMap()
                cachedIpToHostName = ipToHostName.toMap()
                cachedMacToInterface = macToInterface.toMap()
                cachedMacToServer = macToServer.toMap()

                var anyCoreSuccess = false
                var lastCoreError: Exception? = null
                var activeSucceeded = false
                var hsCardsSucceeded = false
                var umCardsSucceeded = false
                var interfacesSucceeded = false

                // Fetch data in parallel to reduce total sync time
                val cardList = mutableListOf<HotspotCard>()
                coroutineScope {
                    // 1. Fetch Active Users
                    val activeJob = async {
                        try {
                            val activeRequest = Request.Builder()
                                .url("$baseUrl/rest/ip/hotspot/active?.proplist=.id,user,address,mac-address,uptime,bytes-in,bytes-out,login-by,session-time-left,comment,server")
                                .header("Authorization", credential)
                                .build()
                            httpClient.newCall(activeRequest).execute().use { resp ->
                                if (resp.isSuccessful) {
                                    true to JSONArray(resp.body?.string() ?: "[]")
                                } else {
                                    false to JSONArray()
                                }
                            }
                        } catch (e: Exception) {
                            lastCoreError = e
                            false to JSONArray()
                        }
                    }

                    // 2. Fetch Hotspot Users (Cards)
                    val cardsJob = async {
                        try {
                            val cardsRequest = Request.Builder()
                                .url("$baseUrl/rest/ip/hotspot/user?.proplist=.id,name,password,profile,uptime,bytes-in,bytes-out,limit-uptime,limit-bytes-total,comment,disabled")
                                .header("Authorization", credential)
                                .build()
                            httpClient.newCall(cardsRequest).execute().use { resp ->
                                if (resp.isSuccessful) {
                                    true to JSONArray(resp.body?.string() ?: "[]")
                                } else {
                                    false to JSONArray()
                                }
                            }
                        } catch (e: Exception) {
                            lastCoreError = e
                            false to JSONArray()
                        }
                    }

                    // 3. Fetch User-Manager Users (with creation/session date fields) & v7 user-profile bindings
                    val umJob = async {
                        try {
                            val umReq = Request.Builder()
                                .url("$baseUrl/rest/user-manager/user?.proplist=.id,name,username,password,profile,actual-profile,uptime,download-used,upload-used,download-limit,total-limit,transfer-limit,time-limit,creation-time,start-time,started,till-time,end-time,last-seen,last-logged-in,comment,disabled")
                                .header("Authorization", credential)
                                .build()
                            httpClient.newCall(umReq).execute().use { resp ->
                                if (resp.isSuccessful) {
                                    true to JSONArray(resp.body?.string() ?: "[]")
                                } else {
                                    false to JSONArray()
                                }
                            }
                        } catch (_: Exception) { false to JSONArray() }
                    }
                    val umUserProfileJob = async {
                        fetchRestUmUserProfiles(baseUrl, credential)
                    }

                    // Process results — ONLY overwrite _activeUsers when activeJob actually succeeded
                    val (actOk, activeArray) = activeJob.await()
                    activeSucceeded = actOk
                    if (actOk) {
                        anyCoreSuccess = true
                        val activeListResult = mutableListOf<HotspotActiveUser>()
                        for (i in 0 until activeArray.length()) {
                            val obj = activeArray.getJSONObject(i)
                            val mac = obj.optString("mac-address", "").uppercase()
                            val ip = obj.optString("address", "")
                            val rawComment = obj.optString("comment", "")
                            val hostName = macToHostName[mac] ?: ipToHostName[ip] ?: rawComment
                            val ifName = macToInterface[mac] ?: "السيرفر الرئيسي"
                            val device = com.example.data.util.DeviceDetector.detectDevice(mac, hostName, obj.optString("user", ""))

                            activeListResult.add(
                                HotspotActiveUser(
                                    id = obj.optString(".id", "u$i"),
                                    user = obj.optString("user", "user$i"),
                                    address = ip,
                                    macAddress = mac,
                                    uptime = obj.optString("uptime", "0s"),
                                    bytesIn = obj.optLong("bytes-in", 0),
                                    bytesOut = obj.optLong("bytes-out", 0),
                                    loginBy = obj.optString("login-by", "http"),
                                    sessionTimeLeft = obj.optString("session-time-left", ""),
                                    comment = rawComment,
                                    hostName = hostName,
                                    serverName = macToServer[mac] ?: obj.optString("server", "hotspot1"),
                                    nodeName = ifName,
                                    deviceModel = "${device.brand} ${device.modelName}"
                                )
                            )
                        }
                        _activeUsers.value = activeListResult
                    }

                    val (hsOk, usersArray) = cardsJob.await()
                    hsCardsSucceeded = hsOk
                    if (hsOk) {
                        anyCoreSuccess = true
                        for (i in 0 until usersArray.length()) {
                            val obj = usersArray.getJSONObject(i)
                            val cardName = obj.optString("name", "")
                            val comment = obj.optString("comment", "")
                            val profile = obj.optString("profile", "default")
                            val price = extractPriceFromText(comment, profile, cardName)

                            val upUsed = com.example.data.network.NetworkUtils.parseSizeToBytes(obj.optString("bytes-in", "0"))
                            val downUsed = com.example.data.network.NetworkUtils.parseSizeToBytes(obj.optString("bytes-out", "0"))
                            val totalLimit = com.example.data.network.NetworkUtils.parseSizeToBytes(obj.optString("limit-bytes-total", "0"))

                            val dateHint = NetworkUtils.parseRouterDateToEpoch(comment) ?: 0L

                            cardList.add(
                                HotspotCard(
                                    id = obj.optString(".id", "c$i"),
                                    name = cardName,
                                    password = obj.optString("password", ""),
                                    profile = profile,
                                    uptime = obj.optString("uptime", "0s"),
                                    bytesIn = upUsed,
                                    bytesOut = downUsed,
                                    limitUptime = obj.optString("limit-uptime", ""),
                                    limitBytesTotal = totalLimit,
                                    comment = comment,
                                    disabled = obj.optBoolean("disabled", false),
                                    price = price,
                                    cardType = "hotspot",
                                    createdAtHint = dateHint
                                )
                            )
                        }
                    } else {
                        cardList.addAll(_cards.value.filter { !it.isUserManagerCard })
                    }

                    val (umOk, umArr) = umJob.await()
                    val umUserProfileMap = umUserProfileJob.await()
                    umCardsSucceeded = umOk
                    val existingNames = cardList.map { it.name }.toMutableSet()
                    if (umOk) {
                        for (i in 0 until umArr.length()) {
                            val obj = umArr.getJSONObject(i)
                            val name = obj.optString("name").ifBlank { obj.optString("username") }
                            if (name.isNotBlank() && !existingNames.contains(name)) {
                                existingNames.add(name)
                                val comment = obj.optString("comment")
                                val umFallback = umUserProfileMap[name.trim().lowercase()]
                                val rawActualProfile = obj.optString("actual-profile", "")
                                val rawProfile = obj.optString("profile", "")
                                val profile = rawActualProfile
                                    .ifBlank { rawProfile }
                                    .ifBlank { umFallback?.first.orEmpty() }
                                    .ifBlank { "UserManager" }
                                val price = extractPriceFromText(comment, profile, name)

                                val downUsed = com.example.data.network.NetworkUtils.parseSizeToBytes(obj.optString("download-used", "0"))
                                val upUsed = com.example.data.network.NetworkUtils.parseSizeToBytes(obj.optString("upload-used", "0"))

                                val dlLimit = com.example.data.network.NetworkUtils.parseSizeToBytes(obj.optString("download-limit", "0"))
                                val totLimit = com.example.data.network.NetworkUtils.parseSizeToBytes(obj.optString("total-limit", "0"))
                                val transLimit = com.example.data.network.NetworkUtils.parseSizeToBytes(obj.optString("transfer-limit", "0"))

                                val bestLimit = if (totLimit > 0L) totLimit else if (transLimit > 0L) transLimit else dlLimit
                                val dateHint = listOfNotNull(
                                    obj.optString("creation-time"),
                                    obj.optString("start-time"),
                                    obj.optString("started"),
                                    comment.takeIf { it.isNotBlank() },
                                    obj.optString("last-seen"),
                                    obj.optString("last-logged-in"),
                                    obj.optString("till-time"),
                                    obj.optString("end-time"),
                                    umFallback?.second?.takeIf { it.isNotBlank() }
                                ).firstNotNullOfOrNull { raw ->
                                    if (raw.isBlank()) null else NetworkUtils.parseRouterDateToEpoch(raw)
                                } ?: 0L

                                cardList.add(
                                    HotspotCard(
                                        id = obj.optString(".id", "um$i"),
                                        name = name,
                                        password = obj.optString("password", ""),
                                        profile = profile,
                                        uptime = obj.optString("uptime", "0s"),
                                        bytesIn = upUsed,
                                        bytesOut = downUsed,
                                        limitUptime = obj.optString("time-limit", ""),
                                        limitBytesTotal = bestLimit,
                                        comment = comment,
                                        disabled = obj.optBoolean("disabled", false),
                                        price = price,
                                        cardType = "usermanager",
                                        createdAtHint = dateHint
                                    )
                                )
                            }
                        }
                    } else {
                        _cards.value.filter { it.isUserManagerCard }.forEach { umCard ->
                            if (!existingNames.contains(umCard.name)) {
                                existingNames.add(umCard.name)
                                cardList.add(umCard)
                            }
                        }
                    }
                }
                if (hsCardsSucceeded || umCardsSucceeded) {
                    val sortedCards = sortCardsByNewestFirst(cardList.distinctBy { it.name })
                    _cards.value = sortedCards
                    syncCardsToRoom(sortedCards)
                }

                // Fetch hotspot & user-manager profiles
                val profList = mutableListOf<HotspotProfile>()
                var hsProfSucceeded = false
                var umProfSucceeded = false
                try {
                    val profRequest = Request.Builder()
                        .url("$baseUrl/rest/ip/hotspot/user/profile?.proplist=.id,name,rate-limit,shared-users,session-timeout,keepalive-timeout,comment")
                        .header("Authorization", credential)
                        .build()
                    httpClient.newCall(profRequest).execute().use { profResponse ->
                        if (profResponse.isSuccessful) {
                            hsProfSucceeded = true
                            val profArray = JSONArray(profResponse.body?.string() ?: "[]")
                            for (i in 0 until profArray.length()) {
                                val obj = profArray.getJSONObject(i)
                                val name = obj.optString("name", "profile$i")
                                val rateLimit = obj.optString("rate-limit", "غير محدد")
                                val comment = obj.optString("comment", "")
                                val price = extractPriceFromText(comment, name, "")
                                val priceNum = Regex("""\d+""").find(price)?.value?.toDoubleOrNull() ?: 0.0
                                val (up, down) = parseRateLimitSpeeds(rateLimit)
                                val sessionTimeout = obj.optString("session-timeout", "غير محدد")

                                profList.add(
                                    HotspotProfile(
                                        id = obj.optString(".id", "p$i"),
                                        name = name,
                                        rateLimit = rateLimit,
                                        sharedUsers = obj.optInt("shared-users", 1),
                                        sessionTimeout = sessionTimeout,
                                        keepaliveTimeout = obj.optString("keepalive-timeout", "5m"),
                                        price = price,
                                        uploadLimit = up,
                                        downloadLimit = down,
                                        validity = sessionTimeout,
                                        dataLimit = extractDataLimitFromText(name, comment),
                                        source = "hotspot",
                                        comment = comment,
                                        priceNumber = priceNum
                                    )
                                )
                            }
                        }
                    }
                } catch (_: Exception) {}

                try {
                    val endpoints = listOf(
                        "$baseUrl/rest/user-manager/profile" to "usermanager",
                        "$baseUrl/rest/tool/user-manager/profile" to "usermanager"
                    )
                    for ((url, src) in endpoints) {
                        try {
                            val req = Request.Builder().url(url).header("Authorization", credential).build()
                            httpClient.newCall(req).execute().use { resp ->
                                if (resp.isSuccessful) {
                                    umProfSucceeded = true
                                    val arr = JSONArray(resp.body?.string() ?: "[]")
                                    for (i in 0 until arr.length()) {
                                        val obj = arr.getJSONObject(i)
                                        val name = obj.optString("name", "")
                                        if (name.isNotBlank() && profList.none { it.name.equals(name, ignoreCase = true) }) {
                                            val rateLimit = obj.optString("rate-limit", "غير محدد")
                                            val comment = obj.optString("comment", "")
                                            val rawPrice = obj.optString("price", "").takeIf { it.isNotBlank() && it != "0" }
                                            val priceStr = if (rawPrice != null) "$rawPrice ر.ي" else extractPriceFromText(comment, name, "")
                                            val priceNum = rawPrice?.toDoubleOrNull() ?: (Regex("""\d+""").find(priceStr)?.value?.toDoubleOrNull() ?: 0.0)
                                            val (up, down) = parseRateLimitSpeeds(rateLimit)
                                            val totalLimit = NetworkUtils.parseSizeToBytes(obj.optString("total-limit", "0"))
                                            val dlLimit = NetworkUtils.parseSizeToBytes(obj.optString("download-limit", "0"))
                                            val resolvedDataLimit = if (totalLimit > 0L) totalLimit.toString() else if (dlLimit > 0L) dlLimit.toString() else ""

                                            profList.add(
                                                HotspotProfile(
                                                    id = obj.optString(".id", "${src}_$i"),
                                                    name = name,
                                                    rateLimit = rateLimit,
                                                    sharedUsers = obj.optInt("shared-users", 1),
                                                    sessionTimeout = obj.optString("validity", "1d").ifBlank { "1d" },
                                                    price = priceStr,
                                                    uploadLimit = up,
                                                    downloadLimit = down,
                                                    validity = obj.optString("validity", "1d").ifBlank { "1d" },
                                                    dataLimit = resolvedDataLimit,
                                                    source = src,
                                                    comment = comment,
                                                    priceNumber = priceNum
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w("MikrotikRepo", "REST UM profile endpoint failed ($url): ${e.message}")
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("MikrotikRepo", "REST UM profile fetch failed: ${e.message}")
                }

                if (hsProfSucceeded || umProfSucceeded) {
                    if (!hsProfSucceeded) {
                        _profiles.value.filter { it.isHotspot }.forEach { hsP ->
                            if (profList.none { it.name.equals(hsP.name, ignoreCase = true) }) profList.add(hsP)
                        }
                    }
                    if (!umProfSucceeded) {
                        _profiles.value.filter { it.isUserManager }.forEach { umP ->
                            if (profList.none { it.name.equals(umP.name, ignoreCase = true) }) profList.add(umP)
                        }
                    }
                    _profiles.value = profList
                    val resolvedCards = enrichCardsWithProfilePrices(_cards.value, profList)
                    if (resolvedCards != _cards.value) {
                        _cards.value = resolvedCards
                        syncCardsToRoom(resolvedCards)
                    }
                }

                // Fetch ip bindings
                try {
                    val bindRequest = Request.Builder()
                        .url("$baseUrl/rest/ip/hotspot/ip-binding?.proplist=.id,mac-address,address,type,comment,disabled")
                        .header("Authorization", credential)
                        .build()
                    httpClient.newCall(bindRequest).execute().use { bindResponse ->
                        if (bindResponse.isSuccessful) {
                            val bindArray = JSONArray(bindResponse.body?.string() ?: "[]")
                            val bindList = mutableListOf<IpBinding>()
                            for (i in 0 until bindArray.length()) {
                                val obj = bindArray.getJSONObject(i)
                                bindList.add(
                                    IpBinding(
                                        id = obj.optString(".id", "b$i"),
                                        macAddress = obj.optString("mac-address", ""),
                                        address = obj.optString("address", ""),
                                        type = obj.optString("type", "bypassed"),
                                        comment = obj.optString("comment", "جهاز معفى"),
                                        disabled = obj.optBoolean("disabled", false)
                                    )
                                )
                            }
                            _ipBindings.value = bindList
                        }
                    }
                } catch (_: Exception) {}

                // Fetch network interfaces stats
                try {
                    val ifReq = Request.Builder()
                        .url("$baseUrl/rest/interface?.proplist=.id,name,type,mac-address,rx-byte,tx-byte,rx-packet,tx-packet,running,disabled,comment")
                        .header("Authorization", credential)
                        .build()
                    httpClient.newCall(ifReq).execute().use { ifResp ->
                        if (ifResp.isSuccessful) {
                            interfacesSucceeded = true
                            anyCoreSuccess = true
                            val ifArr = JSONArray(ifResp.body?.string() ?: "[]")
                            val ifList = mutableListOf<com.example.data.model.InterfaceStats>()
                            for (i in 0 until ifArr.length()) {
                                val o = ifArr.getJSONObject(i)
                                ifList.add(
                                    com.example.data.model.InterfaceStats(
                                        id = o.optString(".id", "if$i"),
                                        name = o.optString("name", "ether${i + 1}"),
                                        type = o.optString("type", "ether"),
                                        macAddress = o.optString("mac-address", ""),
                                        rxBytes = o.optLong("rx-byte", 0L),
                                        txBytes = o.optLong("tx-byte", 0L),
                                        rxPackets = o.optLong("rx-packet", 0L),
                                        txPackets = o.optLong("tx-packet", 0L),
                                        isRunning = o.optBoolean("running", true),
                                        disabled = o.optBoolean("disabled", false),
                                        comment = o.optString("comment", "")
                                    )
                                )
                            }
                            _interfaceStats.value = ifList
                            if (ifList.isNotEmpty()) {
                                calculateAndUpdateLiveTrafficSpeeds(ifList)
                            }
                        }
                    }
                } catch (e: Exception) { lastCoreError = e }

                if (!anyCoreSuccess) {
                    throw (lastCoreError ?: Exception("تعذر جلب البيانات من الراوتر عبر واجهة REST"))
                }

                // 5. Fetch Wireless Interfaces, Neighbors and Registrations in parallel to reduce sync lag
                val wirelessJob = async {
                    try {
                        val wReq = Request.Builder().url("$baseUrl/rest/interface/wireless").header("Authorization", credential).build()
                        httpClient.newCall(wReq).execute().use { wResp ->
                            if (wResp.isSuccessful) JSONArray(wResp.body?.string() ?: "[]") else JSONArray()
                        }
                    } catch (_: Exception) { JSONArray() }
                }

                val neighborJob = async {
                    try {
                        val nReq = Request.Builder().url("$baseUrl/rest/ip/neighbor").header("Authorization", credential).build()
                        httpClient.newCall(nReq).execute().use { nResp ->
                            if (nResp.isSuccessful) JSONArray(nResp.body?.string() ?: "[]") else JSONArray()
                        }
                    } catch (_: Exception) { JSONArray() }
                }

                val registrationsJob = async {
                    try {
                        val rReq = Request.Builder().url("$baseUrl/rest/interface/wireless/registration-table").header("Authorization", credential).build()
                        httpClient.newCall(rReq).execute().use { rResp ->
                            if (rResp.isSuccessful) JSONArray(rResp.body?.string() ?: "[]") else JSONArray()
                        }
                    } catch (_: Exception) { JSONArray() }
                }

                val vlanJob = async {
                    try {
                        val vReq = Request.Builder().url("$baseUrl/rest/interface/vlan").header("Authorization", credential).build()
                        httpClient.newCall(vReq).execute().use { vResp ->
                            if (vResp.isSuccessful) JSONArray(vResp.body?.string() ?: "[]") else JSONArray()
                        }
                    } catch (_: Exception) { JSONArray() }
                }

                val romonJob = async {
                    try {
                        val rReq = Request.Builder().url("$baseUrl/rest/tool/romon/neighbor").header("Authorization", credential).build()
                        httpClient.newCall(rReq).execute().use { rResp ->
                            if (rResp.isSuccessful) {
                                JSONArray(rResp.body?.string() ?: "[]")
                            } else {
                                val v7Req = Request.Builder().url("$baseUrl/rest/romon/neighbor").header("Authorization", credential).build()
                                httpClient.newCall(v7Req).execute().use { v7Resp ->
                                    if (v7Resp.isSuccessful) JSONArray(v7Resp.body?.string() ?: "[]") else JSONArray()
                                }
                            }
                        }
                    } catch (_: Exception) { JSONArray() }
                }

                val ipAddressJob = async {
                    try {
                        val aReq = Request.Builder().url("$baseUrl/rest/ip/address").header("Authorization", credential).build()
                        httpClient.newCall(aReq).execute().use { aResp ->
                            if (aResp.isSuccessful) JSONArray(aResp.body?.string() ?: "[]") else JSONArray()
                        }
                    } catch (_: Exception) { JSONArray() }
                }

                val wirelessArray = wirelessJob.await()
                val vlanArray = vlanJob.await()
                val neighborArray = neighborJob.await()
                val registrationsArray = registrationsJob.await()
                val romonArray = romonJob.await()
                val scanResults = emptyList<Map<String, String>>()
                val ipAddressArray = ipAddressJob.await()

                val wirelessList = mutableListOf<Map<String, String>>()
                for (i in 0 until wirelessArray.length()) {
                    val o = wirelessArray.getJSONObject(i)
                    val m = mutableMapOf<String, String>()
                    o.keys().forEach { m[it] = o.optString(it) }
                    wirelessList.add(m)
                }

                val vlanList = mutableListOf<Map<String, String>>()
                for (i in 0 until vlanArray.length()) {
                    val o = vlanArray.getJSONObject(i)
                    val m = mutableMapOf<String, String>()
                    o.keys().forEach { m[it] = o.optString(it) }
                    vlanList.add(m)
                }

                val ipAddressesList = mutableListOf<Map<String, String>>()
                for (i in 0 until ipAddressArray.length()) {
                    val o = ipAddressArray.getJSONObject(i)
                    val m = mutableMapOf<String, String>()
                    o.keys().forEach { m[it] = o.optString(it) }
                    ipAddressesList.add(m)
                }

                val neighborsList = mutableListOf<Map<String, String>>()
                for (i in 0 until neighborArray.length()) {
                    val o = neighborArray.getJSONObject(i)
                    val m = mutableMapOf<String, String>()
                    o.keys().forEach { m[it] = o.optString(it) }
                    neighborsList.add(m)
                }

                // Merge RoMON neighbors
                for (i in 0 until romonArray.length()) {
                    val o = romonArray.getJSONObject(i)
                    val mac = o.optString("mac-address")
                    if (neighborsList.none { it["mac-address"] == mac }) {
                        val m = mutableMapOf<String, String>()
                        o.keys().forEach { m[it] = o.optString(it) }
                        neighborsList.add(m)
                    }
                }

                // Merge Scan results (if any)
                scanResults.forEach { result ->
                    if (neighborsList.none { neighbor -> neighbor["address"] == result["address"] }) {
                        neighborsList.add(result)
                    }
                }

                val wirelessRegs = mutableListOf<Map<String, String>>()
                for (i in 0 until registrationsArray.length()) {
                    val o = registrationsArray.getJSONObject(i)
                    val m = mutableMapOf<String, String>()
                    o.keys().forEach { m[it] = o.optString(it) }
                    wirelessRegs.add(m)
                }

                if (interfacesSucceeded) {
                    activeConfig?.let {
                        syncLiveSessionsAndNodes(it, wirelessList, neighborsList, realIdentity, macToInterface, wirelessRegs, vlanList, ipAddressesList)
                    }
                }
                lastFullSyncTimeMs = System.currentTimeMillis()
                notifyDataRefreshed()

                // Throttled non-blocking ingestion of historical UserManager sessions AFTER live state/nodes publish
                val nowRestMs = System.currentTimeMillis()
                if (lastUmHistoryFetchMs == 0L || (nowRestMs - lastUmHistoryFetchMs) >= 180_000L) {
                    lastUmHistoryFetchMs = nowRestMs
                    try {
                        fetchRestUserManagerSessions(baseUrl, credential)
                    } catch (_: Exception) {}
                }
            } catch (e: Exception) {
                throw e
            }
        }
    }

    private fun enrichCardsWithProfilePrices(
        cards: List<HotspotCard>,
        profiles: List<HotspotProfile>
    ): List<HotspotCard> {
        if (cards.isEmpty() || profiles.isEmpty()) return cards
        val priceByProfile = mutableMapOf<String, String>()
        profiles.forEach { prof ->
            val cleanName = prof.name.trim().lowercase()
            val resolvedPrice = prof.price.takeIf { it.isNotBlank() && it != "غير محدد" }
                ?: prof.priceNumber.takeIf { it > 0.0 }?.let { "${it.toInt()} ر.ي" }
            if (cleanName.isNotBlank() && !resolvedPrice.isNullOrBlank()) {
                priceByProfile[cleanName] = resolvedPrice
            }
        }
        if (priceByProfile.isEmpty()) return cards
        return cards.map { card ->
            val needsPrice = card.price.isBlank() || card.price == "غير محدد"
            if (!needsPrice) {
                card
            } else {
                val profPrice = priceByProfile[card.profile.trim().lowercase()]
                if (!profPrice.isNullOrBlank()) card.copy(price = profPrice) else card
            }
        }
    }

    private fun extractPriceFromText(comment: String, profileName: String, cardName: String): String {
        val combined = "$comment $profileName $cardName"
        
        // 1. More aggressive price detection (handle more currency formats and labels)
        val pricePatterns = listOf(
            Regex("""(?i)(?:price|سعر|السعر|فئة|فئه)[:\s]*(\d{2,6})"""),
            Regex("""(\d{2,6})\s*(?:ر\.?ي|ريال|YER|YR|ريال يمني)""", RegexOption.IGNORE_CASE)
        )
        
        for (regex in pricePatterns) {
            val match = regex.find(combined)
            if (match != null) {
                return "${match.groupValues[1]} ر.ي"
            }
        }

        // 2. Fallback: Check for bare numbers if profile name suggests a price (e.g., "Abu 200")
        val numberMatch = Regex("""\b(\d{2,6})\b""").findAll(combined)
        for (match in numberMatch) {
            val num = match.groupValues[1].toIntOrNull() ?: continue
            if (num in listOf(100, 150, 200, 250, 300, 400, 500, 600, 700, 800, 1000, 1200, 1500, 2000, 2500, 3000, 4000, 5000, 6000, 10000)) {
                return "$num ر.ي"
            }
        }
        
        return "غير محدد"
    }

    private fun extractDataLimitFromText(profileName: String, comment: String): String {
        val combined = "$profileName $comment"
        
        // 1. Check for GB patterns (e.g., 1GB, 5GB, 10G)
        val gbPattern = Regex("""(\d+)\s*(?:GB|G|جيجا)""", RegexOption.IGNORE_CASE)
        gbPattern.find(combined)?.let { return it.value.uppercase() }
        
        // 2. Check for MB patterns (e.g., 1024MB, 500M, ميجا)
        val mbPattern = Regex("""(\d+)\s*(?:MB|M|ميجا)""", RegexOption.IGNORE_CASE)
        mbPattern.find(combined)?.let { return it.value.uppercase() }

        // 3. Check for bare large numbers that might mean MB (e.g., "Abu 2048")
        val numPattern = Regex("""\b(\d{3,5})\b""")
        val matches = numPattern.findAll(combined)
        for (m in matches) {
            val n = m.groupValues[1].toLongOrNull() ?: 0L
            if (n in listOf(256L, 512L, 1024L, 2048L, 4096L, 5000L, 8192L)) {
                return "$n MB"
            }
        }
        
        return ""
    }

    private fun parseUptimeToSeconds(uptime: String): Long {
        if (uptime.isBlank()) return 0L
        var total = 0L
        val clean = uptime.lowercase().replace(" ", "")
        val w = Regex("""(\d+)w""").find(clean)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val d = Regex("""(\d+)d""").find(clean)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val h = Regex("""(\d+)h""").find(clean)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val m = Regex("""(\d+)m""").find(clean)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val s = Regex("""(\d+)s""").find(clean)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        total += w * 604800L + d * 86400L + h * 3600L + m * 60L + s
        return total
    }

    private fun parseRateLimitSpeeds(rateLimit: String): Pair<String, String> {
        if (rateLimit.isBlank() || rateLimit == "غير محدد") {
            return Pair("غير محدد", "غير محدد")
        }
        val parts = rateLimit.split("/")
        if (parts.size >= 2) {
            val up = parts[0].trim().replace("M", " Mbps").replace("k", " Kbps")
            val down = parts[1].split(" ")[0].trim().replace("M", " Mbps").replace("k", " Kbps")
            return Pair(up, down)
        }
        return Pair(rateLimit, rateLimit)
    }

    private fun adaptDataToConfig(config: RouterConnectionConfig) {
        val routerIpBase = config.ipAddress.trim()
        if (routerIpBase.isBlank()) return
        val subnetPrefix = if (routerIpBase.contains(".")) routerIpBase.substringBeforeLast(".") else routerIpBase
        val routerName = config.name.ifBlank { "راوتر $routerIpBase" }

        _resourceState.value = _resourceState.value.copy(
            boardName = "MikroTik RouterOS ($routerName)",
            version = "RouterOS v7.14"
        )

        _activeUsers.value = _activeUsers.value.mapIndexed { idx, active ->
            active.copy(
                address = if (subnetPrefix.contains(".")) "$subnetPrefix.${100 + idx}" else active.address,
                comment = "مستخدم متصل - $routerName"
            )
        }

        repositoryScope.launch {
            syncLiveSessionsAndNodes(config)
        }
    }

    private suspend fun syncLiveSessionsAndNodes(
        config: RouterConnectionConfig,
        wirelessInterfaces: List<Map<String, String>> = emptyList(),
        neighbors: List<Map<String, String>> = emptyList(),
        realIdentity: String = "",
        macToInterfaceMap: Map<String, String> = emptyList<Pair<String, String>>().toMap(),
        wirelessRegs: List<Map<String, String>> = emptyList(),
        vlans: List<Map<String, String>> = emptyList(),
        ipAddresses: List<Map<String, String>> = emptyList()
    ) {
        val activeList = _activeUsers.value
        val cardList = _cards.value

        val routerIpBase = config.ipAddress.trim()
        if (routerIpBase.isBlank()) return
        val subnetPrefix = if (routerIpBase.contains(".")) routerIpBase.substringBeforeLast(".") else routerIpBase
        val routerIpKey = routerIpBase
        val serverName = realIdentity.ifBlank { config.name.ifBlank { "السيرفر الرئيسي ($routerIpBase)" } }

        // 1. Build IP map: interface -> IP address
        val interfaceIpMap = mutableMapOf<String, String>()
        ipAddresses.forEach { a ->
            val iface = a["interface"]?.trim()
            val addr = a["address"]?.trim()
            if (!iface.isNullOrBlank() && !addr.isNullOrBlank()) {
                val ipOnly = addr.substringBefore("/")
                interfaceIpMap[iface] = ipOnly
            }
        }

        // 2. Load persistent nodes scoped to THIS router IP only
        val dbNodes = try {
            appDao?.getNetworkNodesByRouterSync(routerIpKey)?.filter {
                !it.id.startsWith("node_home_") &&
                !it.id.startsWith("demo_") &&
                it.id != "node_ap_main"
            }?.map {
                it.toNetworkNode().copy(
                    status = com.example.data.model.NodeStatus.OFFLINE,
                    isOnline = false,
                    connectedUsers = 0,
                    connectedClients = emptyList()
                )
            }
        } catch (_: Exception) {
            emptyList<com.example.data.model.NetworkNode>()
        }

        val candidateSubNodes = mutableListOf<com.example.data.model.NetworkNode>()
        val handledNeighborKeys = mutableSetOf<String>()

        fun isNodeBlacklisted(id: String, ip: String, ifName: String, mac: String, vlanId: Int?): Boolean {
            if (deletedNodeIds.contains(id)) return true
            if (ip.isNotBlank() && deletedNodeKeys.contains(ip)) return true
            if (ifName.isNotBlank() && deletedNodeKeys.contains(ifName)) return true
            if (mac.isNotBlank() && (deletedNodeKeys.contains(mac.uppercase()) || deletedNodeKeys.contains(mac))) return true
            if (vlanId != null && deletedNodeKeys.contains("vlan_$vlanId")) return true
            return false
        }

        // 3. Process ALL Interfaces from _interfaceStats (even if empty, continue so old nodes are cleared)
        val allRouterInterfaces = _interfaceStats.value
        
        // Find default bridge for VLANs (like 'LAN' or 'VLAN' from the user's WebFig)
        val defaultBridgeName = allRouterInterfaces.firstOrNull { it.type.equals("bridge", true) && (it.name.equals("LAN", true) || it.name.equals("VLAN", true)) }?.name
            ?: allRouterInterfaces.firstOrNull { it.type.equals("bridge", true) }?.name
            ?: "LAN"

        allRouterInterfaces.forEach { iface ->
            val ifName = iface.name
            val ifType = iface.type.lowercase()
            val isRunning = iface.isRunning
            val isDisabled = iface.disabled

            val isVlan = ifType == "vlan" || ifName.contains("VLAN", true) || ifName.contains("ESLAN", true)
            val isBridge = ifType == "bridge"
            val isEther = ifType == "ether" || ifName.startsWith("ether", true)
            val isWireless = ifType == "wlan" || ifType == "wifi" || ifName.startsWith("wlan", true)

            if (isVlan) {
                val vlanObj = vlans.firstOrNull { it["name"].equals(ifName, true) }
                val vlanId = vlanObj?.get("vlan-id")?.toIntOrNull()
                    ?: Regex("""(?:ESLAN_NET_|VLAN_|VLAN|NET|V)?_?0*(\d+)""", RegexOption.IGNORE_CASE).find(ifName)?.groupValues?.get(1)?.toIntOrNull()

                val parentIf = vlanObj?.get("interface")?.takeIf { it.isNotBlank() } ?: defaultBridgeName

                val assignedIp = interfaceIpMap[ifName].orEmpty()

                if (isNodeBlacklisted("node_vlan_$ifName", assignedIp, ifName, iface.macAddress, vlanId)) {
                    return@forEach
                }

                // Check if a neighbor in /ip/neighbor matches this VLAN interface
                val matchedNeighbor = neighbors.firstOrNull { n ->
                    val nIf = n["interface"] ?: ""
                    val nAddr = n["address"] ?: ""
                    val nId = n["identity"] ?: ""
                    val nMac = n["mac-address"] ?: ""

                    nIf.equals(ifName, true) ||
                    (assignedIp.isNotBlank() && nAddr.isNotBlank() && nAddr == assignedIp) ||
                    (vlanId != null && (nId == "$vlanId" || nId.contains("($vlanId)", true) || nId.contains("(${vlanId.toString().padStart(2, '0')})", true) || nAddr.endsWith(".$vlanId")))
                }

                if (matchedNeighbor != null) {
                    val nMac = matchedNeighbor["mac-address"] ?: ""
                    val nAddr = matchedNeighbor["address"] ?: ""
                    if (nMac.isNotBlank()) handledNeighborKeys.add(nMac.uppercase())
                    if (nAddr.isNotBlank()) handledNeighborKeys.add(nAddr)
                    val nId = matchedNeighbor["identity"] ?: ""
                    if (nId.isNotBlank()) handledNeighborKeys.add(nId)

                    val nIdentity = matchedNeighbor["identity"] ?: matchedNeighbor["board"] ?: "نقطة $vlanId"
                    val nPlatform = matchedNeighbor["platform"] ?: matchedNeighbor["board"] ?: "MikroTik AP"
                    val effectiveIp = nAddr.ifBlank { assignedIp }

                    val displayName = when {
                        nIdentity.isNotBlank() && nIdentity != ifName -> "$nIdentity ($ifName)"
                        vlanId != null -> "نقطة $vlanId ($ifName)"
                        else -> "نقطة $ifName"
                    }

                    candidateSubNodes.add(
                        com.example.data.model.NetworkNode(
                            id = "node_vlan_$ifName",
                            name = displayName,
                            ipAddress = effectiveIp,
                            macAddress = nMac.ifBlank { iface.macAddress },
                            interfaceName = ifName,
                            parentInterface = parentIf,
                            vlanId = vlanId,
                            model = nPlatform,
                            role = "أكسس بوينت (بث)",
                            isOnline = true,
                            status = com.example.data.model.NodeStatus.ACTIVE,
                            nodeType = com.example.data.model.NetworkNodeType.DISTRIBUTION,
                            parentTowerId = "node_if_$parentIf",
                            rxSpeedKbps = iface.rxSpeedKbps,
                            txSpeedKbps = iface.txSpeedKbps,
                            totalBytesConsumed = iface.rxBytes + iface.txBytes,
                            pingMs = 0L,
                            ssid = nIdentity
                        )
                    )
                } else {
                    val effectiveStatus = when {
                        isDisabled -> com.example.data.model.NodeStatus.DISABLED
                        isRunning -> com.example.data.model.NodeStatus.ACTIVE
                        else -> com.example.data.model.NodeStatus.OFFLINE
                    }

                    val displayName = when {
                        iface.comment.isNotBlank() -> "${iface.comment} ($ifName)"
                        vlanId != null -> "نقطة بث ESLAN ($vlanId) - $ifName"
                        else -> "نقطة $ifName"
                    }

                    candidateSubNodes.add(
                        com.example.data.model.NetworkNode(
                            id = "node_vlan_$ifName",
                            name = displayName,
                            ipAddress = assignedIp,
                            macAddress = iface.macAddress,
                            interfaceName = ifName,
                            parentInterface = parentIf,
                            vlanId = vlanId,
                            model = "MikroTik VLAN Interface",
                            role = "نقطة توزيع فرعية (VLAN)",
                            isOnline = isRunning && !isDisabled,
                            status = effectiveStatus,
                            nodeType = com.example.data.model.NetworkNodeType.DISTRIBUTION,
                            parentTowerId = "node_if_$parentIf",
                            rxSpeedKbps = iface.rxSpeedKbps,
                            txSpeedKbps = iface.txSpeedKbps,
                            totalBytesConsumed = iface.rxBytes + iface.txBytes,
                            pingMs = 0L,
                            ssid = ifName
                        )
                    )
                }
            } else if (isBridge) {
                val assignedIp = interfaceIpMap[ifName] ?: routerIpBase
                if (!isNodeBlacklisted("node_if_$ifName", assignedIp, ifName, iface.macAddress, null)) {
                    candidateSubNodes.add(
                        com.example.data.model.NetworkNode(
                            id = "node_if_$ifName",
                            name = "جسر التوزيع الرئيسي ($ifName)",
                            ipAddress = assignedIp,
                            macAddress = iface.macAddress,
                            interfaceName = ifName,
                            model = "Bridge Switch",
                            role = "جسر التوزيع الرئيسي (Bridge)",
                            isOnline = isRunning && !isDisabled,
                            status = if (isDisabled) com.example.data.model.NodeStatus.DISABLED else if (isRunning) com.example.data.model.NodeStatus.ACTIVE else com.example.data.model.NodeStatus.OFFLINE,
                            nodeType = com.example.data.model.NetworkNodeType.MAIN_TOWER,
                            parentTowerId = "node_main_router",
                            rxSpeedKbps = iface.rxSpeedKbps,
                            txSpeedKbps = iface.txSpeedKbps,
                            totalBytesConsumed = iface.rxBytes + iface.txBytes
                        )
                    )
                }
            } else if (isEther) {
                // Physical port: do NOT create duplicate node if neighbor AP is connected, or if port is empty/slave
                val hasNeighborOnPort = neighbors.any { (it["interface"] ?: "").equals(ifName, true) }
                val assignedIp = interfaceIpMap[ifName].orEmpty()
                val hasComment = iface.comment.isNotBlank()
                val isPortActive = isRunning && !isDisabled

                // Include physical port if it has a neighbor, has a descriptive comment, has distinct IP, or is active/running
                if (!hasNeighborOnPort && (isPortActive || hasComment)) {
                    val portIp = assignedIp
                    if (!isNodeBlacklisted("node_if_$ifName", portIp, ifName, iface.macAddress, null)) {
                        val displayName = when {
                            hasComment -> "${iface.comment} ($ifName)"
                            ifName.equals("ether1", true) -> "منفذ $ifName (الإنترنت / WAN)"
                            else -> "برج / منفذ $ifName"
                        }
                        candidateSubNodes.add(
                            com.example.data.model.NetworkNode(
                                id = "node_if_$ifName",
                                name = displayName,
                                ipAddress = portIp,
                                macAddress = iface.macAddress,
                                interfaceName = ifName,
                                model = if (hasComment) iface.comment else "Ethernet Port",
                                role = if (ifName.equals("ether1", true)) "منفذ رئيسي WAN" else "برج إرسال / أكسس بوينت",
                                isOnline = isPortActive,
                                status = if (isDisabled) com.example.data.model.NodeStatus.DISABLED else if (isRunning) com.example.data.model.NodeStatus.ACTIVE else com.example.data.model.NodeStatus.OFFLINE,
                                nodeType = if (ifName.equals("ether1", true)) com.example.data.model.NetworkNodeType.MAIN_TOWER else com.example.data.model.NetworkNodeType.DISTRIBUTION,
                                parentTowerId = "node_main_router",
                                rxSpeedKbps = iface.rxSpeedKbps,
                                txSpeedKbps = iface.txSpeedKbps,
                                totalBytesConsumed = iface.rxBytes + iface.txBytes,
                                pingMs = 0L,
                                ssid = if (hasComment) iface.comment else ifName
                            )
                        )
                    }
                }
            } else if (isWireless) {
                val wObj = wirelessInterfaces.firstOrNull { it["name"].equals(ifName, true) }
                val ssid = wObj?.get("ssid") ?: ifName
                val band = wObj?.get("band")?.takeIf { it.isNotBlank() }.orEmpty()
                val assignedIp = interfaceIpMap[ifName] ?: routerIpBase

                if (!isNodeBlacklisted("node_wlan_$ifName", assignedIp, ifName, iface.macAddress, null)) {
                    candidateSubNodes.add(
                        com.example.data.model.NetworkNode(
                            id = "node_wlan_$ifName",
                            name = "نقطة بث لاسلكي ($ssid)",
                            ipAddress = assignedIp,
                            macAddress = iface.macAddress,
                            interfaceName = ifName,
                            model = if (band.isNotBlank()) "MikroTik Wireless ($band)" else "MikroTik Wireless",
                            role = "أكسس بوينت لاسلكي",
                            isOnline = isRunning && !isDisabled,
                            status = if (isDisabled) com.example.data.model.NodeStatus.DISABLED else if (isRunning) com.example.data.model.NodeStatus.ACTIVE else com.example.data.model.NodeStatus.OFFLINE,
                            nodeType = com.example.data.model.NetworkNodeType.DISTRIBUTION,
                            parentTowerId = "node_main_router",
                            ssid = ssid
                        )
                    )
                }
            }
        }

        // 4. Any remaining neighbors that didn't match any interface
        neighbors.forEach { n ->
            val nIdentity = n["identity"] ?: n["board"] ?: "برج متصل"
            val nAddress = n["address"] ?: ""
            val nMac = n["mac-address"] ?: ""
            val nInterface = n["interface"] ?: "ether1"
            val keyMac = nMac.uppercase()
            val keyAddr = nAddress

            val alreadyHandled = (keyMac.isNotBlank() && handledNeighborKeys.contains(keyMac)) ||
                    (keyAddr.isNotBlank() && handledNeighborKeys.contains(keyAddr)) ||
                    handledNeighborKeys.contains(nIdentity)

            if (!alreadyHandled && (nAddress.isNotBlank() || nMac.isNotBlank())) {
                val candidateId = "node_neighbor_${(nMac.ifBlank { nAddress }).replace(':', '_')}"
                if (!isNodeBlacklisted(candidateId, nAddress, nInterface, nMac, null)) {
                    // Check if already represented by an existing candidate node by IP or MAC
                    val existingCandidate = candidateSubNodes.firstOrNull { c ->
                        (nAddress.isNotBlank() && c.ipAddress == nAddress) ||
                        (nMac.isNotBlank() && c.macAddress.equals(nMac, true))
                    }
                    if (existingCandidate != null) {
                        val idx = candidateSubNodes.indexOf(existingCandidate)
                        candidateSubNodes[idx] = existingCandidate.copy(
                            name = if (existingCandidate.name.startsWith("منفذ") || existingCandidate.name.startsWith("نقطة")) "$nIdentity (${existingCandidate.interfaceName})" else existingCandidate.name,
                            model = n["platform"] ?: existingCandidate.model,
                            ssid = nIdentity
                        )
                    } else {
                        val isMikrotik = (n["platform"] ?: "").contains("MikroTik", true)
                        candidateSubNodes.add(
                            com.example.data.model.NetworkNode(
                                id = candidateId,
                                name = nIdentity,
                                ipAddress = nAddress,
                                macAddress = nMac,
                                interfaceName = nInterface,
                                model = n["platform"] ?: "RouterOS Device",
                                role = if (isMikrotik) "برج إرسال MikroTik" else "جهاز شبكة متصل",
                                isOnline = true,
                                status = com.example.data.model.NodeStatus.ACTIVE,
                                nodeType = if (isMikrotik) com.example.data.model.NetworkNodeType.MAIN_TOWER else com.example.data.model.NetworkNodeType.DISTRIBUTION,
                                ssid = nIdentity,
                                parentTowerId = "node_if_$nInterface"
                            )
                        )
                    }
                }
            }
        }

        // 5. Integrate custom manually added nodes
        customAddedNodes.forEach { customNode ->
            if (!isNodeBlacklisted(customNode.id, customNode.ipAddress, customNode.interfaceName, customNode.macAddress, customNode.vlanId)) {
                val matchIdx = candidateSubNodes.indexOfFirst {
                    it.id == customNode.id ||
                    (customNode.ipAddress.isNotBlank() && it.ipAddress == customNode.ipAddress)
                }
                if (matchIdx >= 0) {
                    candidateSubNodes[matchIdx] = candidateSubNodes[matchIdx].copy(
                        name = customNode.name,
                        location = customNode.location,
                        role = customNode.role,
                        nodeType = customNode.nodeType,
                        parentTowerId = customNode.parentTowerId,
                        parentTowerName = customNode.parentTowerName
                    )
                } else {
                    candidateSubNodes.add(customNode)
                }
            }
        }

        // 6. Sync with DB: Preserve custom node settings ONLY for user-created nodes; NEVER overwrite live router node names/roles/parents
        dbNodes?.forEach { dbNode ->
            if (!isNodeBlacklisted(dbNode.id, dbNode.ipAddress, dbNode.interfaceName, dbNode.macAddress, dbNode.vlanId)) {
                val matchIdx = candidateSubNodes.indexOfFirst { c ->
                    c.id == dbNode.id ||
                    (dbNode.ipAddress.isNotBlank() && c.ipAddress == dbNode.ipAddress) ||
                    (dbNode.macAddress.isNotBlank() && c.macAddress.equals(dbNode.macAddress, true)) ||
                    (dbNode.vlanId != null && c.vlanId == dbNode.vlanId) ||
                    (dbNode.interfaceName.isNotBlank() && c.interfaceName.equals(dbNode.interfaceName, true))
                }
                val isCustomNode = dbNode.id.startsWith("custom_")
                if (matchIdx >= 0) {
                    val live = candidateSubNodes[matchIdx]
                    candidateSubNodes[matchIdx] = if (isCustomNode) {
                        live.copy(
                            name = dbNode.name.ifBlank { live.name },
                            location = dbNode.location.ifBlank { live.location },
                            parentTowerId = dbNode.parentTowerId ?: live.parentTowerId,
                            parentTowerName = dbNode.parentTowerName ?: live.parentTowerName,
                            role = dbNode.role.ifBlank { live.role }
                        )
                    } else {
                        live.copy(
                            location = live.location.ifBlank { dbNode.location }
                        )
                    }
                } else if (isCustomNode) {
                    // Only preserve user-created custom nodes as offline when not matched on the live router
                    candidateSubNodes.add(dbNode.copy(isOnline = false, status = com.example.data.model.NodeStatus.OFFLINE, connectedUsers = 0))
                }
            }
        }

        // 7. Strict Final Deduplication of Sub-Nodes by IP, then MAC, then ID
        val deduplicatedSubNodes = mutableListOf<com.example.data.model.NetworkNode>()
        val seenIps = mutableSetOf<String>()
        val seenMacs = mutableSetOf<String>()
        val seenIds = mutableSetOf<String>()

        candidateSubNodes.forEach { node ->
            val cleanIp = node.ipAddress.trim()
            val cleanMac = node.macAddress.trim().uppercase()
            val cleanId = node.id.trim()

            val ipClash = cleanIp.isNotBlank() && cleanIp != routerIpBase && cleanIp != "$subnetPrefix.254" && seenIps.contains(cleanIp)
            val macClash = cleanMac.isNotBlank() && !cleanMac.startsWith("48:A9:8A:76:FB") && seenMacs.contains(cleanMac)
            val idClash = seenIds.contains(cleanId)

            if (!ipClash && !macClash && !idClash) {
                if (cleanIp.isNotBlank() && cleanIp != routerIpBase && cleanIp != "$subnetPrefix.254") seenIps.add(cleanIp)
                if (cleanMac.isNotBlank() && !cleanMac.startsWith("48:A9:8A:76:FB")) seenMacs.add(cleanMac)
                seenIds.add(cleanId)
                deduplicatedSubNodes.add(node)
            }
        }

        // 8. Intelligent Client Matching Engine
        val assignedUserIds = mutableSetOf<String>()
        val userToNodeMap = mutableMapOf<String, String>()

        val processedSubNodes = deduplicatedSubNodes.map { node ->
            val matchingClients = activeList.filter { u ->
                if (assignedUserIds.contains(u.id)) return@filter false
                val cleanMac = u.macAddress.uppercase()
                val assignedIf = macToInterfaceMap[cleanMac]?.uppercase() ?: u.nodeName.uppercase()
                val nodeIf = node.interfaceName.uppercase()

                // Direct Interface Match
                val isPortMatch = nodeIf.isNotBlank() && (assignedIf == nodeIf || assignedIf.startsWith("$nodeIf."))
                
                // Wireless Reg Match
                val isWirelessMatch = wirelessRegs.any { 
                    it["mac-address"].equals(cleanMac, true) && it["interface"].equals(node.interfaceName, true) 
                }

                // Name/Server Match
                val isNameMatch = u.serverName.equals(node.interfaceName, true) || u.serverName.equals(node.name, true)

                isPortMatch || isWirelessMatch || isNameMatch
            }

            matchingClients.forEach {
                assignedUserIds.add(it.id)
                userToNodeMap[it.id] = node.name
            }

            val totalBytes = matchingClients.sumOf { it.bytesIn + it.bytesOut }
            node.copy(
                connectedUsers = matchingClients.size,
                totalBytesConsumed = if (totalBytes > 0) totalBytes else node.totalBytesConsumed,
                connectedClients = matchingClients.map { u ->
                    val dev = com.example.data.util.DeviceDetector.detectDevice(u.macAddress, u.hostName, u.user)
                    com.example.data.model.NodeConnectedClient(
                        id = u.id, cardName = u.user, ipAddress = u.address, macAddress = u.macAddress,
                        rxRateMbps = (u.bytesIn / (1024.0 * 1024.0)), txRateMbps = (u.bytesOut / (1024.0 * 1024.0)),
                        uptime = u.uptime, bytesUsed = u.bytesIn + u.bytesOut, deviceInfo = dev
                    )
                }
            )
        }.toMutableList()

        // 3. Central Gateway / Main Router Node
        val remainingClients = activeList.filter { !assignedUserIds.contains(it.id) }
        val mainRouterNode = com.example.data.model.NetworkNode(
            id = "node_main_router",
            name = serverName,
            ipAddress = routerIpBase,
            macAddress = allRouterInterfaces.firstOrNull { it.macAddress.isNotBlank() }?.macAddress.orEmpty(),
            interfaceName = "ALL",
            model = _resourceState.value.boardName.ifBlank { "MikroTik Router" },
            role = "السيرفر الرئيسي (Gateway)",
            isOnline = true,
            connectedUsers = remainingClients.size,
            uptime = _resourceState.value.uptime,
            nodeType = com.example.data.model.NetworkNodeType.MAIN_TOWER,
            connectedClients = remainingClients.map { u ->
                val dev = com.example.data.util.DeviceDetector.detectDevice(u.macAddress, u.hostName, u.user)
                com.example.data.model.NodeConnectedClient(
                    id = u.id, cardName = u.user, ipAddress = u.address, macAddress = u.macAddress,
                    rxRateMbps = (u.bytesIn / (1024.0 * 1024.0)), txRateMbps = (u.bytesOut / (1024.0 * 1024.0)),
                    uptime = u.uptime, bytesUsed = u.bytesIn + u.bytesOut, deviceInfo = dev
                )
            }
        )

        val finalNodes = (listOf(mainRouterNode) + processedSubNodes).distinctBy { it.id }
        _networkNodes.value = finalNodes

        // Persist discovered and matched nodes scoped strictly to this routerIp, and purge stale rows
        try {
            val entities = finalNodes.map {
                com.example.data.local.NetworkNodeEntity.fromNetworkNode(it, routerIpKey)
            }
            if (entities.isEmpty()) {
                appDao?.deleteAllNodesForRouter(routerIpKey)
            } else {
                appDao?.insertOrUpdateNetworkNodes(entities)
                val activeIds = finalNodes.map { it.id }
                if (activeIds.size <= 900) {
                    appDao?.deleteStaleNodesForRouter(routerIpKey, activeIds)
                }
            }
        } catch (e: Exception) {
            // Ignore DB errors during background sync to prevent app crash
        }

        // 4. Update _activeUsers so each user's nodeName reflects the actual connected node
        _activeUsers.value = activeList.map { u ->
            val assignedNodeName = userToNodeMap[u.id] ?: serverName
            u.copy(nodeName = assignedNodeName)
        }

        // 5. Build live user sessions list from active users + historical cards
        val sessionList = mutableListOf<com.example.data.model.UserSessionRecord>()
        val activeUsernames = _activeUsers.value.map { it.user }.toSet()

        _activeUsers.value.forEachIndexed { index, active ->
            val cleanMac = active.macAddress.uppercase()
            val hostName = active.hostName.ifBlank { active.comment.ifBlank { "" } }
            val detected = if (active.deviceModel.isNotBlank()) {
                com.example.data.util.DeviceDetector.detectDevice(cleanMac, hostName, active.user).let { d ->
                    d.copy(modelName = active.deviceModel)
                }
            } else {
                com.example.data.util.DeviceDetector.detectDevice(cleanMac, hostName, active.user)
            }

            // Permanently cache device info in memory so sessions never lose device name or details
            lastKnownUserTelemetry[active.user] = UserKnownTelemetry(
                macAddress = cleanMac,
                ipAddress = active.address,
                hostName = hostName,
                nodeName = active.nodeName,
                deviceInfo = detected
            )

            val matchingCard = cardList.find { it.name == active.user }
            val cardProfile = matchingCard?.profile?.takeIf { it.isNotBlank() } ?: "افتراضية"
            val matchingProfile = _profiles.value.find { it.name.equals(cardProfile, ignoreCase = true) }
            val resolvedPrice = matchingCard?.price?.takeIf { it.isNotBlank() && it != "0 ر.ي" }
                ?: matchingProfile?.price?.takeIf { it.isNotBlank() && it != "0 ر.ي" }
                ?: "غير محدد"

            val upSec = parseUptimeToSeconds(active.uptime)
            val loginTs = if (upSec > 0) System.currentTimeMillis() - (upSec * 1000L) else System.currentTimeMillis()
            val loginDisplay = NetworkUtils.formatArabicFullDateTime(loginTs)

            val packageLimit = matchingCard?.limitBytesTotal ?: 0L
            val isQuotaOver = matchingCard?.isExpiredQuota ?: (packageLimit > 0L && (active.bytesIn + active.bytesOut) >= packageLimit)

            sessionList.add(
                com.example.data.model.UserSessionRecord(
                    id = "sess_active_${active.user}",
                    username = active.user,
                    ipAddress = active.address.ifBlank { "غير مسجل" },
                    macAddress = cleanMac.ifBlank { "غير مسجل" },
                    isOnline = true,
                    loginTime = loginDisplay,
                    logoutTime = "متصل حالياً",
                    duration = active.uptime.ifBlank { "0s" },
                    bytesIn = active.bytesIn,
                    bytesOut = active.bytesOut,
                    totalBytes = active.bytesIn + active.bytesOut,
                    terminateReason = if (isQuotaOver) "انتهى الرصيد (استنفد حصة البيانات)" else "جلسة نشطة متصلة عبر ${active.nodeName}",
                    profile = cardProfile,
                    price = resolvedPrice,
                    deviceInfo = detected,
                    comment = if (hostName.isNotBlank()) "اسم الجهاز: $hostName" else "مستخدم متصل",
                    nodeName = active.nodeName,
                    packageLimitBytes = packageLimit,
                    isQuotaExhausted = isQuotaOver
                )
            )
        }

        // Add previous sessions from cards with historical usage preserving device & node info
        cardList.forEachIndexed { index, card ->
            if (!activeUsernames.contains(card.name)) {
                val isUsed = card.uptime != "0s" || card.bytesIn > 0 || card.bytesOut > 0
                val packageLimit = card.limitBytesTotal
                val isDataExhausted = card.isExpiredQuota
                val isTimeExpired = card.isExpiredValidity
                val isExpired = card.isExpired

                val reason = when {
                    isDataExhausted -> "انتهى الرصيد (استنفد حجم البيانات المقررة: ${if (packageLimit > 0) NetworkUtils.formatBytes(packageLimit) else "100%"})"
                    isTimeExpired -> "انتهت الصلاحية (انقضاء وقت الكرت: ${card.limitUptime.ifBlank { card.uptime }})"
                    card.disabled -> "تم إيقاف الكرت من قبل الإدارة"
                    isUsed -> "جلسة سابقة مكتملة (تسجيل خروج)"
                    else -> "كرت متاح في المخزون (غير مباع بعد)"
                }

                // Look up last known device telemetry for this subscriber so device info is never lost
                val known = lastKnownUserTelemetry[card.name]
                val resolvedMac = known?.macAddress?.takeIf { it.isNotBlank() } ?: "مسجل بالراوتر"
                val resolvedIp = known?.ipAddress?.takeIf { it.isNotBlank() } ?: "غير متصل حالياً"
                val resolvedNode = known?.nodeName?.takeIf { it.isNotBlank() } ?: serverName
                val resolvedDevice = known?.deviceInfo ?: com.example.data.util.DeviceDetector.detectDevice("", card.comment, card.name)

                sessionList.add(
                    com.example.data.model.UserSessionRecord(
                        id = "sess_card_${card.name}",
                        username = card.name,
                        ipAddress = resolvedIp,
                        macAddress = resolvedMac,
                        isOnline = false,
                        loginTime = if (isUsed) "جلسة سابقة (استهلاك ${NetworkUtils.formatBytes(card.bytesIn + card.bytesOut)})" else "غير مستخدم بعد",
                        logoutTime = if (isExpired) (if (isDataExhausted) "انتهى الرصيد" else "انتهت الصلاحية") else if (isUsed) "جلسة مغلقة" else "جاهز للاستخدام",
                        duration = card.uptime.ifBlank { "0s" },
                        bytesIn = card.bytesIn,
                        bytesOut = card.bytesOut,
                        totalBytes = card.bytesIn + card.bytesOut,
                        terminateReason = reason,
                        profile = card.profile,
                        price = card.price.ifBlank { "غير محدد" },
                        deviceInfo = resolvedDevice,
                        comment = card.comment.ifBlank { if (isUsed) "كرت مستخدم سابق" else "كرت جاهز للبيع" },
                        nodeName = resolvedNode,
                        packageLimitBytes = packageLimit,
                        isQuotaExhausted = isDataExhausted
                    )
                )
            }
        }

        _userSessions.value = sessionList

        // 6. Activity events log strictly from real active users
        val eventsList = mutableListOf<com.example.data.model.UserActivityEvent>()
        _activeUsers.value.take(15).forEachIndexed { idx, u ->
            val dev = com.example.data.util.DeviceDetector.detectDevice(u.macAddress, u.hostName, u.user)
            val hostStr = if (u.hostName.isNotBlank()) " [${u.hostName}]" else ""
            eventsList.add(
                com.example.data.model.UserActivityEvent(
                    id = "evt_live_$idx",
                    username = u.user,
                    eventType = "تسجيل دخول",
                    timestamp = "نشط حالياً (${u.uptime})",
                    details = "متصل عبر ${u.nodeName}$hostStr (${u.loginBy})",
                    ipAddress = u.address,
                    macAddress = u.macAddress,
                    deviceInfo = dev
                )
            )
        }
        _activityEvents.value = eventsList
    }

    /**
     * Calculates real-time Rx and Tx traffic speed in Kbps based on delta bytes across polling intervals.
     * Uses a sliding window average to provide a professional, stable, and accurate speed reading.
     */
    private fun calculateAndUpdateLiveTrafficSpeeds(interfaces: List<com.example.data.model.InterfaceStats>) {
        if (interfaces.isEmpty()) return
        val now = System.currentTimeMillis()
        val prevTime = lastTrafficCalculationTimeMs

        // Ignore sub-350ms duplicate triggers so speed doesn't drop to 0 or spike abnormally
        if (prevTime > 0L && (now - prevTime) < 350L) {
            return
        }
        lastTrafficCalculationTimeMs = now

        // Focus on active, running non-loopback interfaces, or total aggregate if few
        val activeIfaces = interfaces.filter { it.isRunning && !it.disabled && it.type != "loopback" }
        val targetIfaces = if (activeIfaces.isNotEmpty()) activeIfaces else interfaces

        var totalDeltaRxBytes = 0L
        var totalDeltaTxBytes = 0L
        var hasValidPreviousData = false

        for (iface in targetIfaces) {
            val prev = lastInterfaceBytesMap[iface.name]
            if (prev != null) {
                // Handle counter resets (if iface was restarted)
                val deltaRx = if (iface.rxBytes >= prev.first) iface.rxBytes - prev.first else 0L
                val deltaTx = if (iface.txBytes >= prev.second) iface.txBytes - prev.second else 0L

                totalDeltaRxBytes += deltaRx
                totalDeltaTxBytes += deltaTx
                hasValidPreviousData = true
            }
            lastInterfaceBytesMap[iface.name] = Pair(iface.rxBytes, iface.txBytes)
        }

        if (hasValidPreviousData && prevTime > 0L) {
            val deltaSec = ((now - prevTime) / 1000.0).coerceIn(0.4, 25.0)

            // Raw calculation: (Bytes * 8) / (1024 * seconds) = Kbps
            val rawRxKbps = ((totalDeltaRxBytes * 8.0) / (1024.0 * deltaSec)).coerceAtLeast(0.0)
            val rawTxKbps = ((totalDeltaTxBytes * 8.0) / (1024.0 * deltaSec)).coerceAtLeast(0.0)

            // Professional Smoothing: Sliding Window Average (Thread-safe)
            val smoothedRx = synchronized(rxSpeedWindow) {
                rxSpeedWindow.add(rawRxKbps)
                if (rxSpeedWindow.size > WINDOW_SIZE) rxSpeedWindow.removeAt(0)
                rxSpeedWindow.average()
            }
            val smoothedTx = synchronized(txSpeedWindow) {
                txSpeedWindow.add(rawTxKbps)
                if (txSpeedWindow.size > WINDOW_SIZE) txSpeedWindow.removeAt(0)
                txSpeedWindow.average()
            }

            _resourceState.value = _resourceState.value.copy(
                rxSpeedKbps = smoothedRx,
                txSpeedKbps = smoothedTx
            )
            recordBandwidthPoint(smoothedRx, smoothedTx)
        }
    }

    private val _lastSyncError = MutableStateFlow<String?>(null)
    val lastSyncError: StateFlow<String?> = _lastSyncError.asStateFlow()

    suspend fun refreshProfilesFromRouter() {
        val config = activeConfig ?: return
        if (config.isDemoMode) return
        withContext(Dispatchers.IO) {
            if (isApiSocketMode) {
                val res = routerOsApiClient.getHotspotProfiles()
                if (res.isSuccess) {
                    _profiles.value = res.getOrDefault(emptyList())
                }
            } else {
                try {
                    val protocol = if (config.useHttps) "https" else "http"
                    val baseUrl = "$protocol://${config.ipAddress}:${config.port}"
                    val credential = Credentials.basic(config.username, config.password)
                    val list = mutableListOf<HotspotProfile>()
                    var hsOk = false
                    var umOk = false

                    try {
                        val pReq = Request.Builder().url("$baseUrl/rest/ip/hotspot/user/profile").header("Authorization", credential).build()
                        routerCall(pReq).execute().use { pResp ->
                            if (pResp.isSuccessful) {
                                hsOk = true
                                val jsonArray = JSONArray(pResp.body?.string().orEmpty())
                                for (i in 0 until jsonArray.length()) {
                                    val obj = jsonArray.getJSONObject(i)
                                    val name = obj.optString("name", "default")
                                    list.add(HotspotProfile(
                                        id = obj.optString(".id", "p_$i"),
                                        name = name,
                                        rateLimit = obj.optString("rate-limit", "غير محدد"),
                                        sessionTimeout = obj.optString("session-timeout", "غير محدد"),
                                        source = "hotspot",
                                        comment = obj.optString("comment", "")
                                    ))
                                }
                            }
                        }
                    } catch (_: Exception) {}

                    try {
                        val umReq = Request.Builder().url("$baseUrl/rest/user-manager/profile").header("Authorization", credential).build()
                        routerCall(umReq).execute().use { umResp ->
                            if (umResp.isSuccessful) {
                                umOk = true
                                val umArray = JSONArray(umResp.body?.string().orEmpty())
                                for (i in 0 until umArray.length()) {
                                    val obj = umArray.getJSONObject(i)
                                    val name = obj.optString("name", "")
                                    if (name.isNotBlank() && list.none { it.name.equals(name, ignoreCase = true) }) {
                                        list.add(HotspotProfile(
                                            id = obj.optString(".id", "um_$i"),
                                            name = name,
                                            validity = obj.optString("validity", "1d"),
                                            source = "usermanager_v7",
                                            comment = obj.optString("comment", "")
                                        ))
                                    }
                                }
                            }
                        }
                    } catch (_: Exception) {}

                    if (hsOk || umOk) {
                        if (!hsOk) {
                            _profiles.value.filter { it.isHotspot }.forEach { hsP ->
                                if (list.none { it.name.equals(hsP.name, ignoreCase = true) }) list.add(hsP)
                            }
                        }
                        if (!umOk) {
                            _profiles.value.filter { it.isUserManager }.forEach { umP ->
                                if (list.none { it.name.equals(umP.name, ignoreCase = true) }) list.add(umP)
                            }
                        }
                        _profiles.value = list
                    }
                } catch (_: Exception) {}
            }
        }
    }

    /**
     * Periodically queries live network interface statistics to calculate continuous Rx/Tx network speed
     * in Kbps without performing a full sync.
     */
    suspend fun pollLiveTrafficSpeeds(): Result<Unit> {
        val config = activeConfig ?: return Result.failure(Exception("لم يتم ضبط إعدادات الاتصال"))
        if (config.isDemoMode) {
            val current = _resourceState.value
            val newRx = (current.rxSpeedKbps + Random.nextDouble(-400.0, 500.0)).coerceAtLeast(350.0)
            val newTx = (current.txSpeedKbps + Random.nextDouble(-200.0, 300.0)).coerceAtLeast(180.0)
            _resourceState.value = current.copy(
                rxSpeedKbps = newRx,
                txSpeedKbps = newTx
            )
            recordBandwidthPoint(newRx, newTx)
            return Result.success(Unit)
        }

        // Skip polling when a full sync is already running (it also updates traffic speeds)
        if (!syncMutex.tryLock()) {
            return Result.success(Unit)
        }
        return try {
            withContext(Dispatchers.IO) {
                val currentConfig = activeConfig ?: return@withContext Result.failure(Exception("تم إنهاء الاتصال"))
                if (currentConfig.isDemoMode) return@withContext Result.success(Unit)

                if (isApiSocketMode) {
                    val ifRes = routerOsApiClient.getInterfaceStats()
                    if (ifRes.isFailure) {
                        return@withContext Result.failure(
                            ifRes.exceptionOrNull() ?: Exception("تعذر جلب إحصائيات المنافذ من الراوتر")
                        )
                    }
                    val ifList = ifRes.getOrThrow()
                    _interfaceStats.value = ifList
                    if (ifList.isNotEmpty()) {
                        calculateAndUpdateLiveTrafficSpeeds(ifList)
                    }
                    Result.success(Unit)
                } else {
                    val protocol = if (currentConfig.useHttps) "https" else "http"
                    val baseUrl = "$protocol://${currentConfig.ipAddress}:${currentConfig.port}"
                    val credential = Credentials.basic(currentConfig.username, currentConfig.password)
                    val ifReq = Request.Builder()
                        .url("$baseUrl/rest/interface?.proplist=.id,name,type,mac-address,rx-byte,tx-byte,rx-packet,tx-packet,running,disabled,comment")
                        .header("Authorization", credential)
                        .build()
                    routerCall(ifReq).execute().use { ifResp ->
                        if (!ifResp.isSuccessful) {
                            return@withContext Result.failure(Exception("تعذر جلب إحصائيات المنافذ (HTTP ${ifResp.code})"))
                        }
                        val ifArr = JSONArray(ifResp.body?.string() ?: "[]")
                        val ifList = mutableListOf<com.example.data.model.InterfaceStats>()
                        for (i in 0 until ifArr.length()) {
                            val o = ifArr.getJSONObject(i)
                            ifList.add(
                                com.example.data.model.InterfaceStats(
                                    id = o.optString(".id", "if$i"),
                                    name = o.optString("name", "ether${i + 1}"),
                                    type = o.optString("type", "ether"),
                                    macAddress = o.optString("mac-address", ""),
                                    rxBytes = o.optLong("rx-byte", 0L),
                                    txBytes = o.optLong("tx-byte", 0L),
                                    rxPackets = o.optLong("rx-packet", 0L),
                                    txPackets = o.optLong("tx-packet", 0L),
                                    isRunning = o.optBoolean("running", true),
                                    disabled = o.optBoolean("disabled", false),
                                    comment = o.optString("comment", "")
                                )
                            )
                        }
                        _interfaceStats.value = ifList
                        if (ifList.isNotEmpty()) {
                            calculateAndUpdateLiveTrafficSpeeds(ifList)
                        }
                        Result.success(Unit)
                    }
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            syncMutex.unlock()
        }
    }

    suspend fun refreshCardsFromRouter() {
        val config = activeConfig ?: return
        if (config.isDemoMode) return
        withContext(Dispatchers.IO) {
            if (isApiSocketMode) {
                val hotspotCardsRes = routerOsApiClient.getHotspotUsers()
                val umCardsRes = routerOsApiClient.getUserManagerUsers()
                val hotspotCards = hotspotCardsRes.getOrNull()
                val umCards = umCardsRes.getOrNull()
                if (hotspotCards != null || umCards != null) {
                    val combinedCards = mutableListOf<HotspotCard>()
                    if (hotspotCards != null) {
                        combinedCards.addAll(hotspotCards)
                    } else {
                        combinedCards.addAll(_cards.value.filter { !it.isUserManagerCard })
                    }
                    val existingNames = combinedCards.map { it.name }.toSet()
                    if (umCards != null) {
                        umCards.forEach { umCard ->
                            if (!existingNames.contains(umCard.name)) {
                                combinedCards.add(umCard)
                            }
                        }
                    } else {
                        _cards.value.filter { it.isUserManagerCard }.forEach { umCard ->
                            if (!existingNames.contains(umCard.name)) {
                                combinedCards.add(umCard)
                            }
                        }
                    }
                    val currentInMemory = _cards.value.associateBy { it.name }
                    val mergedCards = mutableListOf<HotspotCard>()
                    val processedNames = mutableSetOf<String>()

                    for (c in combinedCards) {
                        val cached = currentInMemory[c.name]
                        val merged = if (cached != null) {
                            c.copy(
                                price = c.price.ifBlank { cached.price },
                                cardType = c.cardType.ifBlank { cached.cardType }
                            )
                        } else c
                        mergedCards.add(merged)
                        processedNames.add(c.name)
                    }

                    val distinctCards = mergedCards.distinctBy { it.name }
                    val nowSocketMs = System.currentTimeMillis()
                    if (lastUmHistoryFetchMs == 0L || (nowSocketMs - lastUmHistoryFetchMs) >= 180_000L) {
                        lastUmHistoryFetchMs = nowSocketMs
                        try {
                            val umSessions = routerOsApiClient.getUserManagerSessions().getOrNull().orEmpty()
                            if (umSessions.isNotEmpty()) {
                                processHistoricalUmSessions(umSessions)
                            }
                        } catch (_: Exception) {}
                    }
                    val sortedCards = sortCardsByNewestFirst(
                        enrichCardsWithProfilePrices(distinctCards, _profiles.value)
                    )
                    _cards.value = sortedCards
                    syncCardsToRoom(sortedCards)
                    notifyDataRefreshed()
                }
            } else {
                try {
                    val protocol = if (config.useHttps) "https" else "http"
                    val baseUrl = "$protocol://${config.ipAddress}:${config.port}"
                    val credential = Credentials.basic(config.username, config.password)
                    val cardList = mutableListOf<HotspotCard>()
                    var hsOk = false
                    var umOk = false

                    val userReq = Request.Builder().url("$baseUrl/rest/ip/hotspot/user").header("Authorization", credential).build()
                    routerCall(userReq).execute().use { userResp ->
                        if (userResp.isSuccessful) {
                            hsOk = true
                            val userArray = JSONArray(userResp.body?.string() ?: "[]")
                            for (i in 0 until userArray.length()) {
                                val obj = userArray.getJSONObject(i)
                                val name = obj.optString("name", "card$i")
                                val comment = obj.optString("comment", "")
                                val profile = obj.optString("profile", "default")
                                val price = extractPriceFromText(comment, profile, name)
                                val upUsed = NetworkUtils.parseSizeToBytes(obj.optString("bytes-in", "0"))
                                val downUsed = NetworkUtils.parseSizeToBytes(obj.optString("bytes-out", "0"))
                                val totalLimit = NetworkUtils.parseSizeToBytes(obj.optString("limit-bytes-total", "0")).takeIf { it > 0L }
                                    ?: NetworkUtils.parseSizeToBytes(obj.optString("limit-bytes-out", "0")).takeIf { it > 0L }
                                    ?: NetworkUtils.parseSizeToBytes(obj.optString("limit-bytes-in", "0"))
                                cardList.add(
                                    HotspotCard(
                                        id = obj.optString(".id", "u$i"),
                                        name = name,
                                        password = obj.optString("password", ""),
                                        profile = profile,
                                        uptime = obj.optString("uptime", "0s"),
                                        bytesIn = upUsed,
                                        bytesOut = downUsed,
                                        limitUptime = obj.optString("limit-uptime", ""),
                                        limitBytesTotal = totalLimit,
                                        comment = comment,
                                        disabled = obj.optBoolean("disabled", false),
                                        price = price,
                                        cardType = "hotspot",
                                        createdAtHint = NetworkUtils.parseRouterDateToEpoch(comment) ?: 0L
                                    )
                                )
                            }
                        } else {
                            cardList.addAll(_cards.value.filter { !it.isUserManagerCard })
                        }
                    }

                    val umUserProfileMap = fetchRestUmUserProfiles(baseUrl, credential)
                    try {
                        val umReq = Request.Builder()
                            .url("$baseUrl/rest/user-manager/user?.proplist=.id,name,username,password,profile,actual-profile,uptime,download-used,upload-used,download-limit,total-limit,transfer-limit,time-limit,creation-time,start-time,started,till-time,end-time,last-seen,last-logged-in,comment,disabled")
                            .header("Authorization", credential)
                            .build()
                        routerCall(umReq).execute().use { umResp ->
                            if (umResp.isSuccessful) {
                                umOk = true
                                val umArray = JSONArray(umResp.body?.string() ?: "[]")
                                val existingNames = cardList.map { it.name }.toSet()
                                for (i in 0 until umArray.length()) {
                                    val obj = umArray.getJSONObject(i)
                                    val name = obj.optString("name", "").ifBlank { obj.optString("username", "") }
                                    if (name.isNotBlank() && !existingNames.contains(name)) {
                                        val comment = obj.optString("comment", "")
                                        val umFallback = umUserProfileMap[name.trim().lowercase()]
                                        val profile = obj.optString("actual-profile", "")
                                            .ifBlank { obj.optString("profile", "") }
                                            .ifBlank { umFallback?.first.orEmpty() }
                                            .ifBlank { "UserManager" }
                                        val price = extractPriceFromText(comment, profile, name)
                                        val downUsed = NetworkUtils.parseSizeToBytes(obj.optString("download-used", "0"))
                                        val upUsed = NetworkUtils.parseSizeToBytes(obj.optString("upload-used", "0"))
                                        val dlLimit = NetworkUtils.parseSizeToBytes(obj.optString("download-limit", "0"))
                                        val totLimit = NetworkUtils.parseSizeToBytes(obj.optString("total-limit", "0"))
                                        val transLimit = NetworkUtils.parseSizeToBytes(obj.optString("transfer-limit", "0"))
                                        val bestLimit = if (totLimit > 0L) totLimit else if (transLimit > 0L) transLimit else dlLimit
                                        val dateHint = listOfNotNull(
                                            obj.optString("creation-time"),
                                            obj.optString("start-time"),
                                            obj.optString("started"),
                                            comment.takeIf { it.isNotBlank() },
                                            obj.optString("last-seen"),
                                            obj.optString("last-logged-in"),
                                            obj.optString("till-time"),
                                            obj.optString("end-time"),
                                            umFallback?.second?.takeIf { it.isNotBlank() }
                                        ).firstNotNullOfOrNull { raw ->
                                            if (raw.isBlank()) null else NetworkUtils.parseRouterDateToEpoch(raw)
                                        } ?: 0L
                                        cardList.add(
                                            HotspotCard(
                                                id = obj.optString(".id", "um$i"),
                                                name = name,
                                                password = obj.optString("password", ""),
                                                profile = profile,
                                                uptime = obj.optString("uptime", "0s"),
                                                bytesIn = upUsed,
                                                bytesOut = downUsed,
                                                limitUptime = obj.optString("time-limit", ""),
                                                limitBytesTotal = bestLimit,
                                                comment = comment,
                                                disabled = obj.optBoolean("disabled", false),
                                                price = price,
                                                cardType = "usermanager",
                                                createdAtHint = dateHint
                                            )
                                        )
                                    }
                                }
                            }
                        }
                    } catch (_: Exception) {}

                    if (!umOk) {
                        val existingNames = cardList.map { it.name }.toSet()
                        _cards.value.filter { it.isUserManagerCard }.forEach { umCard ->
                            if (!existingNames.contains(umCard.name)) {
                                cardList.add(umCard)
                            }
                        }
                    }

                    val nowRestCardsMs = System.currentTimeMillis()
                    if (lastUmHistoryFetchMs == 0L || (nowRestCardsMs - lastUmHistoryFetchMs) >= 180_000L) {
                        lastUmHistoryFetchMs = nowRestCardsMs
                        fetchRestUserManagerSessions(baseUrl, credential)
                    }

                    if (hsOk || umOk) {
                        val currentInMemory = _cards.value.associateBy { it.name }
                        val mergedList = mutableListOf<HotspotCard>()
                        val processedNames = mutableSetOf<String>()

                        for (c in cardList) {
                            val cached = currentInMemory[c.name]
                            val merged = if (cached != null) {
                                c.copy(
                                    price = c.price.ifBlank { cached.price },
                                    cardType = c.cardType.ifBlank { cached.cardType }
                                )
                            } else c
                            mergedList.add(merged)
                            processedNames.add(c.name)
                        }

                        val sortedCards = sortCardsByNewestFirst(mergedList.distinctBy { it.name })
                        _cards.value = sortedCards
                        syncCardsToRoom(sortedCards)
                        notifyDataRefreshed()
                    }
                } catch (_: Exception) {}
            }
        }
    }

    private suspend fun fetchFastTelemetryFromSocket() {
        withContext(Dispatchers.IO) {
            if (activeConfig == null) return@withContext

            val resResult = routerOsApiClient.getSystemResource()
            if (resResult.isSuccess) {
                val res = resResult.getOrThrow()
                val current = _resourceState.value
                val formattedBoard = current.boardName.ifBlank { res.boardName }
                _resourceState.value = res.copy(
                    boardName = formattedBoard,
                    voltage = current.voltage,
                    temperature = current.temperature,
                    rxSpeedKbps = current.rxSpeedKbps,
                    txSpeedKbps = current.txSpeedKbps
                )
            }

            val interfaceStatsRes = routerOsApiClient.getInterfaceStats()
            if (interfaceStatsRes.isSuccess) {
                val ifList = interfaceStatsRes.getOrThrow()
                _interfaceStats.value = ifList
                if (ifList.isNotEmpty()) {
                    calculateAndUpdateLiveTrafficSpeeds(ifList)
                }
            }

            val activeResult = routerOsApiClient.getActiveHotspotUsers()
            if (activeResult.isSuccess) {
                val macHost = cachedMacToHostName
                val ipHost = cachedIpToHostName
                val macIf = cachedMacToInterface
                val macSrv = cachedMacToServer
                val enrichedActive = activeResult.getOrThrow().map { act ->
                    val normMac = act.macAddress.uppercase().trim()
                    val resolvedHost = act.hostName.ifBlank {
                        macHost[normMac] ?: ipHost[act.address] ?: act.comment
                    }
                    val resolvedNode = macIf[normMac] ?: act.nodeName.ifBlank { "السيرفر الرئيسي" }
                    val resolvedServer = macSrv[normMac] ?: act.serverName.ifBlank { "hotspot1" }
                    val device = com.example.data.util.DeviceDetector.detectDevice(normMac, resolvedHost, act.user)
                    val detectedModel = "${device.brand} ${device.modelName}".trim()
                    act.copy(
                        macAddress = normMac.ifBlank { act.macAddress },
                        hostName = resolvedHost,
                        serverName = resolvedServer,
                        nodeName = resolvedNode,
                        deviceModel = act.deviceModel.ifBlank { detectedModel }
                    )
                }
                _activeUsers.value = enrichedActive
            }

            if (resResult.isFailure && activeResult.isFailure && interfaceStatsRes.isFailure) {
                throw (resResult.exceptionOrNull()
                    ?: activeResult.exceptionOrNull()
                    ?: interfaceStatsRes.exceptionOrNull()
                    ?: Exception("تعذر جلب البيانات الفورية من الراوتر عبر API"))
            }

            notifyDataRefreshed()
        }
    }

    private suspend fun fetchFastTelemetryRest(baseUrl: String, credential: String) {
        withContext(Dispatchers.IO) {
            val client = clientForUrl(baseUrl, isProbe = false)
            var anySuccess = false
            var lastError: Exception? = null

            coroutineScope {
                val resJob = async {
                    try {
                        val resReq = Request.Builder().url("$baseUrl/rest/system/resource").header("Authorization", credential).build()
                        client.newCall(resReq).execute().use { resResp ->
                            if (resResp.isSuccessful) {
                                val prevBoard = _resourceState.value.boardName
                                parseResource(resResp.body?.string() ?: "")
                                if (prevBoard.isNotBlank() && prevBoard.contains("(")) {
                                    _resourceState.value = _resourceState.value.copy(boardName = prevBoard)
                                }
                                anySuccess = true
                            }
                        }
                    } catch (e: Exception) {
                        lastError = e
                    }
                }

                val ifJob = async {
                    try {
                        val ifReq = Request.Builder()
                            .url("$baseUrl/rest/interface?.proplist=.id,name,type,mac-address,rx-byte,tx-byte,rx-packet,tx-packet,running,disabled,comment")
                            .header("Authorization", credential)
                            .build()
                        client.newCall(ifReq).execute().use { ifResp ->
                            if (ifResp.isSuccessful) {
                                anySuccess = true
                                val ifArr = JSONArray(ifResp.body?.string() ?: "[]")
                                val ifList = mutableListOf<com.example.data.model.InterfaceStats>()
                                for (i in 0 until ifArr.length()) {
                                    val o = ifArr.getJSONObject(i)
                                    ifList.add(
                                        com.example.data.model.InterfaceStats(
                                            id = o.optString(".id", "if$i"),
                                            name = o.optString("name", "ether${i + 1}"),
                                            type = o.optString("type", "ether"),
                                            macAddress = o.optString("mac-address", ""),
                                            rxBytes = o.optLong("rx-byte", 0L),
                                            txBytes = o.optLong("tx-byte", 0L),
                                            rxPackets = o.optLong("rx-packet", 0L),
                                            txPackets = o.optLong("tx-packet", 0L),
                                            isRunning = o.optBoolean("running", true),
                                            disabled = o.optBoolean("disabled", false),
                                            comment = o.optString("comment", "")
                                        )
                                    )
                                }
                                _interfaceStats.value = ifList
                                if (ifList.isNotEmpty()) {
                                    calculateAndUpdateLiveTrafficSpeeds(ifList)
                                }
                            }
                        }
                    } catch (e: Exception) {
                        lastError = e
                    }
                }

                val activeJob = async {
                    try {
                        val activeRequest = Request.Builder()
                            .url("$baseUrl/rest/ip/hotspot/active?.proplist=.id,user,address,mac-address,uptime,bytes-in,bytes-out,login-by,session-time-left,comment,server")
                            .header("Authorization", credential)
                            .build()
                        client.newCall(activeRequest).execute().use { resp ->
                            if (resp.isSuccessful) {
                                anySuccess = true
                                val activeArray = JSONArray(resp.body?.string() ?: "[]")
                                val macHost = cachedMacToHostName
                                val ipHost = cachedIpToHostName
                                val macIf = cachedMacToInterface
                                val macSrv = cachedMacToServer
                                val activeListResult = mutableListOf<HotspotActiveUser>()
                                for (i in 0 until activeArray.length()) {
                                    val obj = activeArray.getJSONObject(i)
                                    val mac = obj.optString("mac-address", "").uppercase()
                                    val ip = obj.optString("address", "")
                                    val rawComment = obj.optString("comment", "")
                                    val hostName = macHost[mac] ?: ipHost[ip] ?: rawComment
                                    val ifName = macIf[mac] ?: "السيرفر الرئيسي"
                                    val device = com.example.data.util.DeviceDetector.detectDevice(mac, hostName, obj.optString("user", ""))
                                    activeListResult.add(
                                        HotspotActiveUser(
                                            id = obj.optString(".id", "u$i"),
                                            user = obj.optString("user", "user$i"),
                                            address = ip,
                                            macAddress = mac,
                                            uptime = obj.optString("uptime", "0s"),
                                            bytesIn = obj.optLong("bytes-in", 0),
                                            bytesOut = obj.optLong("bytes-out", 0),
                                            loginBy = obj.optString("login-by", "http"),
                                            sessionTimeLeft = obj.optString("session-time-left", ""),
                                            comment = rawComment,
                                            hostName = hostName,
                                            nodeName = ifName,
                                            serverName = obj.optString("server", macSrv[mac] ?: "hotspot1"),
                                            deviceModel = "${device.brand} ${device.modelName}".trim()
                                        )
                                    )
                                }
                                _activeUsers.value = activeListResult
                            }
                        }
                    } catch (e: Exception) {
                        lastError = e
                    }
                }

                resJob.await()
                ifJob.await()
                activeJob.await()
            }

            if (!anySuccess) {
                throw (lastError ?: Exception("تعذر جلب البيانات الفورية من الراوتر عبر REST"))
            }

            notifyDataRefreshed()
        }
    }

    suspend fun refreshData(
        forceLiveRefresh: Boolean = false,
        forceHistorySync: Boolean = false
    ): Result<Unit> {
        val config = activeConfig ?: return Result.failure(Exception("لم يتم ضبط إعدادات الاتصال"))
        if (config.isDemoMode) {
            val current = _resourceState.value
            val newRx = (current.rxSpeedKbps + Random.nextDouble(-400.0, 500.0)).coerceAtLeast(400.0)
            val newTx = (current.txSpeedKbps + Random.nextDouble(-200.0, 300.0)).coerceAtLeast(200.0)
            _resourceState.value = current.copy(
                cpuLoad = (current.cpuLoad + Random.nextInt(-3, 4)).coerceIn(5, 75),
                rxSpeedKbps = newRx,
                txSpeedKbps = newTx
            )
            recordBandwidthPoint(newRx, newTx)
            _lastSyncError.value = null
            return Result.success(Unit)
        }

        return syncMutex.withLock {
            val currentConfig = activeConfig ?: return@withLock Result.failure(Exception("تم إيقاف الاتصال بالراوتر"))
            if (currentConfig.isDemoMode) return@withLock Result.success(Unit)
            if (forceHistorySync) {
                lastUmHistoryFetchMs = 0L
            }
            val nowMs = System.currentTimeMillis()
            val isFullSyncDue = forceLiveRefresh ||
                forceHistorySync ||
                lastFullSyncTimeMs == 0L ||
                (nowMs - lastFullSyncTimeMs) >= 60_000L

            try {
                if (isApiSocketMode) {
                    if (isFullSyncDue) {
                        fetchLiveRouterDataFromSocket()
                    } else {
                        fetchFastTelemetryFromSocket()
                    }
                    _lastSyncError.value = null
                    Result.success(Unit)
                } else {
                    withContext(Dispatchers.IO) {
                        val protocol = if (currentConfig.useHttps) "https" else "http"
                        val baseUrl = "$protocol://${currentConfig.ipAddress}:${currentConfig.port}"
                        val credential = Credentials.basic(currentConfig.username, currentConfig.password)
                        if (isFullSyncDue) {
                            try {
                                val resReq = Request.Builder().url("$baseUrl/rest/system/resource").header("Authorization", credential).build()
                                routerCall(resReq).execute().use { resResp ->
                                    if (resResp.isSuccessful) {
                                        parseResource(resResp.body?.string() ?: "")
                                    }
                                }
                            } catch (e: Exception) {
                                Log.w("MikrotikRepository", "REST resource pre-fetch failed: ${e.message}")
                            }
                            fetchLiveRouterData(baseUrl, credential)
                        } else {
                            fetchFastTelemetryRest(baseUrl, credential)
                        }
                        _lastSyncError.value = null
                        Result.success(Unit)
                    }
                }
            } catch (e: Exception) {
                val errMsg = "تعذر تحديث البيانات من الراوتر: ${e.localizedMessage ?: e.message}"
                Log.w("MikrotikRepository", errMsg)
                _lastSyncError.value = errMsg
                Result.failure(e)
            }
        }
    }

    suspend fun kickUser(user: HotspotActiveUser): Result<Boolean> {
        return withContext(Dispatchers.IO) {
            val config = activeConfig
            if (config != null && !config.isDemoMode) {
                if (isApiSocketMode) {
                    val socketRes = routerOsApiClient.kickUser(user.id)
                    if (socketRes.isSuccess) {
                        _activeUsers.value = _activeUsers.value.filter { it.id != user.id }
                        notifyDataRefreshed()
                    }
                    return@withContext socketRes
                }
                try {
                    val protocol = if (config.useHttps) "https" else "http"
                    val baseUrl = "$protocol://${config.ipAddress}:${config.port}"
                    val credential = Credentials.basic(config.username, config.password)
                    var lastCode = 0
                    val delRequest = Request.Builder()
                        .url("$baseUrl/rest/ip/hotspot/active/${encSeg(user.id)}")
                        .delete()
                        .header("Authorization", credential)
                        .build()
                    val hsKicked = routerCall(delRequest).execute().use { resp ->
                        lastCode = resp.code
                        resp.isSuccessful
                    }
                    if (hsKicked) {
                        _activeUsers.value = _activeUsers.value.filter { it.id != user.id }
                        notifyDataRefreshed()
                        return@withContext Result.success(true)
                    }

                    // Fallback: query active hotspot session by username or UserManager active session
                    var fallbackKicked = false
                    if (user.user.isNotBlank()) {
                        try {
                            val hsFind = Request.Builder()
                                .url("$baseUrl/rest/ip/hotspot/active?user=${encSeg(user.user)}")
                                .get()
                                .header("Authorization", credential)
                                .build()
                            routerCall(hsFind).execute().use { findResp ->
                                if (findResp.isSuccessful) {
                                    val arr = JSONArray(findResp.body?.string().orEmpty())
                                    for (i in 0 until arr.length()) {
                                        val actId = arr.getJSONObject(i).optString(".id")
                                        if (actId.isNotBlank()) {
                                            val rmReq = Request.Builder()
                                                .url("$baseUrl/rest/ip/hotspot/active/${encSeg(actId)}")
                                                .delete()
                                                .header("Authorization", credential)
                                                .build()
                                            if (routerCall(rmReq).execute().use { it.isSuccessful }) {
                                                fallbackKicked = true
                                            }
                                        }
                                    }
                                }
                            }
                        } catch (_: Exception) {}

                        if (!fallbackKicked) {
                            try {
                                val umReq = Request.Builder()
                                    .url("$baseUrl/rest/user-manager/session?user=${encSeg(user.user)}")
                                    .get()
                                    .header("Authorization", credential)
                                    .build()
                                routerCall(umReq).execute().use { umResp ->
                                    if (umResp.isSuccessful) {
                                        val arr = JSONArray(umResp.body?.string().orEmpty())
                                        for (i in 0 until arr.length()) {
                                            val item = arr.getJSONObject(i)
                                            val actId = item.optString(".id")
                                            val isUmActive = item.optString("active").equals("true", true) || item.optString("ended-at").isBlank()
                                            if (actId.isNotBlank() && isUmActive) {
                                                val rmReq = Request.Builder()
                                                    .url("$baseUrl/rest/user-manager/session/${encSeg(actId)}")
                                                    .delete()
                                                    .header("Authorization", credential)
                                                    .build()
                                                if (routerCall(rmReq).execute().use { it.isSuccessful }) {
                                                    fallbackKicked = true
                                                }
                                            }
                                        }
                                    }
                                }
                            } catch (_: Exception) {}
                        }
                    }

                    if (fallbackKicked) {
                        _activeUsers.value = _activeUsers.value.filter { it.id != user.id }
                        notifyDataRefreshed()
                        return@withContext Result.success(true)
                    }
                    return@withContext Result.failure(Exception("رفض الراوتر فصل المستخدم عبر REST (رمز الاستجابة: $lastCode)"))
                } catch (e: Exception) {
                    return@withContext Result.failure(e)
                }
            }
            _activeUsers.value = _activeUsers.value.filter { it.id != user.id }
            notifyDataRefreshed()
            Result.success(true)
        }
    }

    suspend fun deleteCard(cardId: String, cardName: String = ""): Result<Boolean> {
        return withContext(Dispatchers.IO) {
            val targetName = cardName.trim().ifBlank { _cards.value.find { it.id == cardId }?.name.orEmpty() }
            val config = activeConfig
            if (config != null && !config.isDemoMode) {
                if (isApiSocketMode) {
                    val socketRes = routerOsApiClient.deleteCard(cardId, targetName)
                    if (socketRes.isFailure) {
                        return@withContext socketRes
                    }
                    _cards.value = _cards.value.filter { it.id != cardId && (targetName.isBlank() || it.name != targetName) }
                    if (targetName.isNotBlank()) {
                        cardTimestampCache.remove(targetName)
                        try {
                            appDao?.deleteLocalCardByNameAndRouter(targetName, currentRouterIp())
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w("MikrotikRepo", "deleteLocalCard failed for $targetName: ${e.message}")
                        }
                    }
                    notifyDataRefreshed()
                    return@withContext socketRes
                }
                try {
                    val protocol = if (config.useHttps) "https" else "http"
                    val baseUrl = "$protocol://${config.ipAddress}:${config.port}"
                    val credential = Credentials.basic(config.username, config.password)

                    // 0. Disconnect active session if any via REST
                    if (targetName.isNotBlank()) {
                        try {
                            val actReq = Request.Builder().url("$baseUrl/rest/ip/hotspot/active?user=${encSeg(targetName)}").get().header("Authorization", credential).build()
                            routerCall(actReq).execute().use { actResp ->
                                if (actResp.isSuccessful) {
                                    val body = actResp.body?.string().orEmpty()
                                    val arr = org.json.JSONArray(body)
                                    for (i in 0 until arr.length()) {
                                        val actId = arr.getJSONObject(i).optString(".id")
                                        if (actId.isNotBlank()) {
                                            val delReq = Request.Builder().url("$baseUrl/rest/ip/hotspot/active/${encSeg(actId)}").delete().header("Authorization", credential).build()
                                            routerCall(delReq).execute().close()
                                        }
                                    }
                                }
                            }
                        } catch (_: Exception) {}
                        try {
                            val umSessReq = Request.Builder().url("$baseUrl/rest/user-manager/session?user=${encSeg(targetName)}").get().header("Authorization", credential).build()
                            routerCall(umSessReq).execute().use { sResp ->
                                if (sResp.isSuccessful) {
                                    val arr = org.json.JSONArray(sResp.body?.string().orEmpty())
                                    for (i in 0 until arr.length()) {
                                        val actId = arr.getJSONObject(i).optString(".id")
                                        if (actId.isNotBlank()) {
                                            val delReq = Request.Builder().url("$baseUrl/rest/user-manager/session/${encSeg(actId)}").delete().header("Authorization", credential).build()
                                            routerCall(delReq).execute().close()
                                        }
                                    }
                                }
                            }
                        } catch (_: Exception) {}
                    }

                    // 1. Try Hotspot removal
                    var hsCode = 0
                    val hsReq = Request.Builder().url("$baseUrl/rest/ip/hotspot/user/${encSeg(cardId)}").delete().header("Authorization", credential).build()
                    val hsDeleted = routerCall(hsReq).execute().use { hsResp ->
                        hsCode = hsResp.code
                        hsResp.isSuccessful
                    }
                    if (hsDeleted) {
                        _cards.value = _cards.value.filter { it.id != cardId && (targetName.isBlank() || it.name != targetName) }
                        if (targetName.isNotBlank()) {
                            cardTimestampCache.remove(targetName)
                            try {
                                appDao?.deleteLocalCardByNameAndRouter(targetName, currentRouterIp())
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w("MikrotikRepo", "deleteLocalCard failed for $targetName: ${e.message}")
                            }
                        }
                        notifyDataRefreshed()
                        return@withContext Result.success(true)
                    }

                    // 2. Try User Manager v7 removal
                    var um7Code = 0
                    if (targetName.isNotBlank()) {
                        val um7Req = Request.Builder().url("$baseUrl/rest/user-manager/user/${encSeg(targetName)}").delete().header("Authorization", credential).build()
                        val um7Deleted = routerCall(um7Req).execute().use { um7Resp ->
                            um7Code = um7Resp.code
                            um7Resp.isSuccessful
                        }
                        if (um7Deleted) {
                            _cards.value = _cards.value.filter { it.id != cardId && it.name != targetName }
                            cardTimestampCache.remove(targetName)
                            try {
                                appDao?.deleteLocalCardByNameAndRouter(targetName, currentRouterIp())
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w("MikrotikRepo", "deleteLocalCard failed for $targetName: ${e.message}")
                            }
                            notifyDataRefreshed()
                            return@withContext Result.success(true)
                        }
                    }

                    // 3. Try User Manager v6 removal
                    var um6Code = 0
                    if (targetName.isNotBlank()) {
                        val um6Req = Request.Builder().url("$baseUrl/rest/tool/user-manager/user/${encSeg(targetName)}").delete().header("Authorization", credential).build()
                        val um6Deleted = routerCall(um6Req).execute().use { um6Resp ->
                            um6Code = um6Resp.code
                            um6Resp.isSuccessful
                        }
                        if (um6Deleted) {
                            _cards.value = _cards.value.filter { it.id != cardId && it.name != targetName }
                            cardTimestampCache.remove(targetName)
                            try {
                                appDao?.deleteLocalCardByNameAndRouter(targetName, currentRouterIp())
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w("MikrotikRepo", "deleteLocalCard failed for $targetName: ${e.message}")
                            }
                            notifyDataRefreshed()
                            return@withContext Result.success(true)
                        }
                    }

                    // If all systems returned 404 (Not Found), the card is already deleted on the router
                    if (hsCode == 404 && (um7Code == 404 || um7Code == 0) && (um6Code == 404 || um6Code == 0)) {
                        _cards.value = _cards.value.filter { it.id != cardId && (targetName.isBlank() || it.name != targetName) }
                        if (targetName.isNotBlank()) {
                            cardTimestampCache.remove(targetName)
                            try {
                                appDao?.deleteLocalCardByNameAndRouter(targetName, currentRouterIp())
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w("MikrotikRepo", "deleteLocalCard failed for $targetName: ${e.message}")
                            }
                        }
                        notifyDataRefreshed()
                        return@withContext Result.success(true)
                    }

                    return@withContext Result.failure(Exception("تعذر حذف الكرت من الراوتر عبر واجهة REST (رمز الخطأ: $hsCode). تأكد من وجود الكرت وصلاحيات المستخدم."))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return@withContext Result.failure(e)
                }
            }
            if (targetName.isNotBlank()) {
                cardTimestampCache.remove(targetName)
                try {
                    appDao?.deleteLocalCardByNameAndRouter(targetName, currentRouterIp())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("MikrotikRepo", "deleteLocalCard failed in demo for $targetName: ${e.message}")
                }
            }
            _cards.value = _cards.value.filter { it.id != cardId && (targetName.isBlank() || it.name != targetName) }
            notifyDataRefreshed()
            Result.success(true)
        }
    }

    suspend fun reactivateCard(card: HotspotCard): Result<Boolean> {
        return withContext(Dispatchers.IO) {
            val config = activeConfig
            if (config != null && !config.isDemoMode) {
                if (isApiSocketMode) {
                    val socketRes = routerOsApiClient.reactivateCard(card)
                    if (socketRes.isFailure) {
                        return@withContext socketRes
                    }
                } else {
                    try {
                        val protocol = if (config.useHttps) "https" else "http"
                        val baseUrl = "$protocol://${config.ipAddress}:${config.port}"
                        val credential = Credentials.basic(config.username, config.password)

                        // 0. Disconnect active session first
                        if (card.name.isNotBlank()) {
                            try {
                                val actReq = Request.Builder().url("$baseUrl/rest/ip/hotspot/active?user=${encSeg(card.name)}").get().header("Authorization", credential).build()
                                routerCall(actReq).execute().use { actResp ->
                                    if (actResp.isSuccessful) {
                                        val arr = JSONArray(actResp.body?.string().orEmpty())
                                        for (i in 0 until arr.length()) {
                                            val actId = arr.getJSONObject(i).optString(".id")
                                            if (actId.isNotBlank()) {
                                                val delReq = Request.Builder().url("$baseUrl/rest/ip/hotspot/active/${encSeg(actId)}").delete().header("Authorization", credential).build()
                                                routerCall(delReq).execute().close()
                                            }
                                        }
                                    }
                                }
                            } catch (_: Exception) {}
                        }

                        // 1. Resolve Hotspot real .id
                        var realId = if (card.id.startsWith("*")) card.id else ""
                        if (realId.isBlank() && card.name.isNotBlank()) {
                            try {
                                val findReq = Request.Builder().url("$baseUrl/rest/ip/hotspot/user?name=${encSeg(card.name)}").get().header("Authorization", credential).build()
                                routerCall(findReq).execute().use { findResp ->
                                    if (findResp.isSuccessful) {
                                        val arr = JSONArray(findResp.body?.string().orEmpty())
                                        if (arr.length() > 0) {
                                            realId = arr.getJSONObject(0).optString(".id")
                                        }
                                    }
                                }
                            } catch (_: Exception) {}
                        }

                        if (realId.isNotBlank()) {
                            val resetBody = JSONObject().put("numbers", realId).toString().toRequestBody("application/json".toMediaType())
                            val resetReq = Request.Builder().url("$baseUrl/rest/ip/hotspot/user/reset-counters").post(resetBody).header("Authorization", credential).build()
                            routerCall(resetReq).execute().close()

                            val enableBody = JSONObject().put("disabled", "false").toString().toRequestBody("application/json".toMediaType())
                            val hsReq = Request.Builder().url("$baseUrl/rest/ip/hotspot/user/${encSeg(realId)}").patch(enableBody).header("Authorization", credential).build()
                            routerCall(hsReq).execute().use { hsResp ->
                                if (!hsResp.isSuccessful) {
                                    val err = hsResp.body?.string().orEmpty()
                                    return@withContext Result.failure(Exception("رفض الراوتر إعادة تفعيل الكرت في الهوتسبوت: $err"))
                                }
                            }
                        } else {
                            var umSuccess = false
                            try {
                                val umResetBody = JSONObject().put("numbers", card.name).toString().toRequestBody("application/json".toMediaType())
                                val umResetReq = Request.Builder().url("$baseUrl/rest/user-manager/user/reset-counters").post(umResetBody).header("Authorization", credential).build()
                                routerCall(umResetReq).execute().close()

                                val enableBody = JSONObject().put("disabled", "false").toString().toRequestBody("application/json".toMediaType())
                                val um7Req = Request.Builder().url("$baseUrl/rest/user-manager/user/${encSeg(card.name)}").patch(enableBody).header("Authorization", credential).build()
                                routerCall(um7Req).execute().use { um7Resp ->
                                    if (um7Resp.isSuccessful) umSuccess = true
                                }
                            } catch (_: Exception) {}

                            if (!umSuccess) {
                                val enableBody = JSONObject().put("disabled", "false").toString().toRequestBody("application/json".toMediaType())
                                val um6Req = Request.Builder().url("$baseUrl/rest/tool/user-manager/user/${encSeg(card.name)}").patch(enableBody).header("Authorization", credential).build()
                                routerCall(um6Req).execute().use { um6Resp ->
                                    if (!um6Resp.isSuccessful) {
                                        return@withContext Result.failure(Exception("رفض الراوتر إعادة تفعيل الكرت عبر واجهة REST"))
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        return@withContext Result.failure(e)
                    }
                }
            }
            // Update in local state
            _cards.value = _cards.value.map {
                if (it.id == card.id || it.name == card.name) {
                    it.copy(
                        bytesIn = 0L,
                        bytesOut = 0L,
                        uptime = "0s",
                        disabled = false
                    )
                } else it
            }
            val targetCard = _cards.value.firstOrNull { it.name == card.name || it.id == card.id }
            if (targetCard != null) {
                upsertLocalCardPreservingTimestamp(targetCard)
            }
            notifyDataRefreshed()
            Result.success(true)
        }
    }

    suspend fun updateCard(updatedCard: HotspotCard): Result<Boolean> {
        return withContext(Dispatchers.IO) {
            val config = activeConfig
            if (config != null && !config.isDemoMode) {
                if (isApiSocketMode) {
                    val socketRes = routerOsApiClient.updateCard(updatedCard)
                    if (socketRes.isFailure) {
                        return@withContext socketRes
                    }
                } else {
                    try {
                        val protocol = if (config.useHttps) "https" else "http"
                        val baseUrl = "$protocol://${config.ipAddress}:${config.port}"
                        val credential = Credentials.basic(config.username, config.password)

                        // Do NOT include "name" in PATCH body, RouterOS REST rejects PATCH if name is sent
                        val jsonBody = JSONObject().apply {
                            if (updatedCard.password.isNotBlank()) put("password", updatedCard.password)
                            if (updatedCard.profile.isNotBlank()) put("profile", updatedCard.profile)
                            put("comment", updatedCard.comment)
                            put("disabled", if (updatedCard.disabled) "true" else "false")
                            val validUptime = routerOsApiClient.formatRouterOsTime(updatedCard.limitUptime)
                            if (!validUptime.isNullOrBlank()) {
                                put("limit-uptime", validUptime)
                            }
                            if (updatedCard.limitBytesTotal > 0L) {
                                put("limit-bytes-total", updatedCard.limitBytesTotal.toString())
                            }
                        }
                        val jsonStr = jsonBody.toString().toRequestBody("application/json".toMediaType())

                        // 0. Disconnect active session first in REST mode
                        if (updatedCard.name.isNotBlank()) {
                            try {
                                val actReq = Request.Builder().url("$baseUrl/rest/ip/hotspot/active?user=${encSeg(updatedCard.name)}").get().header("Authorization", credential).build()
                                routerCall(actReq).execute().use { actResp ->
                                    if (actResp.isSuccessful) {
                                        val body = actResp.body?.string().orEmpty()
                                        val arr = org.json.JSONArray(body)
                                        for (i in 0 until arr.length()) {
                                            val actId = arr.getJSONObject(i).optString(".id")
                                            if (actId.isNotBlank()) {
                                                val delReq = Request.Builder().url("$baseUrl/rest/ip/hotspot/active/${encSeg(actId)}").delete().header("Authorization", credential).build()
                                                routerCall(delReq).execute().close()
                                            }
                                        }
                                    }
                                }
                            } catch (_: Exception) {}
                        }

                        // 1. Try Hotspot with resolved router .id
                        var hsTargetId = if (updatedCard.id.startsWith("*")) updatedCard.id else ""
                        if (hsTargetId.isBlank() && updatedCard.name.isNotBlank()) {
                            try {
                                val findReq = Request.Builder().url("$baseUrl/rest/ip/hotspot/user?name=${encSeg(updatedCard.name)}").get().header("Authorization", credential).build()
                                routerCall(findReq).execute().use { findResp ->
                                    if (findResp.isSuccessful) {
                                        val arr = org.json.JSONArray(findResp.body?.string().orEmpty())
                                        if (arr.length() > 0) {
                                            hsTargetId = arr.getJSONObject(0).optString(".id")
                                        }
                                    }
                                }
                            } catch (_: Exception) {}
                        }
                        val effectiveId = hsTargetId.ifBlank { updatedCard.id.ifBlank { updatedCard.name } }
                        val hsReq = Request.Builder().url("$baseUrl/rest/ip/hotspot/user/${encSeg(effectiveId)}").patch(jsonStr).header("Authorization", credential).build()
                        val hsOk = routerCall(hsReq).execute().use { it.isSuccessful }

                        if (!hsOk) {
                            // 2. Try User Manager v7
                            val um7Body = JSONObject().apply {
                                if (updatedCard.password.isNotBlank()) put("password", updatedCard.password)
                                put("comment", updatedCard.comment)
                                put("disabled", if (updatedCard.disabled) "true" else "false")
                            }.toString().toRequestBody("application/json".toMediaType())
                            val um7Req = Request.Builder().url("$baseUrl/rest/user-manager/user/${encSeg(updatedCard.name)}").patch(um7Body).header("Authorization", credential).build()
                            val um7Ok = routerCall(um7Req).execute().use { it.isSuccessful }

                            if (!um7Ok) {
                                // 3. Try User Manager v6
                                val um6Req = Request.Builder().url("$baseUrl/rest/tool/user-manager/user/${encSeg(updatedCard.name)}").patch(jsonStr).header("Authorization", credential).build()
                                val um6Ok = routerCall(um6Req).execute().use { it.isSuccessful }
                                if (!um6Ok) {
                                    return@withContext Result.failure(Exception("رفض راوتر ميكروتك تعديل الكرت عبر واجهة REST. تحقق من صحة الحقول وصلاحيات الحساب."))
                                }
                            }
                        }
                    } catch (e: Exception) {
                        return@withContext Result.failure(e)
                    }
                }
            }
            _cards.value = _cards.value.map {
                if (it.id == updatedCard.id || it.name == updatedCard.name) updatedCard else it
            }
            upsertLocalCardPreservingTimestamp(updatedCard)
            notifyDataRefreshed()
            Result.success(true)
        }
    }

    suspend fun toggleCardDisabled(cardId: String, currentDisabled: Boolean, cardName: String = ""): Result<Boolean> {
        return setCardDisabledState(cardId, targetDisabled = !currentDisabled, cardName = cardName)
    }

    private fun patchCardDisabledViaRest(
        baseUrl: String,
        credential: String,
        targetDisabled: Boolean,
        cardId: String,
        targetName: String
    ): Result<Boolean> {
        val jsonBody = JSONObject().put("disabled", if (targetDisabled) "true" else "false").toString()
        val hsReq = Request.Builder()
            .url("$baseUrl/rest/ip/hotspot/user/${encSeg(cardId)}")
            .patch(jsonBody.toRequestBody("application/json".toMediaType()))
            .header("Authorization", credential)
            .build()
        var lastCode = 0
        var lastBody = ""
        var toggledOk = routerCall(hsReq).execute().use { resp ->
            lastCode = resp.code
            if (!resp.isSuccessful) lastBody = resp.body?.string().orEmpty()
            resp.isSuccessful
        }
        if (!toggledOk && targetName.isNotBlank()) {
            val um7Req = Request.Builder()
                .url("$baseUrl/rest/user-manager/user/${encSeg(targetName)}")
                .patch(jsonBody.toRequestBody("application/json".toMediaType()))
                .header("Authorization", credential)
                .build()
            toggledOk = routerCall(um7Req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    lastCode = resp.code
                    lastBody = resp.body?.string().orEmpty()
                }
                resp.isSuccessful
            }
        }
        if (!toggledOk && targetName.isNotBlank()) {
            val um6Req = Request.Builder()
                .url("$baseUrl/rest/tool/user-manager/user/${encSeg(targetName)}")
                .patch(jsonBody.toRequestBody("application/json".toMediaType()))
                .header("Authorization", credential)
                .build()
            toggledOk = routerCall(um6Req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    lastCode = resp.code
                    lastBody = resp.body?.string().orEmpty()
                }
                resp.isSuccessful
            }
        }
        return if (toggledOk) {
            Result.success(true)
        } else {
            val errDetail = if (lastBody.isNotBlank()) "$lastCode - $lastBody" else "$lastCode"
            Result.failure(Exception("رفض الراوتر تغيير حالة الكرت عبر واجهة REST ($errDetail)"))
        }
    }

    suspend fun setCardDisabledState(cardId: String, targetDisabled: Boolean, cardName: String = ""): Result<Boolean> {
        return withContext(Dispatchers.IO) {
            val newStatus = targetDisabled
            val targetName = cardName.ifBlank { _cards.value.find { it.id == cardId }?.name.orEmpty() }
            val config = activeConfig
            if (config != null && !config.isDemoMode) {
                if (isApiSocketMode) {
                    val socketRes = routerOsApiClient.setCardDisabled(cardId, newStatus, targetName)
                    if (socketRes.isFailure) {
                        return@withContext socketRes
                    }
                    _cards.value = _cards.value.map {
                        if (it.id == cardId || (targetName.isNotBlank() && it.name == targetName)) it.copy(disabled = newStatus) else it
                    }
                    val updated = _cards.value.firstOrNull { it.id == cardId || (targetName.isNotBlank() && it.name == targetName) }
                    if (updated != null) {
                        upsertLocalCardPreservingTimestamp(updated)
                    }
                    notifyDataRefreshed()
                    return@withContext socketRes
                }
                try {
                    val protocol = if (config.useHttps) "https" else "http"
                    val baseUrl = "$protocol://${config.ipAddress}:${config.port}"
                    val credential = Credentials.basic(config.username, config.password)
                    val restRes = patchCardDisabledViaRest(baseUrl, credential, newStatus, cardId, targetName)
                    if (restRes.isSuccess) {
                        _cards.value = _cards.value.map {
                            if (it.id == cardId || (targetName.isNotBlank() && it.name == targetName)) it.copy(disabled = newStatus) else it
                        }
                        val updated = _cards.value.firstOrNull { it.id == cardId || (targetName.isNotBlank() && it.name == targetName) }
                        if (updated != null) {
                            upsertLocalCardPreservingTimestamp(updated)
                        }
                        notifyDataRefreshed()
                    }
                    return@withContext restRes
                } catch (e: Exception) {
                    return@withContext Result.failure(e)
                }
            }
            _cards.value = _cards.value.map {
                if (it.id == cardId || (targetName.isNotBlank() && it.name == targetName)) it.copy(disabled = newStatus) else it
            }
            val updated = _cards.value.firstOrNull { it.id == cardId || (targetName.isNotBlank() && it.name == targetName) }
            if (updated != null) {
                upsertLocalCardPreservingTimestamp(updated)
            }
            notifyDataRefreshed()
            Result.success(true)
        }
    }

    suspend fun batchActivateCards(
        cardsToActivate: List<HotspotCard>,
        onProgress: (completed: Int, total: Int, currentCardName: String) -> Unit = { _, _, _ -> }
    ): StockActivationResult {
        return withContext(Dispatchers.IO) {
            if (cardsToActivate.isEmpty()) {
                return@withContext StockActivationResult(0, emptyList())
            }
            val alreadyActive = cardsToActivate.filter { !it.disabled }
            val pending = cardsToActivate.filter { it.disabled }
            if (pending.isEmpty()) {
                val maxSerial = cardsToActivate.mapNotNull { VoucherSerialEngine.extractCardSerial(it) }.maxOrNull()
                return@withContext StockActivationResult(
                    totalRequested = cardsToActivate.size,
                    activatedCards = emptyList(),
                    alreadyActiveCards = alreadyActive,
                    highestActivatedSerial = maxSerial
                )
            }

            val activated = java.util.Collections.synchronizedList(mutableListOf<HotspotCard>())
            val failed = java.util.Collections.synchronizedList(mutableListOf<HotspotCard>())
            val errors = java.util.Collections.synchronizedList(mutableListOf<String>())
            val config = activeConfig
            val total = pending.size

            if (config == null || config.isDemoMode) {
                pending.forEachIndexed { idx, card ->
                    activated.add(card.copy(disabled = false))
                    onProgress(idx + 1, total, card.name)
                }
            } else if (isApiSocketMode) {
                pending.forEachIndexed { idx, card ->
                    val res = routerOsApiClient.setCardDisabled(card.id, targetDisabled = false, cardName = card.name)
                    if (res.isSuccess) {
                        activated.add(card.copy(disabled = false))
                    } else {
                        failed.add(card)
                        errors.add("${card.name}: ${res.exceptionOrNull()?.message ?: "تعذر التفعيل"}")
                    }
                    onProgress(idx + 1, total, card.name)
                }
            } else {
                val completedCounter = java.util.concurrent.atomic.AtomicInteger(0)
                val protocol = if (config.useHttps) "https" else "http"
                val baseUrl = "$protocol://${config.ipAddress}:${config.port}"
                val credential = Credentials.basic(config.username, config.password)

                pending.chunked(4).forEach { chunk ->
                    coroutineScope {
                        chunk.map { card ->
                            async(Dispatchers.IO) {
                                val res = try {
                                    patchCardDisabledViaRest(baseUrl, credential, false, card.id, card.name)
                                } catch (e: Exception) {
                                    Result.failure(e)
                                }
                                if (res.isSuccess) {
                                    activated.add(card.copy(disabled = false))
                                } else {
                                    failed.add(card)
                                    errors.add("${card.name}: ${res.exceptionOrNull()?.message ?: "تعذر التفعيل"}")
                                }
                                val done = completedCounter.incrementAndGet()
                                onProgress(done, total, card.name)
                            }
                        }.awaitAll()
                    }
                }
            }

            if (activated.isNotEmpty()) {
                val activatedByName = activated.associateBy { it.name }
                val activatedById = activated.associateBy { it.id }
                _cards.value = _cards.value.map { existing ->
                    activatedById[existing.id] ?: activatedByName[existing.name] ?: existing
                }
                val toUpsert = _cards.value.filter { activatedById.containsKey(it.id) || activatedByName.containsKey(it.name) }
                toUpsert.forEach { upsertLocalCardPreservingTimestamp(it) }
                notifyDataRefreshed()
            }

            val maxSerial = (activated + alreadyActive)
                .mapNotNull { VoucherSerialEngine.extractCardSerial(it) }
                .maxOrNull()

            StockActivationResult(
                totalRequested = cardsToActivate.size,
                activatedCards = activated.toList(),
                alreadyActiveCards = alreadyActive,
                failedCards = failed.toList(),
                errorMessages = errors.toList(),
                highestActivatedSerial = maxSerial
            )
        }
    }

    suspend fun verifyUserConnectionAndProfile(profileName: String): Result<Boolean> {
        return withContext(Dispatchers.IO) {
            val config = activeConfig ?: return@withContext Result.failure(Exception("لم يتم ضبط إعدادات الاتصال بالراوتر"))
            if (config.isDemoMode) return@withContext Result.success(true)

            val isConnected = if (isApiSocketMode) {
                routerOsApiClient.ensureConnected()
            } else {
                try {
                    val protocol = if (config.useHttps) "https" else "http"
                    val baseUrl = "$protocol://${config.ipAddress}:${config.port}"
                    val credential = Credentials.basic(config.username, config.password)
                    val req = Request.Builder().url("$baseUrl/rest/system/resource").header("Authorization", credential).build()
                    routerCall(req).execute().use { it.isSuccessful }
                } catch (_: Exception) {
                    false
                }
            }

            if (!isConnected) {
                return@withContext Result.failure(Exception("فشل الاتصال بـ User Manager وراوتر ميكروتك (فحص الاتصال Ping/Connection فشل). تأكد من سلامة الشبكة وحالة الراوتر."))
            }

            refreshProfilesFromRouter()

            val cleanName = profileName.trim()
            if (cleanName.isBlank() || cleanName.equals("default", ignoreCase = true)) {
                return@withContext Result.success(true)
            }

            val found = _profiles.value.any { it.name.trim().equals(cleanName, ignoreCase = true) }
            if (!found) {
                val umProfileExists = try {
                    if (isApiSocketMode) {
                        _profiles.value.any { it.name.trim().equals(cleanName, ignoreCase = true) }
                    } else {
                        val protocol = if (config.useHttps) "https" else "http"
                        val baseUrl = "$protocol://${config.ipAddress}:${config.port}"
                        val credential = Credentials.basic(config.username, config.password)
                        val r7 = Request.Builder().url("$baseUrl/rest/user-manager/profile/${encSeg(cleanName)}").header("Authorization", credential).build()
                        val exists7 = routerCall(r7).execute().use { it.isSuccessful }
                        if (exists7) {
                            true
                        } else {
                            val r6 = Request.Builder().url("$baseUrl/rest/tool/user-manager/profile/${encSeg(cleanName)}").header("Authorization", credential).build()
                            routerCall(r6).execute().use { it.isSuccessful }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("MikrotikRepo", "verifyUserConnectionAndProfile UM check failed: ${e.message}")
                    false
                }
                if (!umProfileExists) {
                    return@withContext Result.failure(Exception("الباقة المحددة ($cleanName) غير موجودة حالياً في نظام Hotspot أو User Manager في الراوتر. يرجى تحديث البيانات أو اختيار باقة أخرى."))
                }
            }
            Result.success(true)
        }
    }


    suspend fun generateBatch(config: BatchGenerationConfig, dao: com.example.data.local.AppDao): Result<BatchCardGenerationResult> {
        return withContext(Dispatchers.Default) {
            val preCheck = verifyUserConnectionAndProfile(config.profile)
            if (preCheck.isFailure) {
                return@withContext Result.failure(preCheck.exceptionOrNull() ?: Exception("فشل فحص الاتصال وصلاحية الباقة في User Manager"))
            }
            // 1. Validation & Auto-provision: Verify profile against router profiles (case-insensitive & trimmed)
            val cleanProfileName = config.profile.trim()
            var existingProfiles = _profiles.value
            var targetProfile = existingProfiles.firstOrNull { 
                it.name.trim().equals(cleanProfileName, ignoreCase = true) && 
                (config.profileSource.isBlank() || it.source == config.profileSource)
            } ?: existingProfiles.firstOrNull { it.name.trim().equals(cleanProfileName, ignoreCase = true) }
            val routerConfig = activeConfig

            if (routerConfig != null && !routerConfig.isDemoMode && cleanProfileName.isNotBlank() && !cleanProfileName.equals("default", ignoreCase = true)) {
                if (targetProfile == null) {
                    // Stale cache guard: query fresh profiles from router before failing
                    refreshProfilesFromRouter()
                    existingProfiles = _profiles.value
                    targetProfile = existingProfiles.firstOrNull { 
                        it.name.trim().equals(cleanProfileName, ignoreCase = true) && 
                        (config.profileSource.isBlank() || it.source == config.profileSource)
                    } ?: existingProfiles.firstOrNull { it.name.trim().equals(cleanProfileName, ignoreCase = true) }
                    
                    if (targetProfile == null) {
                        return@withContext Result.failure(Exception("الباقة المحددة ($cleanProfileName) غير موجودة في الراوتر. يرجى اختيار باقة صحيحة من القائمة."))
                    }
                }
            }

            val generatedCards = mutableListOf<HotspotCard>()
            val existingCodes = _cards.value.map { it.name }.toMutableSet()
            val random = SecureRandom()

            val charPool = when (config.characterSet) {
                CodeCharType.NUMBERS_ONLY -> "1234567890"
                CodeCharType.LETTERS_AND_NUMBERS -> "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
                CodeCharType.LETTERS_ONLY -> "ABCDEFGHJKLMNPQRSTUVWXYZ"
            }

            val batchTimestamp = System.currentTimeMillis()
            var attempts = 0
            while (generatedCards.size < config.count && attempts < config.count * 10) {
                attempts++
                val codeBuilder = StringBuilder(config.prefix)
                for (i in 0 until config.codeLength) {
                    val index = random.nextInt(charPool.length)
                    codeBuilder.append(charPool[index])
                }
                val code = codeBuilder.toString()
                if (!existingCodes.contains(code)) {
                    existingCodes.add(code)
                    val password = if (config.isSingleCode) "" else {
                        val passBuilder = StringBuilder()
                        for (i in 0 until 4) {
                            passBuilder.append(random.nextInt(10))
                        }
                        passBuilder.toString()
                    }

                    val limitBytes = if (config.dataLimitMB > 0) config.dataLimitMB * 1024 * 1024L else 0L
                    val baseComment = config.batchComment.ifBlank { "دفعة كروت" }
                    val finalComment = if (config.includeSerialInComment) {
                        val seqVal = (config.serialStartNumber.coerceAtLeast(1L)) + generatedCards.size
                        VoucherSerialEngine.appendSerialToComment(baseComment, seqVal)
                    } else {
                        baseComment
                    }

                    val card = HotspotCard(
                        id = "gen_${batchTimestamp}_${generatedCards.size}",
                        name = code,
                        password = password,
                        profile = cleanProfileName,
                        uptime = "0s",
                        bytesIn = 0,
                        bytesOut = 0,
                        limitUptime = config.timeLimit,
                        limitBytesTotal = limitBytes,
                        comment = finalComment,
                        disabled = config.startDisabled,
                        price = config.price,
                        cardType = config.targetSystem
                    )
                    generatedCards.add(card)
                }
            }

            // 2. Real Router Verification & Synchronization
            if (routerConfig != null && !routerConfig.isDemoMode) {
                val addedCards = mutableListOf<HotspotCard>()
                val failedCards = mutableListOf<HotspotCard>()
                val failureReasons = mutableListOf<String>()

                withContext(Dispatchers.IO) {
                    if (isApiSocketMode) {
                        for (card in generatedCards) {
                            val res = routerOsApiClient.addCard(
                                card,
                                preferredSystem = config.targetSystem,
                                profileSource = config.profileSource.ifBlank { targetProfile?.source.orEmpty() }
                            )
                            if (res.isSuccess) {
                                addedCards.add(card)
                            } else {
                                val err = res.exceptionOrNull()?.message ?: "خطأ غير معروف"
                                failedCards.add(card)
                                failureReasons.add("الكرت ${card.name}: $err")
                            }
                        }
                    } else {
                        val protocol = if (routerConfig.useHttps) "https" else "http"
                        val baseUrl = "$protocol://${routerConfig.ipAddress}:${routerConfig.port}"
                        val credential = Credentials.basic(routerConfig.username, routerConfig.password)

                        val isUmProfile = config.targetSystem == "usermanager" ||
                            targetProfile?.source?.startsWith("usermanager") == true ||
                            config.profileSource.startsWith("usermanager")

                        if (isUmProfile) {
                            for (card in generatedCards) {
                                try {
                                    // Step 1: Create user in UM
                                    val umUserJson = JSONObject().apply {
                                        put("name", card.name)
                                        put("password", card.password)
                                        put("comment", card.comment)
                                        put("disabled", if (card.disabled) "true" else "false")
                                    }.toString()
                                    val umReq = Request.Builder()
                                        .url("$baseUrl/rest/user-manager/user")
                                        .post(umUserJson.toRequestBody("application/json".toMediaType()))
                                        .header("Authorization", credential)
                                        .build()
                                    var umCode = 0
                                    var umErrBody = ""
                                    var umCreated = routerCall(umReq).execute().use { r ->
                                        umCode = r.code
                                        if (!r.isSuccessful) umErrBody = r.body?.string().orEmpty()
                                        r.isSuccessful
                                    }

                                    // Fallback to UM v6 if UM v7 failed
                                    if (!umCreated) {
                                        val um6UserJson = JSONObject().apply {
                                            put("username", card.name.trim())
                                            put("customer", targetProfile?.comment?.takeIf { it.isNotBlank() } ?: "admin")
                                            if (card.password.isNotBlank()) put("password", card.password.trim())
                                            if (card.comment.isNotBlank()) put("comment", card.comment)
                                            put("disabled", if (card.disabled) "true" else "false")
                                        }.toString()
                                        val um6Req = Request.Builder()
                                            .url("$baseUrl/rest/tool/user-manager/user")
                                            .post(um6UserJson.toRequestBody("application/json".toMediaType()))
                                            .header("Authorization", credential)
                                            .build()
                                        umCreated = routerCall(um6Req).execute().use { r ->
                                            if (r.isSuccessful) {
                                                umCode = r.code
                                                true
                                            } else {
                                                umCode = r.code
                                                umErrBody = r.body?.string().orEmpty()
                                                false
                                            }
                                        }
                                    }

                                    if (!umCreated) {
                                        failedCards.add(card)
                                        failureReasons.add("فشل إنشاء كرت يوزرمانجر ${card.name}: $umCode - $umErrBody")
                                        continue
                                    }

                                    // Step 2: Assign profile to UM user
                                    var bindingSuccessful = false
                                    var bindError = ""
                                    if (cleanProfileName.isNotBlank()) {
                                        val umProfJson = JSONObject().apply {
                                            put("user", card.name)
                                            put("profile", cleanProfileName)
                                        }.toString()

                                        val assignReq = Request.Builder()
                                            .url("$baseUrl/rest/user-manager/user-profile")
                                            .post(umProfJson.toRequestBody("application/json".toMediaType()))
                                            .header("Authorization", credential)
                                            .build()
                                        bindingSuccessful = routerCall(assignReq).execute().use { r ->
                                            if (!r.isSuccessful) bindError = r.body?.string().orEmpty()
                                            r.isSuccessful
                                        }

                                        if (!bindingSuccessful) {
                                            val assign6Req = Request.Builder()
                                                .url("$baseUrl/rest/tool/user-manager/user-profile")
                                                .post(umProfJson.toRequestBody("application/json".toMediaType()))
                                                .header("Authorization", credential)
                                                .build()
                                            bindingSuccessful = routerCall(assign6Req).execute().use { r ->
                                                if (!r.isSuccessful) bindError = r.body?.string().orEmpty()
                                                r.isSuccessful
                                            }
                                        }
                                    } else {
                                        bindingSuccessful = true
                                    }

                                    if (!bindingSuccessful) {
                                        // Transactional Rollback: Delete user to prevent orphaned unlinked card
                                        try {
                                            val delReq = Request.Builder()
                                                .url("$baseUrl/rest/user-manager/user/${encSeg(card.name)}")
                                                .delete()
                                                .header("Authorization", credential)
                                                .build()
                                            val delOk = routerCall(delReq).execute().use { it.isSuccessful }
                                            if (!delOk) {
                                                val del6Req = Request.Builder()
                                                    .url("$baseUrl/rest/tool/user-manager/user/${encSeg(card.name)}")
                                                    .delete()
                                                    .header("Authorization", credential)
                                                    .build()
                                                routerCall(del6Req).execute().close()
                                            }
                                        } catch (_: Exception) {}

                                        failedCards.add(card)
                                        failureReasons.add("فشل ربط باقة اليوزرمانجر بالكرت ${card.name}: $bindError (تم التراجع عن إنشاء الكرت)")
                                        continue
                                    }

                                    addedCards.add(card)
                                } catch (e: Exception) {
                                    failedCards.add(card)
                                    failureReasons.add("خطأ في الاتصال بالراوتر للكرت ${card.name}: ${e.message}")
                                }
                            }
                        } else {
                            // Hotspot system
                            if (cleanProfileName.isNotBlank() && !cleanProfileName.equals("default", ignoreCase = true)) {
                                try {
                                    val pCheck = Request.Builder().url("$baseUrl/rest/ip/hotspot/user/profile/${encSeg(cleanProfileName)}").header("Authorization", credential).build()
                                    val profExists = routerCall(pCheck).execute().use { it.isSuccessful }
                                    if (!profExists) {
                                        val createP = JSONObject().apply {
                                            put("name", cleanProfileName)
                                            put("shared-users", "1")
                                        }.toString()
                                        val createReq = Request.Builder()
                                            .url("$baseUrl/rest/ip/hotspot/user/profile")
                                            .post(createP.toRequestBody("application/json".toMediaType()))
                                            .header("Authorization", credential)
                                            .build()
                                        routerCall(createReq).execute().close()
                                    }
                                } catch (_: Exception) {}
                            }

                            for (card in generatedCards) {
                                try {
                                    val jsonBody = JSONObject().apply {
                                        put("name", card.name.trim())
                                        if (card.password.isNotBlank()) put("password", card.password.trim())
                                        if (cleanProfileName.isNotBlank()) put("profile", cleanProfileName)
                                        put("disabled", if (card.disabled) "true" else "false")
                                        put("server", "all")
                                        val validUptime = routerOsApiClient.formatRouterOsTime(card.limitUptime)
                                        if (!validUptime.isNullOrBlank()) put("limit-uptime", validUptime)
                                        if (card.limitBytesTotal > 0) put("limit-bytes-total", card.limitBytesTotal.toString())
                                        if (card.comment.isNotBlank()) put("comment", card.comment)
                                    }.toString()

                                    val postReq = Request.Builder()
                                        .url("$baseUrl/rest/ip/hotspot/user")
                                        .post(jsonBody.toRequestBody("application/json".toMediaType()))
                                        .header("Authorization", credential)
                                        .build()
                                    routerCall(postReq).execute().use { resp ->
                                        if (resp.isSuccessful) {
                                            addedCards.add(card)
                                        } else {
                                            val errBody = resp.body?.string().orEmpty()
                                            failedCards.add(card)
                                            failureReasons.add("فشل إضافة الكرت ${card.name}: ${resp.code} - $errBody")
                                            dao.insertSystemEventLog(
                                                SystemEventLogEntity(
                                                    actionType = "توليد كروت",
                                                    targetType = "كرت",
                                                    targetName = card.name,
                                                    description = "فشل إضافة الكرت للراوتر (${resp.code})",
                                                    status = "FAILED",
                                                    details = "البيانات المرسلة: $jsonBody | الاستجابة: $errBody"
                                                )
                                            )
                                        }
                                    }
                                } catch (e: Exception) {
                                    failedCards.add(card)
                                    failureReasons.add(e.message ?: "فشل الاتصال بالراوتر")
                                }
                            }
                        }
                    }

                    if (addedCards.isNotEmpty()) {
                        addedCards.forEachIndexed { i, c -> cardTimestampCache[c.name] = batchTimestamp - i }
                        val preMerged = (addedCards + _cards.value).distinctBy { it.name }
                        _cards.value = sortCardsByNewestFirst(preMerged)
                    }

                    // Re-sync all cards (both Hotspot & User-Manager) directly from router
                    refreshCardsFromRouter()
                }

                val batchResult = BatchCardGenerationResult(
                    totalRequested = config.count,
                    successfulCards = addedCards,
                    failedCards = failedCards,
                    failureReasons = failureReasons
                )

                if (addedCards.isEmpty()) {
                    val primaryErr = failureReasons.firstOrNull() ?: "فشل الاتصال بالراوتر أو رفض السيرفر للإضافة"
                    return@withContext Result.failure(
                        Exception("فشل إضافة الكروت في راوتر ميكروتك: $primaryErr. تأكد من صحة بيانات الاتصال والباقة.")
                    )
                }

                addedCards.forEachIndexed { i, c -> cardTimestampCache[c.name] = batchTimestamp - i }
                val currentList = _cards.value.toMutableList()
                currentList.addAll(0, addedCards)
                val sorted = sortCardsByNewestFirst(currentList.distinctBy { it.name })
                _cards.value = sorted
                syncCardsToRoom(sorted)
                notifyDataRefreshed()
                return@withContext Result.success(batchResult)
            }

            // Demo Mode: Add generated cards locally
            generatedCards.forEachIndexed { i, c -> cardTimestampCache[c.name] = batchTimestamp - i }
            val currentList = _cards.value.toMutableList()
            currentList.addAll(0, generatedCards)
            val sorted = sortCardsByNewestFirst(currentList.distinctBy { it.name })
            _cards.value = sorted
            syncCardsToRoom(sorted)
            notifyDataRefreshed()

            val batchResult = BatchCardGenerationResult(
                totalRequested = config.count,
                successfulCards = generatedCards,
                failedCards = emptyList(),
                failureReasons = emptyList()
            )
            Result.success(batchResult)
        }
    }

    suspend fun addSingleCard(card: HotspotCard): Result<Boolean> {
        return withContext(Dispatchers.IO) {
            val preCheck = verifyUserConnectionAndProfile(card.profile)
            if (preCheck.isFailure) {
                return@withContext Result.failure(preCheck.exceptionOrNull() ?: Exception("فشل فحص الاتصال وصلاحية الباقة في User Manager"))
            }
            val cleanProfileName = card.profile.trim()
            var existingProfiles = _profiles.value
            var targetProfile = existingProfiles.firstOrNull { it.name.trim().equals(cleanProfileName, ignoreCase = true) }

            val routerConfig = activeConfig
            if (routerConfig != null && !routerConfig.isDemoMode && cleanProfileName.isNotBlank() && !cleanProfileName.equals("default", ignoreCase = true)) {
                if (targetProfile == null) {
                    refreshProfilesFromRouter()
                    existingProfiles = _profiles.value
                    targetProfile = existingProfiles.firstOrNull { it.name.trim().equals(cleanProfileName, ignoreCase = true) }
                    if (targetProfile == null) {
                        return@withContext Result.failure(Exception("الباقة المحددة (${cleanProfileName}) غير متوفرة في الراوتر."))
                    }
                }
            }

            val sanitizedCard = card.copy(profile = cleanProfileName)
            val isUmProfile = targetProfile?.isUserManager == true ||
                targetProfile?.source?.startsWith("usermanager") == true ||
                sanitizedCard.isUserManagerCard

            val isHsProfile = targetProfile?.isHotspot == true ||
                targetProfile?.source == "hotspot" ||
                sanitizedCard.isHotspotCard

            val targetSystem = when {
                isUmProfile -> "usermanager"
                isHsProfile -> "hotspot"
                _profiles.value.any { it.isUserManager } && _profiles.value.none { it.isHotspot } -> "usermanager"
                _profiles.value.any { it.isHotspot } && _profiles.value.none { it.isUserManager } -> "hotspot"
                else -> "usermanager"
            }

            if (routerConfig != null && !routerConfig.isDemoMode) {
                if (isApiSocketMode) {
                    val socketRes = routerOsApiClient.addCard(
                        sanitizedCard,
                        preferredSystem = targetSystem,
                        profileSource = targetProfile?.source.orEmpty()
                    )
                    if (!socketRes.isSuccess) {
                        return@withContext socketRes
                    }
                } else {
                    try {
                        val protocol = if (routerConfig.useHttps) "https" else "http"
                        val baseUrl = "$protocol://${routerConfig.ipAddress}:${routerConfig.port}"
                        val credential = Credentials.basic(routerConfig.username, routerConfig.password)

                        val isUmTarget = targetSystem == "usermanager" || targetProfile?.source?.startsWith("usermanager") == true

                        if (isUmTarget) {
                            val umUserJson = JSONObject().apply {
                                put("name", sanitizedCard.name.trim())
                                if (sanitizedCard.password.isNotBlank()) put("password", sanitizedCard.password.trim())
                                if (sanitizedCard.comment.isNotBlank()) put("comment", sanitizedCard.comment)
                                put("disabled", "false")
                            }.toString()
                            val umReq = Request.Builder()
                                .url("$baseUrl/rest/user-manager/user")
                                .post(umUserJson.toRequestBody("application/json".toMediaType()))
                                .header("Authorization", credential)
                                .build()
                            var umCode = 0
                            var umErrBody = ""
                            var umCreated = routerCall(umReq).execute().use { r ->
                                umCode = r.code
                                if (!r.isSuccessful) umErrBody = r.body?.string().orEmpty()
                                r.isSuccessful
                            }

                            if (!umCreated) {
                                val um6UserJson = JSONObject().apply {
                                    put("username", sanitizedCard.name.trim())
                                    put("customer", targetProfile?.comment?.takeIf { it.isNotBlank() } ?: "admin")
                                    if (sanitizedCard.password.isNotBlank()) put("password", sanitizedCard.password.trim())
                                    if (sanitizedCard.comment.isNotBlank()) put("comment", sanitizedCard.comment)
                                    put("disabled", "false")
                                }.toString()
                                val um6Req = Request.Builder()
                                    .url("$baseUrl/rest/tool/user-manager/user")
                                    .post(um6UserJson.toRequestBody("application/json".toMediaType()))
                                    .header("Authorization", credential)
                                    .build()
                                umCreated = routerCall(um6Req).execute().use { r ->
                                    if (r.isSuccessful) {
                                        umCode = r.code
                                        true
                                    } else {
                                        umCode = r.code
                                        umErrBody = r.body?.string().orEmpty()
                                        false
                                    }
                                }
                            }

                            if (!umCreated) {
                                return@withContext Result.failure(Exception("رفض راوتر ميكروتك إنشاء مستخدم يوزرمانجر: $umCode - $umErrBody"))
                            }

                            // Step 2: Assign Profile in UM
                            var bindingSuccessful = false
                            var bindError = ""
                            if (cleanProfileName.isNotBlank()) {
                                val umProfJson = JSONObject().apply {
                                    put("user", sanitizedCard.name.trim())
                                    put("profile", cleanProfileName)
                                }.toString()

                                val assignReq = Request.Builder()
                                    .url("$baseUrl/rest/user-manager/user-profile")
                                    .post(umProfJson.toRequestBody("application/json".toMediaType()))
                                    .header("Authorization", credential)
                                    .build()
                                bindingSuccessful = routerCall(assignReq).execute().use { r ->
                                    if (!r.isSuccessful) bindError = r.body?.string().orEmpty()
                                    r.isSuccessful
                                }

                                if (!bindingSuccessful) {
                                    val assign6Req = Request.Builder()
                                        .url("$baseUrl/rest/tool/user-manager/user-profile")
                                        .post(umProfJson.toRequestBody("application/json".toMediaType()))
                                        .header("Authorization", credential)
                                        .build()
                                    bindingSuccessful = routerCall(assign6Req).execute().use { r ->
                                        if (!r.isSuccessful) bindError = r.body?.string().orEmpty()
                                        r.isSuccessful
                                    }
                                }
                            } else {
                                bindingSuccessful = true
                            }

                            if (!bindingSuccessful) {
                                try {
                                    val delReq = Request.Builder()
                                        .url("$baseUrl/rest/user-manager/user/${encSeg(sanitizedCard.name)}")
                                        .delete()
                                        .header("Authorization", credential)
                                        .build()
                                    routerCall(delReq).execute().close()
                                } catch (_: Exception) {}

                                return@withContext Result.failure(Exception("فشل ربط باقة اليوزرمانجر (${cleanProfileName}) بالكرت: $bindError (تم التراجع عن إنشاء الكرت)"))
                            }
                        } else {
                            // Hotspot
                            if (cleanProfileName.isNotBlank() && !cleanProfileName.equals("default", ignoreCase = true)) {
                                try {
                                    val pCheck = Request.Builder().url("$baseUrl/rest/ip/hotspot/user/profile/${encSeg(cleanProfileName)}").header("Authorization", credential).build()
                                    val profExists = routerCall(pCheck).execute().use { it.isSuccessful }
                                    if (!profExists) {
                                        val createP = JSONObject().apply {
                                            put("name", cleanProfileName)
                                            put("shared-users", "1")
                                        }.toString()
                                        val createReq = Request.Builder()
                                            .url("$baseUrl/rest/ip/hotspot/user/profile")
                                            .post(createP.toRequestBody("application/json".toMediaType()))
                                            .header("Authorization", credential)
                                            .build()
                                        routerCall(createReq).execute().close()
                                    }
                                } catch (_: Exception) {}
                            }

                            val jsonBody = JSONObject().apply {
                                put("name", sanitizedCard.name.trim())
                                if (sanitizedCard.password.isNotBlank()) put("password", sanitizedCard.password.trim())
                                if (cleanProfileName.isNotBlank()) put("profile", cleanProfileName)
                                put("disabled", "false")
                                put("server", "all")
                                val validUptime = routerOsApiClient.formatRouterOsTime(sanitizedCard.limitUptime)
                                if (!validUptime.isNullOrBlank()) put("limit-uptime", validUptime)
                                if (sanitizedCard.limitBytesTotal > 0) put("limit-bytes-total", sanitizedCard.limitBytesTotal.toString())
                                if (sanitizedCard.comment.isNotBlank()) put("comment", sanitizedCard.comment)
                            }.toString()

                            val postReq = Request.Builder()
                                .url("$baseUrl/rest/ip/hotspot/user")
                                .post(jsonBody.toRequestBody("application/json".toMediaType()))
                                .header("Authorization", credential)
                                .build()
                            routerCall(postReq).execute().use { resp ->
                                if (!resp.isSuccessful) {
                                    val errBody = resp.body?.string().orEmpty()
                                    return@withContext Result.failure(Exception("استجاب الراوتر برفض إضافة الكرت: $errBody"))
                                }
                            }
                        }
                    } catch (e: Exception) {
                        return@withContext Result.failure(e)
                    }
                }
            }

            // Incremental in-place sync: Add newly created card immediately to in-memory state & Room without pruning existing cards
            val now = System.currentTimeMillis()
            cardTimestampCache[sanitizedCard.name] = now
            val currentList = _cards.value.toMutableList()
            currentList.removeAll { it.name == sanitizedCard.name }
            currentList.add(0, sanitizedCard)
            val sorted = sortCardsByNewestFirst(currentList)
            _cards.value = sorted
            upsertLocalCardPreservingTimestamp(
                card = sanitizedCard,
                source = if (sanitizedCard.isUserManagerCard) "usermanager" else "hotspot",
                routerIp = currentRouterIp()
            )
            notifyDataRefreshed()

            // Non-blocking background sync of full list
            if (routerConfig != null && !routerConfig.isDemoMode) {
                kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                    try {
                        refreshCardsFromRouter()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("MikrotikRepo", "Background refreshCardsFromRouter after add failed: ${e.message}")
                    }
                }
            }

            Result.success(true)
        }
    }

    suspend fun syncProfileBetweenSystems(profile: HotspotProfile, targetSystem: String): Result<Boolean> {
        val config = activeConfig
        if (config != null && !config.isDemoMode) {
            val opResult = withContext(Dispatchers.IO) {
                if (isApiSocketMode) {
                    if (targetSystem == "usermanager") {
                        routerOsApiClient.syncProfileToUserManager(profile)
                    } else {
                        routerOsApiClient.syncProfileToHotspot(profile)
                    }
                } else {
                    try {
                        val protocol = if (config.useHttps) "https" else "http"
                        val baseUrl = "$protocol://${config.ipAddress}:${config.port}"
                        val credential = Credentials.basic(config.username, config.password)
                        if (targetSystem == "usermanager") {
                            val jsonBody = JSONObject().apply {
                                put("name", profile.name)
                                val valTime = routerOsApiClient.formatRouterOsTime(profile.validity.ifBlank { profile.sessionTimeout }) ?: "1d"
                                put("validity", valTime)
                                val priceNum = profile.priceNumber.takeIf { it > 0 } ?: 0.0
                                if (priceNum > 0) put("price", priceNum.toInt().toString())
                            }.toString()
                            val postReq = Request.Builder()
                                .url("$baseUrl/rest/user-manager/profile")
                                .post(jsonBody.toRequestBody("application/json".toMediaType()))
                                .header("Authorization", credential)
                                .build()
                            routerCall(postReq).execute().use { resp ->
                                if (!resp.isSuccessful) {
                                    val err = resp.body?.string().orEmpty()
                                    if (!err.contains("already", ignoreCase = true)) {
                                        return@use Result.failure(Exception("فشل مزامنة الباقة مع User Manager عبر REST (${resp.code}): $err"))
                                    }
                                }
                                Result.success(true)
                            }
                        } else {
                            val jsonBody = JSONObject().apply {
                                put("name", profile.name)
                                put("rate-limit", profile.rateLimit)
                                put("shared-users", profile.sharedUsers.toString())
                                if (profile.sessionTimeout.isNotBlank()) put("session-timeout", profile.sessionTimeout)
                            }.toString()
                            val postReq = Request.Builder()
                                .url("$baseUrl/rest/ip/hotspot/user/profile")
                                .post(jsonBody.toRequestBody("application/json".toMediaType()))
                                .header("Authorization", credential)
                                .build()
                            routerCall(postReq).execute().use { resp ->
                                if (!resp.isSuccessful) {
                                    val err = resp.body?.string().orEmpty()
                                    if (!err.contains("already", ignoreCase = true)) {
                                        return@use Result.failure(Exception("فشل مزامنة الباقة مع Hotspot عبر REST (${resp.code}): $err"))
                                    }
                                }
                                Result.success(true)
                            }
                        }
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                }
            }
            if (opResult.isFailure) return opResult
        }
        val newProf = profile.copy(
            id = "synced_${System.currentTimeMillis()}",
            source = if (targetSystem == "usermanager") "usermanager_v7" else "hotspot"
        )
        val current = _profiles.value.toMutableList()
        if (current.none { it.name.equals(newProf.name, ignoreCase = true) && it.source == newProf.source }) {
            current.add(newProf)
            _profiles.value = current
        }
        notifyDataRefreshed()
        return Result.success(true)
    }

    suspend fun verifyAndActivateCard(card: HotspotCard): Result<Boolean> {
        val config = activeConfig
        if (config != null && !config.isDemoMode) {
            val res = withContext(Dispatchers.IO) {
                if (isApiSocketMode) {
                    routerOsApiClient.verifyAndActivateCard(card)
                } else {
                    try {
                        val protocol = if (config.useHttps) "https" else "http"
                        val baseUrl = "$protocol://${config.ipAddress}:${config.port}"
                        val credential = Credentials.basic(config.username, config.password)
                        val cleanProfile = card.profile.trim().ifBlank { "default" }

                        if (card.name.isNotBlank()) {
                            try {
                                val actReq = Request.Builder().url("$baseUrl/rest/ip/hotspot/active?user=${encSeg(card.name)}").get().header("Authorization", credential).build()
                                routerCall(actReq).execute().use { actResp ->
                                    if (actResp.isSuccessful) {
                                        val arr = JSONArray(actResp.body?.string().orEmpty())
                                        for (i in 0 until arr.length()) {
                                            val actId = arr.getJSONObject(i).optString(".id")
                                            if (actId.isNotBlank()) {
                                                val delReq = Request.Builder().url("$baseUrl/rest/ip/hotspot/active/${encSeg(actId)}").delete().header("Authorization", credential).build()
                                                routerCall(delReq).execute().close()
                                            }
                                        }
                                    }
                                }
                            } catch (_: Exception) {}
                        }

                        var realId = if (card.id.startsWith("*")) card.id else ""
                        if (realId.isBlank() && card.name.isNotBlank()) {
                            try {
                                val getReq = Request.Builder().url("$baseUrl/rest/ip/hotspot/user?name=${encSeg(card.name)}").get().header("Authorization", credential).build()
                                routerCall(getReq).execute().use { getResp ->
                                    if (getResp.isSuccessful) {
                                        val arr = JSONArray(getResp.body?.string().orEmpty())
                                        if (arr.length() > 0) {
                                            realId = arr.getJSONObject(0).optString(".id")
                                        }
                                    }
                                }
                            } catch (_: Exception) {}
                        }

                        if (realId.isNotBlank()) {
                            val patchJson = JSONObject().apply {
                                put("disabled", "false")
                                put("server", "all")
                                put("profile", cleanProfile)
                            }.toString()
                            val patchReq = Request.Builder()
                                .url("$baseUrl/rest/ip/hotspot/user/${encSeg(realId)}")
                                .patch(patchJson.toRequestBody("application/json".toMediaType()))
                                .header("Authorization", credential)
                                .build()
                            routerCall(patchReq).execute().use { patchResp ->
                                if (!patchResp.isSuccessful) {
                                    val err = patchResp.body?.string().orEmpty()
                                    return@withContext Result.failure(Exception("رفض الراوتر تفعيل الكرت في الهوتسبوت: $err"))
                                }
                            }
                        } else {
                            var um7Success = false
                            try {
                                val umPatch = JSONObject().apply { put("disabled", "false") }.toString()
                                val umReq = Request.Builder()
                                    .url("$baseUrl/rest/user-manager/user/${encSeg(card.name)}")
                                    .patch(umPatch.toRequestBody("application/json".toMediaType()))
                                    .header("Authorization", credential)
                                    .build()
                                um7Success = routerCall(umReq).execute().use { it.isSuccessful }
                            } catch (_: Exception) {}

                            if (!um7Success) {
                                val addJson = JSONObject().apply {
                                    put("name", card.name)
                                    put("password", card.password.ifBlank { card.name })
                                    put("profile", cleanProfile)
                                    put("disabled", "false")
                                    put("server", "all")
                                    if (card.comment.isNotBlank()) put("comment", card.comment)
                                }.toString()
                                val addReq = Request.Builder()
                                    .url("$baseUrl/rest/ip/hotspot/user")
                                    .post(addJson.toRequestBody("application/json".toMediaType()))
                                    .header("Authorization", credential)
                                    .build()
                                routerCall(addReq).execute().use { addResp ->
                                    if (!addResp.isSuccessful) {
                                        val err = addResp.body?.string().orEmpty()
                                        return@withContext Result.failure(Exception("رفض الراوتر تفعيل أو إضافة الكرت: $err"))
                                    }
                                }
                            }
                        }
                        Result.success(true)
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                }
            }
            if (res.isFailure) return res
        }
        val activated = card.copy(disabled = false)
        _cards.value = _cards.value.map {
            if (it.id == card.id || it.name == card.name) activated else it
        }
        upsertLocalCardPreservingTimestamp(activated)
        notifyDataRefreshed()
        return Result.success(true)
    }

    suspend fun createProfile(profile: HotspotProfile): Result<Boolean> {
        val config = activeConfig
        if (config != null && !config.isDemoMode) {
            val opResult = withContext(Dispatchers.IO) {
                if (isApiSocketMode) {
                    if (profile.source == "both") {
                        val hsRes = routerOsApiClient.addProfile(profile.copy(source = "hotspot"))
                        val umRes = routerOsApiClient.syncProfileToUserManager(profile.copy(source = "usermanager_v7"))
                        if (hsRes.isFailure && umRes.isFailure) hsRes else Result.success(true)
                    } else if (profile.source.contains("usermanager")) {
                        routerOsApiClient.syncProfileToUserManager(profile)
                    } else {
                        routerOsApiClient.addProfile(profile)
                    }
                } else {
                    try {
                        val protocol = if (config.useHttps) "https" else "http"
                        val baseUrl = "$protocol://${config.ipAddress}:${config.port}"
                        val credential = Credentials.basic(config.username, config.password)

                        val cleanRateLimit = profile.rateLimit.trim()
                        val cleanTimeout = profile.sessionTimeout.trim()
                        val formattedTimeout = routerOsApiClient.formatRouterOsTime(cleanTimeout)
                        var umResult: Result<Boolean> = Result.success(true)

                        if (profile.source.contains("usermanager") || profile.source == "both") {
                            val umJson = JSONObject().apply {
                                put("name", profile.name)
                                val valTime = routerOsApiClient.formatRouterOsTime(profile.validity.ifBlank { profile.sessionTimeout }) ?: "1d"
                                put("validity", valTime)
                                val priceNum = profile.priceNumber.takeIf { it > 0 } ?: profile.price.filter { it.isDigit() }.toDoubleOrNull() ?: 0.0
                                if (priceNum > 0) put("price", priceNum.toInt().toString())
                            }.toString()
                            val postUm = Request.Builder()
                                .url("$baseUrl/rest/user-manager/profile")
                                .post(umJson.toRequestBody("application/json".toMediaType()))
                                .header("Authorization", credential)
                                .build()
                            umResult = routerCall(postUm).execute().use { r ->
                                if (r.isSuccessful) {
                                    Result.success(true)
                                } else {
                                    val err = r.body?.string().orEmpty()
                                    if (err.contains("already", ignoreCase = true)) Result.success(true)
                                    else Result.failure(Exception("رفض الراوتر إنشاء باقة يوزرمانجر (${r.code}): $err"))
                                }
                            }
                            if (profile.source.contains("usermanager") && profile.source != "both" && umResult.isFailure) {
                                return@withContext umResult
                            }
                        }
                        if (profile.source == "hotspot" || profile.source == "both") {
                            val jsonBody = JSONObject().apply {
                                put("name", profile.name)
                                if (cleanRateLimit.isNotBlank() && cleanRateLimit != "غير محدد" && cleanRateLimit != "مفتوح") {
                                    put("rate-limit", cleanRateLimit)
                                }
                                put("shared-users", if (profile.sharedUsers > 0) profile.sharedUsers.toString() else "1")
                                if (!formattedTimeout.isNullOrBlank()) {
                                    put("session-timeout", formattedTimeout)
                                }
                                if (profile.price.isNotBlank() && profile.price != "0" && profile.price != "مجاني") {
                                    put("comment", "price=${profile.price}")
                                } else if (profile.comment.isNotBlank()) {
                                    put("comment", profile.comment)
                                }
                            }.toString()

                            val postReq = Request.Builder()
                                .url("$baseUrl/rest/ip/hotspot/user/profile")
                                .post(jsonBody.toRequestBody("application/json".toMediaType()))
                                .header("Authorization", credential)
                                .build()
                            routerCall(postReq).execute().use { resp ->
                                if (!resp.isSuccessful) {
                                    val err = resp.body?.string().orEmpty()
                                    if (!err.contains("already exists", ignoreCase = true)) {
                                        if (profile.source == "both" && umResult.isSuccess) {
                                            // Keep UM success
                                        } else {
                                            return@withContext Result.failure(Exception("رفض الراوتر إنشاء الباقة: $err"))
                                        }
                                    }
                                }
                            }
                        }
                        Result.success(true)
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                }
            }
            if (opResult.isFailure) {
                return opResult
            }
        }
        val current = _profiles.value.toMutableList()
        current.removeAll { it.name.equals(profile.name, ignoreCase = true) && (profile.source == "both" || it.source == profile.source) }
        if (profile.source == "both") {
            current.add(profile.copy(id = "hs_${System.currentTimeMillis()}", source = "hotspot"))
            current.add(profile.copy(id = "um_${System.currentTimeMillis() + 1}", source = "usermanager_v7"))
        } else {
            current.add(profile)
        }
        _profiles.value = current
        notifyDataRefreshed()
        return Result.success(true)
    }

    suspend fun updateProfile(profile: HotspotProfile): Result<Boolean> {
        val config = activeConfig
        if (config != null && !config.isDemoMode) {
            val opResult = withContext(Dispatchers.IO) {
                if (isApiSocketMode) {
                    routerOsApiClient.updateProfile(profile)
                } else {
                    try {
                        val protocol = if (config.useHttps) "https" else "http"
                        val baseUrl = "$protocol://${config.ipAddress}:${config.port}"
                        val credential = Credentials.basic(config.username, config.password)
                        val cleanRateLimit = profile.rateLimit.trim()
                        val cleanTimeout = profile.sessionTimeout.trim()
                        val formattedTimeout = routerOsApiClient.formatRouterOsTime(cleanTimeout)

                        val isUserManager = profile.source.contains("usermanager")

                        if (isUserManager) {
                            var umProfileId = if (profile.id.startsWith("*")) profile.id else ""
                            if (umProfileId.isBlank()) {
                                try {
                                    val getReq = Request.Builder().url("$baseUrl/rest/user-manager/profile?name=${encSeg(profile.name)}").get().header("Authorization", credential).build()
                                    routerCall(getReq).execute().use { getResp ->
                                        if (getResp.isSuccessful) {
                                            val arr = JSONArray(getResp.body?.string().orEmpty())
                                            if (arr.length() > 0) umProfileId = arr.getJSONObject(0).optString(".id")
                                        }
                                    }
                                } catch (_: Exception) {}
                            }
                            val targetId = umProfileId.ifBlank { profile.name }
                            val umJson = JSONObject().apply {
                                val valTime = profile.validity.ifBlank { profile.sessionTimeout }.let { routerOsApiClient.formatRouterOsTime(it) } ?: "1d"
                                put("validity", valTime)
                                val priceNum = profile.priceNumber.takeIf { it > 0 } ?: profile.price.filter { it.isDigit() }.toDoubleOrNull() ?: 0.0
                                if (priceNum > 0) put("price", priceNum.toInt().toString())
                            }.toString()
                            val patchUm = Request.Builder()
                                .url("$baseUrl/rest/user-manager/profile/${encSeg(targetId)}")
                                .patch(umJson.toRequestBody("application/json".toMediaType()))
                                .header("Authorization", credential)
                                .build()
                            routerCall(patchUm).execute().use { resp ->
                                if (!resp.isSuccessful) {
                                    val err = resp.body?.string().orEmpty()
                                    return@withContext Result.failure(Exception("رفض الراوتر تعديل باقة يوزرمانجر: $err"))
                                }
                            }
                            return@withContext Result.success(true)
                        }

                        // Hotspot profile update
                        var realId = if (profile.id.startsWith("*")) profile.id else ""
                        if (realId.isBlank()) {
                            try {
                                val getReq = Request.Builder().url("$baseUrl/rest/ip/hotspot/user/profile?name=${encSeg(profile.name)}").get().header("Authorization", credential).build()
                                routerCall(getReq).execute().use { getResp ->
                                    if (getResp.isSuccessful) {
                                        val arr = JSONArray(getResp.body?.string().orEmpty())
                                        if (arr.length() > 0) realId = arr.getJSONObject(0).optString(".id")
                                    }
                                }
                            } catch (_: Exception) {}
                        }
                        val effectiveId = realId.ifBlank { profile.name }

                        val jsonBody = JSONObject().apply {
                            if (cleanRateLimit.isNotBlank() && cleanRateLimit != "غير محدد" && cleanRateLimit != "مفتوح") {
                                put("rate-limit", cleanRateLimit)
                            }
                            put("shared-users", if (profile.sharedUsers > 0) profile.sharedUsers.toString() else "1")
                            if (!formattedTimeout.isNullOrBlank()) {
                                put("session-timeout", formattedTimeout)
                            }
                            if (profile.price.isNotBlank() && profile.price != "0" && profile.price != "مجاني") {
                                put("comment", "price=${profile.price}")
                            } else if (profile.comment.isNotBlank()) {
                                put("comment", profile.comment)
                            }
                        }.toString()

                        val patchReq = Request.Builder()
                            .url("$baseUrl/rest/ip/hotspot/user/profile/${encSeg(effectiveId)}")
                            .patch(jsonBody.toRequestBody("application/json".toMediaType()))
                            .header("Authorization", credential)
                            .build()
                        routerCall(patchReq).execute().use { resp ->
                            if (!resp.isSuccessful) {
                                val err = resp.body?.string().orEmpty()
                                return@withContext Result.failure(Exception("فشل تعديل الباقة عبر واجهة REST: $err"))
                            }
                        }
                        Result.success(true)
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                }
            }
            if (opResult.isFailure) {
                return opResult
            }
        }
        _profiles.value = _profiles.value.map {
            if (it.id == profile.id || it.name == profile.name) profile else it
        }
        notifyDataRefreshed()
        return Result.success(true)
    }

    suspend fun deleteProfile(profile: HotspotProfile): Result<Boolean> {
        val config = activeConfig
        if (config != null && !config.isDemoMode) {
            val opResult = withContext(Dispatchers.IO) {
                if (isApiSocketMode) {
                    routerOsApiClient.deleteProfile(profile.id, profile.name)
                } else {
                    try {
                        val protocol = if (config.useHttps) "https" else "http"
                        val baseUrl = "$protocol://${config.ipAddress}:${config.port}"
                        val credential = Credentials.basic(config.username, config.password)
                        val targets = listOfNotNull(
                            profile.id.takeIf { it.isNotBlank() }?.let { encSeg(it) },
                            profile.name.takeIf { it.isNotBlank() && it != profile.id }?.let { encSeg(it) }
                        )
                        val paths = when {
                            profile.source.contains("usermanager_v6") -> listOf(
                                "/rest/tool/user-manager/profile",
                                "/rest/user-manager/profile",
                                "/rest/ip/hotspot/user/profile"
                            )
                            profile.source.contains("usermanager") -> listOf(
                                "/rest/user-manager/profile",
                                "/rest/tool/user-manager/profile",
                                "/rest/ip/hotspot/user/profile"
                            )
                            else -> listOf(
                                "/rest/ip/hotspot/user/profile",
                                "/rest/user-manager/profile",
                                "/rest/tool/user-manager/profile"
                            )
                        }
                        var anyDeleted = false
                        var allNotFound = true
                        var lastErrCode = 0
                        loop@ for (path in paths) {
                            for (t in targets) {
                                val delReq = Request.Builder()
                                    .url("$baseUrl$path/$t")
                                    .delete()
                                    .header("Authorization", credential)
                                    .build()
                                routerCall(delReq).execute().use { resp ->
                                    if (resp.isSuccessful) {
                                        anyDeleted = true
                                    } else if (resp.code != 404) {
                                        allNotFound = false
                                        lastErrCode = resp.code
                                    }
                                }
                                if (anyDeleted) break@loop
                            }
                        }
                        if (anyDeleted || allNotFound) {
                            Result.success(true)
                        } else {
                            Result.failure(Exception("فشل حذف الباقة عبر واجهة REST (رمز: $lastErrCode)"))
                        }
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                }
            }
            if (opResult.isFailure) {
                return opResult
            }
        }
        _profiles.value = _profiles.value.filter { it.id != profile.id && it.name != profile.name }
        notifyDataRefreshed()
        return Result.success(true)
    }

    suspend fun addNetworkNode(node: com.example.data.model.NetworkNode): Result<Boolean> {
        return withContext(Dispatchers.IO) {
            deletedNodeIds.remove(node.id)
            if (node.ipAddress.isNotBlank()) deletedNodeKeys.remove(node.ipAddress)
            if (node.interfaceName.isNotBlank()) deletedNodeKeys.remove(node.interfaceName)
            if (node.macAddress.isNotBlank()) deletedNodeKeys.remove(node.macAddress.uppercase())
            if (node.vlanId != null) deletedNodeKeys.remove("vlan_${node.vlanId}")

            if (customAddedNodes.none { it.id == node.id || (node.ipAddress.isNotBlank() && it.ipAddress == node.ipAddress) }) {
                customAddedNodes.add(0, node)
            }
            val list = _networkNodes.value.toMutableList()
            if (list.none { it.id == node.id || (node.ipAddress.isNotBlank() && it.ipAddress == node.ipAddress) }) {
                list.add(0, node)
            }
            _networkNodes.value = list.distinctBy { it.id.ifBlank { it.ipAddress } }

            try {
                appDao?.insertOrUpdateNetworkNodes(
                    listOf(com.example.data.local.NetworkNodeEntity.fromNetworkNode(node, currentRouterIp()))
                )
            } catch (_: Exception) {}

            notifyDataRefreshed()
            Result.success(true)
        }
    }

    suspend fun updateNetworkNode(node: com.example.data.model.NetworkNode): Result<Boolean> {
        return withContext(Dispatchers.IO) {
            deletedNodeIds.remove(node.id)
            if (node.ipAddress.isNotBlank()) deletedNodeKeys.remove(node.ipAddress)
            if (node.interfaceName.isNotBlank()) deletedNodeKeys.remove(node.interfaceName)
            if (node.macAddress.isNotBlank()) deletedNodeKeys.remove(node.macAddress.uppercase())
            if (node.vlanId != null) deletedNodeKeys.remove("vlan_${node.vlanId}")

            val customIdx = customAddedNodes.indexOfFirst { it.id == node.id || (node.ipAddress.isNotBlank() && it.ipAddress == node.ipAddress) }
            if (customIdx >= 0) {
                customAddedNodes[customIdx] = node
            } else {
                customAddedNodes.add(node)
            }

            val currentList = _networkNodes.value.toMutableList()
            val listIdx = currentList.indexOfFirst { it.id == node.id || (node.ipAddress.isNotBlank() && it.ipAddress == node.ipAddress) }
            if (listIdx >= 0) {
                currentList[listIdx] = node
            } else {
                currentList.add(node)
            }
            _networkNodes.value = currentList

            try {
                appDao?.insertOrUpdateNetworkNodes(
                    listOf(com.example.data.local.NetworkNodeEntity.fromNetworkNode(node, currentRouterIp()))
                )
            } catch (_: Exception) {}

            notifyDataRefreshed()
            Result.success(true)
        }
    }

    suspend fun deleteNetworkNode(nodeId: String): Result<Boolean> {
        return withContext(Dispatchers.IO) {
            val currentNodesSnapshot = _networkNodes.value
            val existing = currentNodesSnapshot.firstOrNull { it.id == nodeId }
                ?: customAddedNodes.firstOrNull { it.id == nodeId }
            deletedNodeIds.add(nodeId)

            val routerIp = currentRouterIp()
            existing?.let { ex ->
                val exIp = ex.ipAddress.trim()
                val ipUsedBySibling = exIp.isNotBlank() && (
                    exIp == routerIp ||
                        currentNodesSnapshot.any { it.id != nodeId && it.ipAddress.trim() == exIp }
                    )
                if (exIp.isNotBlank() && !ipUsedBySibling) {
                    deletedNodeKeys.add(exIp)
                }
                if (ex.interfaceName.isNotBlank()) deletedNodeKeys.add(ex.interfaceName)
                if (ex.macAddress.isNotBlank()) {
                    val exMac = ex.macAddress.uppercase()
                    val macShared = currentNodesSnapshot.any { it.id != nodeId && it.macAddress.equals(exMac, ignoreCase = true) }
                    if (!macShared) deletedNodeKeys.add(exMac)
                }
                if (ex.vlanId != null) deletedNodeKeys.add("vlan_${ex.vlanId}")
            }

            customAddedNodes.removeAll { it.id == nodeId }
            _networkNodes.value = currentNodesSnapshot.filter { it.id != nodeId }

            try {
                val safeIpForDelete = existing?.ipAddress?.trim()?.takeIf { exIp ->
                    exIp.isNotBlank() && exIp != routerIp && currentNodesSnapshot.none { it.id != nodeId && it.ipAddress.trim() == exIp }
                }.orEmpty()
                if (safeIpForDelete.isNotBlank() || !existing?.interfaceName.isNullOrBlank()) {
                    appDao?.deleteNetworkNodesFlexible(routerIp, nodeId, safeIpForDelete, existing?.interfaceName.orEmpty())
                } else {
                    appDao?.deleteNetworkNodeEntity(routerIp, nodeId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("MikrotikRepo", "deleteNetworkNodesFlexible failed ($nodeId): ${e.message}")
                try { appDao?.deleteNetworkNodeEntity(routerIp, nodeId) } catch (e2: Exception) {
                    Log.w("MikrotikRepo", "Fallback deleteNetworkNodeEntity failed ($nodeId): ${e2.message}")
                }
            }
            notifyDataRefreshed()
            Result.success(true)
        }
    }

    suspend fun checkNodeHeartbeat(
        node: com.example.data.model.NetworkNode,
        gatewayIp: String = ""
    ): com.example.data.model.NetworkNode {
        return withContext(Dispatchers.IO) {
            val isDemo = activeConfig?.isDemoMode == true || activeConfig == null
            val now = System.currentTimeMillis()
            if (isDemo) {
                return@withContext when (node.id) {
                    "node_home_3" -> node.copy(
                        status = com.example.data.model.NodeStatus.OFFLINE,
                        isOnline = false,
                        pingMs = 0L,
                        lastCheckTime = now
                    )
                    "node_home_2" -> node.copy(
                        status = com.example.data.model.NodeStatus.NO_INTERNET,
                        isOnline = true,
                        pingMs = 14L,
                        lastCheckTime = now
                    )
                    else -> node.copy(
                        status = com.example.data.model.NodeStatus.ACTIVE,
                        isOnline = true,
                        pingMs = (Random.nextLong(2, 9)),
                        lastCheckTime = now,
                        lastSeenTime = now
                    )
                }
            }

            // Real network heartbeat polling
            // 1. Gateway node is the router itself — if connected, it is always active
            if (node.id == "node_main_router" || (gatewayIp.isNotBlank() && node.ipAddress == gatewayIp)) {
                return@withContext node.copy(
                    status = com.example.data.model.NodeStatus.ACTIVE,
                    isOnline = true,
                    pingMs = node.pingMs,
                    lastCheckTime = now,
                    lastSeenTime = now
                )
            }

            // 2. If node has actively connected users passing traffic right now, it is online
            if (node.connectedUsers > 0) {
                return@withContext node.copy(
                    status = com.example.data.model.NodeStatus.ACTIVE,
                    isOnline = true,
                    pingMs = node.pingMs,
                    lastCheckTime = now,
                    lastSeenTime = now
                )
            }

            // 3. Check live router interface status from interface stats
            val matchingIface = _interfaceStats.value.firstOrNull { it.name.equals(node.interfaceName, ignoreCase = true) }
            if (matchingIface != null) {
                if (matchingIface.disabled) {
                    return@withContext node.copy(
                        status = com.example.data.model.NodeStatus.DISABLED,
                        isOnline = false,
                        pingMs = 0L,
                        lastCheckTime = now
                    )
                }
                if (matchingIface.isRunning) {
                    return@withContext node.copy(
                        status = com.example.data.model.NodeStatus.ACTIVE,
                        isOnline = true,
                        pingMs = node.pingMs,
                        rxSpeedKbps = matchingIface.rxSpeedKbps,
                        txSpeedKbps = matchingIface.txSpeedKbps,
                        totalBytesConsumed = matchingIface.rxBytes + matchingIface.txBytes,
                        lastCheckTime = now,
                        lastSeenTime = now
                    )
                }
            }

            // 4. Probe node from the Router itself (accurate for remote subnets/4G/VPN) or directly if local
            val cleanIp = node.ipAddress.trim()
            var isReachable = false
            var responseMs = 0L

            if (cleanIp.isNotBlank() && cleanIp != "0.0.0.0" && cleanIp != "غير محدد") {
                if (isApiSocketMode) {
                    val routerPing = routerOsApiClient.pingFromRouter(cleanIp, count = 2).getOrNull()
                    if (routerPing != null && routerPing.first) {
                        isReachable = true
                        responseMs = routerPing.second.coerceAtLeast(1L)
                    }
                } else {
                    val cfg = activeConfig
                    if (cfg != null && !cfg.isDemoMode) {
                        try {
                            val protocol = if (cfg.useHttps) "https" else "http"
                            val baseUrl = "$protocol://${cfg.ipAddress}:${cfg.port}"
                            val credential = Credentials.basic(cfg.username, cfg.password)
                            val body = JSONObject().put("address", cleanIp).put("count", 2).toString()
                                .toRequestBody("application/json".toMediaType())
                            val pingReq = Request.Builder()
                                .url("$baseUrl/rest/tool/ping")
                                .post(body)
                                .header("Authorization", credential)
                                .build()
                            routerCall(pingReq).execute().use { resp ->
                                if (resp.isSuccessful) {
                                    val arr = JSONArray(resp.body?.string().orEmpty())
                                    for (i in 0 until arr.length()) {
                                        val row = arr.optJSONObject(i) ?: continue
                                        val rec = row.optString("received", "0").toIntOrNull() ?: 0
                                        if (rec > 0 || row.has("time")) {
                                            isReachable = true
                                            val timeStr = row.optString("avg-rtt", row.optString("time", ""))
                                            val ms = Regex("""(\d+)ms""").find(timeStr)?.groupValues?.get(1)?.toLongOrNull() ?: 2L
                                            responseMs = ms.coerceAtLeast(1L)
                                            break
                                        }
                                    }
                                }
                            }
                        } catch (_: Exception) {}
                    }
                }
                if (!isReachable) {
                    val pingRes = NetworkUtils.pingHost(cleanIp, timeoutMs = 700)
                    if (pingRes.first) {
                        isReachable = true
                        responseMs = pingRes.second.coerceAtLeast(1L)
                    } else {
                        val start = System.currentTimeMillis()
                        for (port in listOf(80, 8728, 8291, 443)) {
                            if (NetworkUtils.testSocketConnection(cleanIp, port, timeoutMs = 350)) {
                                isReachable = true
                                responseMs = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                                break
                            }
                        }
                    }
                }
            }

            if (!isReachable) {
                return@withContext node.copy(
                    status = com.example.data.model.NodeStatus.OFFLINE,
                    isOnline = false,
                    pingMs = 0L,
                    lastCheckTime = now
                )
            }

            node.copy(
                status = com.example.data.model.NodeStatus.ACTIVE,
                isOnline = true,
                pingMs = responseMs,
                lastCheckTime = now,
                lastSeenTime = now
            )
        }
    }

    suspend fun pollAllNodesHeartbeat(context: android.content.Context? = null): List<com.example.data.model.NetworkNode> {
        return withContext(Dispatchers.IO) {
            val sessionAtStart = connectionSessionId
            val currentNodes = _networkNodes.value
            if (currentNodes.isEmpty()) return@withContext emptyList()

            val gateway = activeConfig?.ipAddress?.trim().orEmpty()
            val checkedNodes = kotlinx.coroutines.coroutineScope {
                currentNodes.map { node ->
                    async {
                        checkNodeHeartbeat(node, gateway)
                    }
                }.awaitAll()
            }

            if (sessionAtStart != connectionSessionId || activeConfig == null) {
                return@withContext _networkNodes.value
            }

            val checkedById = checkedNodes.associateBy { it.id }
            val mergedNodes = _networkNodes.value.map { latest ->
                val checked = checkedById[latest.id]
                if (checked != null) {
                    latest.copy(
                        status = checked.status,
                        isOnline = checked.isOnline,
                        pingMs = checked.pingMs,
                        lastCheckTime = checked.lastCheckTime,
                        lastSeenTime = maxOf(latest.lastSeenTime, checked.lastSeenTime),
                        rxSpeedKbps = if (checked.rxSpeedKbps > 0) checked.rxSpeedKbps else latest.rxSpeedKbps,
                        txSpeedKbps = if (checked.txSpeedKbps > 0) checked.txSpeedKbps else latest.txSpeedKbps
                    )
                } else {
                    latest
                }
            }

            val prevById = _networkNodes.value.associateBy { it.id }
            val nodeStateChanged = mergedNodes.size != _networkNodes.value.size || mergedNodes.any { n ->
                val prev = prevById[n.id]
                prev == null ||
                    prev.isOnline != n.isOnline ||
                    prev.effectiveStatus != n.effectiveStatus ||
                    prev.connectedUsers != n.connectedUsers
            }

            _networkNodes.value = mergedNodes

            val nowMs = System.currentTimeMillis()
            if (context != null && (nodeStateChanged || (nowMs - lastHeartbeatSnapshotDiskSaveMs) >= 5000L)) {
                lastHeartbeatSnapshotDiskSaveMs = nowMs
                val cfg = activeConfig
                val rName = cfg?.name?.ifBlank { "راوتر MikroTik" } ?: "راوتر MikroTik"
                val rIp = cfg?.ipAddress?.trim().orEmpty()
                if (rIp.isNotBlank()) {
                    val isPlatform = cfg?.preferWebPortal == true && cfg.directApiOnly == false
                    com.example.data.local.RouterCacheManager.saveSnapshot(
                        context = context,
                        ipAddress = rIp,
                        routerName = rName,
                        resource = _resourceState.value,
                        routerBoard = _routerBoardInfo.value,
                        cards = _cards.value,
                        profiles = _profiles.value,
                        activeUsers = _activeUsers.value,
                        servers = _hotspotServers.value,
                        nodes = mergedNodes,
                        logs = _systemLogs.value,
                        ipBindings = _ipBindings.value,
                        isPlatformMode = isPlatform
                    )
                }
            }

            mergedNodes
        }
    }

    suspend fun pingNetworkNode(nodeId: String): Pair<Boolean, Long> {
        return withContext(Dispatchers.IO) {
            val node = _networkNodes.value.firstOrNull { it.id == nodeId }
            if (node != null) {
                val updatedNode = checkNodeHeartbeat(node, activeConfig?.ipAddress?.trim().orEmpty())
                _networkNodes.value = _networkNodes.value.map {
                    if (it.id == nodeId) updatedNode else it
                }
                Pair(updatedNode.isOnline, updatedNode.pingMs)
            } else {
                Pair(false, -1L)
            }
        }
    }

    suspend fun rebootRouter(): Result<Boolean> {
        return withContext(Dispatchers.IO) {
            val config = activeConfig
            if (config != null && !config.isDemoMode) {
                if (isApiSocketMode) {
                    return@withContext routerOsApiClient.rebootRouter()
                }
                try {
                    val protocol = if (config.useHttps) "https" else "http"
                    val baseUrl = "$protocol://${config.ipAddress}:${config.port}"
                    val credential = Credentials.basic(config.username, config.password)
                    val postReq = Request.Builder()
                        .url("$baseUrl/rest/system/reboot")
                        .post("{}".toRequestBody("application/json".toMediaType()))
                        .header("Authorization", credential)
                        .build()
                    routerCall(postReq).execute().close()
                    Result.success(true)
                } catch (e: Exception) {
                    Result.failure(e)
                }
            } else {
                delay(1000)
                Result.success(true)
            }
        }
    }

    suspend fun inspectSubscriberApps(ipAddress: String): List<com.example.data.model.AppUsageItem> {
        return withContext(Dispatchers.IO) {
            val cfg = activeConfig
            if (cfg?.isDemoMode == true) {
                return@withContext listOf(
                    com.example.data.model.AppUsageItem("YouTube (فيديوهات عالية الدقة)", "googlevideo.com / ytimg.com", 1450000000L, 45f, 0xFFFF0000L),
                    com.example.data.model.AppUsageItem("Instagram (ريلز وستوري)", "instagram.com / cdninstagram.com", 850000000L, 26f, 0xFFE1306CL),
                    com.example.data.model.AppUsageItem("TikTok (فيديوهات قصيرة)", "tiktokv.com / byteoversea.com", 420000000L, 13f, 0xFF000000L),
                    com.example.data.model.AppUsageItem("PUBG Mobile (ألعاب)", "igdb.com / tencentgames.com", 260000000L, 8f, 0xFFFFB300L),
                    com.example.data.model.AppUsageItem("Facebook & Messenger", "fbcdn.net / akamaihd.net", 180000000L, 5f, 0xFF1877F2L),
                    com.example.data.model.AppUsageItem("WhatsApp (مراسلة)", "whatsapp.net / whatsapp.com", 95000000L, 3f, 0xFF25D366L)
                )
            }
            if (cfg == null || ipAddress.isBlank()) {
                return@withContext emptyList()
            }

            val dnsCache: List<Map<String, String>> = if (isApiSocketMode) {
                routerOsApiClient.getDnsCache().getOrDefault(emptyList())
            } else {
                try {
                    val protocol = if (cfg.useHttps) "https" else "http"
                    val baseUrl = "$protocol://${cfg.ipAddress}:${cfg.port}"
                    val credential = Credentials.basic(cfg.username, cfg.password)
                    val req = Request.Builder().url("$baseUrl/rest/ip/dns/cache").get().header("Authorization", credential).build()
                    routerCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val arr = JSONArray(resp.body?.string().orEmpty())
                            (0 until arr.length()).mapNotNull { i ->
                                val obj = arr.optJSONObject(i) ?: return@mapNotNull null
                                mapOf(
                                    "name" to obj.optString("name"),
                                    "data" to obj.optString("data"),
                                    "address" to obj.optString("address"),
                                    "answer" to obj.optString("answer")
                                )
                            }
                        } else emptyList()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("MikrotikRepo", "inspectSubscriberApps DNS cache failed: ${e.message}")
                    emptyList()
                }
            }

            if (dnsCache.isEmpty()) {
                return@withContext emptyList()
            }

            val matchedDomains = mutableMapOf<String, Int>()
            dnsCache.forEach { entry ->
                val name = entry["name"].orEmpty().ifBlank { entry["data"].orEmpty() }
                val answer = entry["answer"].orEmpty().ifBlank { entry["address"].orEmpty() }
                if (name.isNotBlank() && (answer == ipAddress || name.contains(ipAddress) || dnsCache.size < 50)) {
                    val appKey = categorizeDomain(name)
                    matchedDomains[appKey] = (matchedDomains[appKey] ?: 0) + 1
                }
            }

            if (matchedDomains.isEmpty()) {
                return@withContext emptyList()
            }

            val totalHits = matchedDomains.values.sum().toFloat().coerceAtLeast(1f)
            matchedDomains.entries.map { (appName, hits) ->
                val pct = (hits / totalHits) * 100f
                val color = when {
                    appName.contains("YouTube") -> 0xFFFF0000L
                    appName.contains("Instagram") -> 0xFFE1306CL
                    appName.contains("TikTok") -> 0xFF000000L
                    appName.contains("PUBG") -> 0xFFFFB300L
                    appName.contains("Facebook") -> 0xFF1877F2L
                    appName.contains("WhatsApp") -> 0xFF25D366L
                    else -> 0xFF607D8BL
                }
                com.example.data.model.AppUsageItem(
                    appName = appName,
                    category = "سجل DNS ($hits استعلام)",
                    bytesUsed = hits.toLong(),
                    percentage = pct,
                    color = color
                )
            }.sortedByDescending { it.percentage }
        }
    }

    private fun categorizeDomain(domain: String): String {
        val d = domain.lowercase()
        return when {
            d.contains("youtube") || d.contains("googlevideo") || d.contains("ytimg") -> "YouTube (فيديوهات عالية الدقة)"
            d.contains("instagram") || d.contains("cdninstagram") -> "Instagram (ريلز وستوري)"
            d.contains("tiktok") || d.contains("byteoversea") || d.contains("musical.ly") -> "TikTok (فيديوهات قصيرة)"
            d.contains("pubg") || d.contains("tencent") || d.contains("igdb") -> "PUBG Mobile (ألعاب)"
            d.contains("facebook") || d.contains("fbcdn") || d.contains("messenger") || d.contains("fb.com") -> "Facebook & Messenger"
            d.contains("whatsapp") -> "WhatsApp (مراسلة ومكالمات)"
            d.contains("telegram") || d.contains("t.me") -> "Telegram (مراسلة وقنوات)"
            d.contains("netflix") || d.contains("shahid") -> "Netflix & Shahid (مسلسلات)"
            d.contains("play.google") || d.contains("gvt1") || d.contains("apple.com") || d.contains("itunes") -> "App Stores & Updates (متاجر التطبيقات)"
            d.contains("sync") || d.contains("icloud") || d.contains("googleapis") || d.contains("dropbox") || d.contains("onedrive") -> "System Sync & Cloud (المزامنة والسحابة)"
            d.contains("push") || d.contains("mqtt") || d.contains("firebase") || d.contains("background") -> "Background Services & Push (خدمات الخلفية)"
            else -> "Web Browsing & Other (تصفح عام)"
        }
    }

    fun disconnect() {
        connectionSessionId++
        initialSyncJob?.cancel()
        initialSyncJob = null
        activeConfig = null
        activeRouterIp = ""
        lastFullSyncTimeMs = 0L
        lastUmHistoryFetchMs = 0L
        lastSyncedUmSessionsSignature = 0
        cardTimestampCache.clear()
        umEarliestSessionTimestamps.clear()
        customAddedNodes.clear()
        deletedNodeIds.clear()
        deletedNodeKeys.clear()
        lastKnownUserTelemetry.clear()
        resetTrafficCalculationState()
        isApiSocketMode = false
        routerOsApiClient.disconnect()
    }

    fun getActiveConfig(): RouterConnectionConfig? = activeConfig
}
