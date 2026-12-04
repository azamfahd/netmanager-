package com.example.data.local

import android.content.Context
import android.util.Base64
import android.util.Log
import com.example.data.model.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

data class RouterCacheSummary(
    val cardsCount: Int,
    val profilesCount: Int,
    val formattedTime: String
)

data class RouterSnapshot(
    val ipAddress: String,
    val routerName: String,
    val resource: RouterResource,
    val routerBoard: RouterBoardInfo,
    val cards: List<HotspotCard>,
    val profiles: List<HotspotProfile>,
    val activeUsers: List<HotspotActiveUser>,
    val servers: List<HotspotServerInfo>,
    val nodes: List<NetworkNode>,
    val logs: List<SystemLogEntry>,
    val ipBindings: List<IpBinding> = emptyList(),
    val timestamp: Long = System.currentTimeMillis(),
    val isDemo: Boolean = false,
    val isPlatformMode: Boolean = false
)

object RouterCacheManager {
    private fun snapshotFileName(ipAddress: String, isPlatformMode: Boolean): String {
        val sanitizedIp = ipAddress.replace(Regex("[^a-zA-Z0-9_]"), "_")
        return if (isPlatformMode) "router_snapshot_p_$sanitizedIp.json" else "router_snapshot_$sanitizedIp.json"
    }

    private fun getCacheFile(context: Context, ipAddress: String, isPlatformMode: Boolean = false): File {
        val fileName = snapshotFileName(ipAddress, isPlatformMode)
        // Prefer persistent internal files directory so Android OS never clears it on low memory
        val persistentFile = File(context.filesDir, fileName)
        if (persistentFile.exists()) return persistentFile
        val cacheFile = File(context.cacheDir, fileName)
        if (cacheFile.exists()) return cacheFile
        return persistentFile
    }

    private fun getTargetSaveFile(context: Context, ipAddress: String, isPlatformMode: Boolean = false): File {
        return File(context.filesDir, snapshotFileName(ipAddress, isPlatformMode))
    }

    internal fun hasMeaningfulRouterData(
        resource: RouterResource,
        cards: List<HotspotCard>,
        profiles: List<HotspotProfile>,
        activeUsers: List<HotspotActiveUser>,
        servers: List<HotspotServerInfo>,
        nodes: List<NetworkNode>,
        logs: List<SystemLogEntry>
    ): Boolean {
        val hasUptime = resource.uptime.isNotBlank() && resource.uptime != "0s"
        val hasVersion = resource.version.isNotBlank()
        val hasRealNodes = nodes.any { it.id != "node_main_server" }
        return cards.isNotEmpty() ||
            profiles.isNotEmpty() ||
            activeUsers.isNotEmpty() ||
            servers.isNotEmpty() ||
            hasRealNodes ||
            (logs.isNotEmpty() && (hasUptime || hasVersion)) ||
            hasVersion ||
            hasUptime
    }

    @Synchronized
    fun saveSnapshot(
        context: Context,
        ipAddress: String,
        routerName: String,
        resource: RouterResource,
        routerBoard: RouterBoardInfo,
        cards: List<HotspotCard>,
        profiles: List<HotspotProfile>,
        activeUsers: List<HotspotActiveUser>,
        servers: List<HotspotServerInfo>,
        nodes: List<NetworkNode>,
        logs: List<SystemLogEntry>,
        ipBindings: List<IpBinding> = emptyList(),
        isDemo: Boolean = false,
        timestampOverride: Long = System.currentTimeMillis(),
        isPlatformMode: Boolean = false
    ) {
        if (!isDemo && !hasMeaningfulRouterData(resource, cards, profiles, activeUsers, servers, nodes, logs)) {
            return
        }
        try {
            val root = JSONObject().apply {
                put("ipAddress", ipAddress)
                put("routerName", routerName)
                put("timestamp", timestampOverride)
                put("isDemo", isDemo)
                put("isPlatformMode", isPlatformMode)
                
                put("resource", JSONObject().apply {
                    put("uptime", resource.uptime)
                    put("version", resource.version)
                    put("boardName", resource.boardName)
                    put("cpuLoad", resource.cpuLoad)
                    put("freeMemoryBytes", resource.freeMemoryBytes)
                    put("totalMemoryBytes", resource.totalMemoryBytes)
                    put("architecture", resource.architecture)
                    put("rxSpeedKbps", resource.rxSpeedKbps)
                    put("txSpeedKbps", resource.txSpeedKbps)
                    put("voltage", resource.voltage)
                    put("temperature", resource.temperature)
                    put("cpuFrequency", resource.cpuFrequency)
                    put("hddFreeBytes", resource.hddFreeBytes)
                })

                put("routerBoard", JSONObject().apply {
                    put("model", routerBoard.model)
                    put("serialNumber", routerBoard.serialNumber)
                    put("currentFirmware", routerBoard.currentFirmware)
                    put("upgradeFirmware", routerBoard.upgradeFirmware)
                    put("routerboard", routerBoard.routerboard)
                })

                put("cards", JSONArray().apply {
                    cards.forEach { c ->
                        put(JSONObject().apply {
                            put("id", c.id)
                            put("name", c.name)
                            put("password", c.password)
                            put("profile", c.profile)
                            put("uptime", c.uptime)
                            put("bytesIn", c.bytesIn)
                            put("bytesOut", c.bytesOut)
                            put("limitUptime", c.limitUptime)
                            put("limitBytesTotal", c.limitBytesTotal)
                            put("comment", c.comment)
                            put("disabled", c.disabled)
                            put("price", c.price)
                            put("posAgent", c.posAgent)
                            put("cardType", c.cardType)
                            put("createdAtHint", c.createdAtHint)
                        })
                    }
                })

                put("profiles", JSONArray().apply {
                    profiles.forEach { p ->
                        put(JSONObject().apply {
                            put("id", p.id)
                            put("name", p.name)
                            put("sharedUsers", p.sharedUsers)
                            put("rateLimit", p.rateLimit)
                            put("sessionTimeout", p.sessionTimeout)
                            put("keepaliveTimeout", p.keepaliveTimeout)
                            put("uploadLimit", p.uploadLimit)
                            put("downloadLimit", p.downloadLimit)
                            put("validity", p.validity)
                            put("price", p.price)
                            put("dataLimit", p.dataLimit)
                            put("source", p.source)
                            put("comment", p.comment)
                            put("priceNumber", p.priceNumber)
                            put("costPrice", p.costPrice)
                        })
                    }
                })

                put("activeUsers", JSONArray().apply {
                    activeUsers.forEach { u ->
                        put(JSONObject().apply {
                            put("id", u.id)
                            put("user", u.user)
                            put("address", u.address)
                            put("macAddress", u.macAddress)
                            put("uptime", u.uptime)
                            put("bytesIn", u.bytesIn)
                            put("bytesOut", u.bytesOut)
                            put("hostName", u.hostName)
                            put("nodeName", u.nodeName)
                            put("serverName", u.serverName)
                            put("deviceModel", u.deviceModel)
                        })
                    }
                })

                put("servers", JSONArray().apply {
                    servers.forEach { s ->
                        put(JSONObject().apply {
                            put("id", s.id)
                            put("name", s.name)
                            put("interfaceName", s.interfaceName)
                            put("profile", s.profile)
                            put("addressPool", s.addressPool)
                            put("addressesPerMac", s.addressesPerMac)
                            put("disabled", s.disabled)
                        })
                    }
                })

                put("nodes", JSONArray().apply {
                    nodes.forEach { n ->
                        put(JSONObject().apply {
                            put("id", n.id)
                            put("name", n.name)
                            put("ipAddress", n.ipAddress)
                            put("macAddress", n.macAddress)
                            put("interfaceName", n.interfaceName)
                            put("model", n.model)
                            put("role", n.role)
                            put("nodeType", n.nodeType.name)
                            put("status", n.status.name)
                            put("parentTowerId", n.parentTowerId ?: "")
                            put("parentTowerName", n.parentTowerName ?: "")
                            put("isOnline", n.isOnline)
                            put("pingMs", n.pingMs)
                            put("connectedUsers", n.connectedUsers)
                            put("uptime", n.uptime)
                            put("rxSpeedKbps", n.rxSpeedKbps)
                            put("txSpeedKbps", n.txSpeedKbps)
                            put("totalBytesConsumed", n.totalBytesConsumed)
                            put("signalDbm", n.signalDbm)
                            put("location", n.location)
                            put("cpuLoadPercent", n.cpuLoadPercent)
                            put("memoryUsagePercent", n.memoryUsagePercent)
                            put("temperature", n.temperature)
                            put("voltage", n.voltage)
                            put("frequency", n.frequency)
                            put("channelWidth", n.channelWidth)
                            put("ssid", n.ssid)
                            put("firmwareVersion", n.firmwareVersion)
                            put("vlanId", n.vlanId ?: -1)
                            put("parentInterface", n.parentInterface ?: "")
                            put("lastSeenTime", n.lastSeenTime)
                            put("lastCheckTime", n.lastCheckTime)
                        })
                    }
                })

                put("logs", JSONArray().apply {
                    logs.forEach { l ->
                        put(JSONObject().apply {
                            put("id", l.id)
                            put("time", l.time)
                            put("topics", l.topics)
                            put("message", l.message)
                        })
                    }
                })

                put("ipBindings", JSONArray().apply {
                    ipBindings.forEach { b ->
                        put(JSONObject().apply {
                            put("id", b.id)
                            put("macAddress", b.macAddress)
                            put("address", b.address)
                            put("type", b.type)
                            put("comment", b.comment)
                            put("disabled", b.disabled)
                        })
                    }
                })
            }

            val targetFile = getTargetSaveFile(context, ipAddress, isPlatformMode)
            val tempFile = File(context.filesDir, "${targetFile.name}.tmp")
            tempFile.writeText(root.toString())
            if (tempFile.exists()) {
                if (targetFile.exists()) targetFile.delete()
                tempFile.renameTo(targetFile)
            }
        } catch (e: Exception) {
            Log.w("RouterCacheManager", "saveSnapshot failed for $ipAddress (platform=$isPlatformMode): ${e.message}")
        }
    }

    @Synchronized
    fun loadSnapshot(context: Context, ipAddress: String, isPlatformMode: Boolean = false): RouterSnapshot? {
        try {
            val file = getCacheFile(context, ipAddress, isPlatformMode)
            if (!file.exists()) return null
            val root = JSONObject(file.readText())

            val isDemoSnapshot = root.optBoolean("isDemo", false)
            if (!ipAddress.equals("demo", ignoreCase = true) && isDemoSnapshot) {
                // Do not return demo snapshot for a real router IP
                runCatching { file.delete() }
                return null
            }

            val ip = root.optString("ipAddress", ipAddress)
            val resolvedPlatform = root.optBoolean("isPlatformMode", isPlatformMode)
            val rName = root.optString("routerName", "")
            val time = root.optLong("timestamp", System.currentTimeMillis())

            val resObj = root.optJSONObject("resource")
            val resource = RouterResource(
                uptime = resObj?.optString("uptime", "") ?: "",
                version = resObj?.optString("version", "") ?: "",
                boardName = resObj?.optString("boardName", "") ?: "",
                cpuLoad = resObj?.optInt("cpuLoad", 0) ?: 0,
                freeMemoryBytes = resObj?.optLong("freeMemoryBytes", 0L) ?: 0L,
                totalMemoryBytes = resObj?.optLong("totalMemoryBytes", 0L) ?: 0L,
                architecture = resObj?.optString("architecture", "") ?: "",
                rxSpeedKbps = resObj?.optDouble("rxSpeedKbps", 0.0) ?: 0.0,
                txSpeedKbps = resObj?.optDouble("txSpeedKbps", 0.0) ?: 0.0,
                voltage = resObj?.optString("voltage", "") ?: "",
                temperature = resObj?.optString("temperature", "") ?: "",
                cpuFrequency = resObj?.optString("cpuFrequency", "") ?: "",
                hddFreeBytes = resObj?.optLong("hddFreeBytes", 0L) ?: 0L
            )

            val rbObj = root.optJSONObject("routerBoard")
            val routerBoard = RouterBoardInfo(
                model = rbObj?.optString("model", "") ?: "",
                serialNumber = rbObj?.optString("serialNumber", "") ?: "",
                currentFirmware = rbObj?.optString("currentFirmware", "") ?: "",
                upgradeFirmware = rbObj?.optString("upgradeFirmware", "") ?: "",
                routerboard = rbObj?.optBoolean("routerboard", true) ?: true
            )

            val legacyDemoCards = setOf("784912", "319405", "849201", "651829", "492018", "910283", "182940", "502914", "390124")
            val legacyDemoProfiles = setOf("1 Hour - 500MB", "Daily - 2000MB", "Weekly - 10GB", "Monthly - VIP 30GB")
            val legacyDemoNodes = setOf(
                "node_ap_main", "node_ap_east", "node_ap_west", "node_ap_north",
                "node_starlink", "node_home_modem_1", "node_home_modem_2",
                "node_home_1", "node_home_2", "node_home_3", "node_home_4"
            )

            val cardsList = mutableListOf<HotspotCard>()
            val cArr = root.optJSONArray("cards") ?: JSONArray()
            for (i in 0 until cArr.length()) {
                val o = cArr.getJSONObject(i)
                val cardName = o.optString("name", "")
                if (!isDemoSnapshot && legacyDemoCards.contains(cardName)) {
                    continue
                }
                cardsList.add(
                    HotspotCard(
                        id = o.optString("id", ""),
                        name = cardName,
                        password = o.optString("password", ""),
                        profile = o.optString("profile", ""),
                        uptime = o.optString("uptime", ""),
                        bytesIn = o.optLong("bytesIn", 0L),
                        bytesOut = o.optLong("bytesOut", 0L),
                        limitUptime = o.optString("limitUptime", ""),
                        limitBytesTotal = o.optLong("limitBytesTotal", 0L),
                        comment = o.optString("comment", ""),
                        disabled = o.optBoolean("disabled", false),
                        price = o.optString("price", ""),
                        posAgent = o.optString("posAgent", ""),
                        cardType = o.optString("cardType", "hotspot"),
                        createdAtHint = o.optLong("createdAtHint", 0L)
                    )
                )
            }

            val profList = mutableListOf<HotspotProfile>()
            val pArr = root.optJSONArray("profiles") ?: JSONArray()
            for (i in 0 until pArr.length()) {
                val o = pArr.getJSONObject(i)
                val profName = o.optString("name", "")
                if (!isDemoSnapshot && legacyDemoProfiles.contains(profName)) {
                    continue
                }
                profList.add(
                    HotspotProfile(
                        id = o.optString("id", ""),
                        name = profName,
                        sharedUsers = o.optInt("sharedUsers", 1),
                        rateLimit = o.optString("rateLimit", ""),
                        sessionTimeout = o.optString("sessionTimeout", "1d"),
                        keepaliveTimeout = o.optString("keepaliveTimeout", "5m"),
                        uploadLimit = o.optString("uploadLimit", ""),
                        downloadLimit = o.optString("downloadLimit", ""),
                        validity = o.optString("validity", ""),
                        price = o.optString("price", ""),
                        dataLimit = o.optString("dataLimit", ""),
                        source = o.optString("source", "hotspot"),
                        comment = o.optString("comment", ""),
                        priceNumber = o.optDouble("priceNumber", 0.0),
                        costPrice = o.optDouble("costPrice", 0.0)
                    )
                )
            }

            val activeList = mutableListOf<HotspotActiveUser>()
            val aArr = root.optJSONArray("activeUsers") ?: JSONArray()
            for (i in 0 until aArr.length()) {
                val o = aArr.getJSONObject(i)
                activeList.add(
                    HotspotActiveUser(
                        id = o.optString("id", ""),
                        user = o.optString("user", ""),
                        address = o.optString("address", ""),
                        macAddress = o.optString("macAddress", ""),
                        uptime = o.optString("uptime", ""),
                        bytesIn = o.optLong("bytesIn", 0L),
                        bytesOut = o.optLong("bytesOut", 0L),
                        hostName = o.optString("hostName", ""),
                        nodeName = o.optString("nodeName", ""),
                        serverName = o.optString("serverName", ""),
                        deviceModel = o.optString("deviceModel", "")
                    )
                )
            }

            val serversList = mutableListOf<HotspotServerInfo>()
            val sArr = root.optJSONArray("servers") ?: JSONArray()
            for (i in 0 until sArr.length()) {
                val o = sArr.getJSONObject(i)
                serversList.add(
                    HotspotServerInfo(
                        id = o.optString("id", ""),
                        name = o.optString("name", ""),
                        interfaceName = o.optString("interfaceName", ""),
                        profile = o.optString("profile", ""),
                        addressPool = o.optString("addressPool", ""),
                        addressesPerMac = o.optInt("addressesPerMac", 1),
                        disabled = o.optBoolean("disabled", false)
                    )
                )
            }

            val nodesList = mutableListOf<NetworkNode>()
            val nArr = root.optJSONArray("nodes") ?: JSONArray()
            for (i in 0 until nArr.length()) {
                val o = nArr.getJSONObject(i)
                val nodeId = o.optString("id", "")
                if (!isDemoSnapshot && (legacyDemoNodes.contains(nodeId) || nodeId.startsWith("node_home_") || nodeId.startsWith("demo_"))) {
                    continue
                }
                val nRole = o.optString("role", "")
                val nTypeStr = o.optString("nodeType", "")
                val nodeType = try {
                    if (nTypeStr.isNotBlank()) NetworkNodeType.valueOf(nTypeStr)
                    else when {
                        nRole.contains("برج", ignoreCase = true) || nRole.contains("Tower", ignoreCase = true) || nRole.contains("سيرفر", ignoreCase = true) || nRole.contains("Gateway", ignoreCase = true) -> NetworkNodeType.MAIN_TOWER
                        nRole.contains("منزل", ignoreCase = true) || nRole.contains("Home", ignoreCase = true) || nRole.contains("عميل", ignoreCase = true) || nRole.contains("CPE", ignoreCase = true) -> NetworkNodeType.HOME_NODE
                        else -> NetworkNodeType.DISTRIBUTION
                    }
                } catch (_: Exception) {
                    NetworkNodeType.DISTRIBUTION
                }

                val nStatusStr = o.optString("status", "")
                val isOnlineVal = o.optBoolean("isOnline", true)
                val nodeStatus = try {
                    if (nStatusStr.isNotBlank()) NodeStatus.valueOf(nStatusStr)
                    else if (isOnlineVal) NodeStatus.ACTIVE else NodeStatus.OFFLINE
                } catch (_: Exception) {
                    if (isOnlineVal) NodeStatus.ACTIVE else NodeStatus.OFFLINE
                }

                val parentIdStr = o.optString("parentTowerId", "")
                val parentNameStr = o.optString("parentTowerName", "")

                nodesList.add(
                    NetworkNode(
                        id = o.optString("id", ""),
                        name = o.optString("name", ""),
                        ipAddress = o.optString("ipAddress", ""),
                        macAddress = o.optString("macAddress", ""),
                        interfaceName = o.optString("interfaceName", ""),
                        model = o.optString("model", ""),
                        role = nRole,
                        nodeType = nodeType,
                        status = nodeStatus,
                        parentTowerId = if (parentIdStr.isNotBlank()) parentIdStr else null,
                        parentTowerName = if (parentNameStr.isNotBlank()) parentNameStr else null,
                        isOnline = isOnlineVal,
                        pingMs = o.optLong("pingMs", 0L),
                        connectedUsers = o.optInt("connectedUsers", 0),
                        uptime = o.optString("uptime", ""),
                        rxSpeedKbps = o.optDouble("rxSpeedKbps", 0.0),
                        txSpeedKbps = o.optDouble("txSpeedKbps", 0.0),
                        totalBytesConsumed = o.optLong("totalBytesConsumed", 0L),
                        signalDbm = o.optString("signalDbm", ""),
                        location = o.optString("location", ""),
                        cpuLoadPercent = o.optInt("cpuLoadPercent", 0),
                        memoryUsagePercent = o.optInt("memoryUsagePercent", 0),
                        temperature = o.optString("temperature", ""),
                        voltage = o.optString("voltage", ""),
                        frequency = o.optString("frequency", ""),
                        channelWidth = o.optString("channelWidth", ""),
                        ssid = o.optString("ssid", ""),
                        firmwareVersion = o.optString("firmwareVersion", ""),
                        vlanId = o.optInt("vlanId", -1).takeIf { it > 0 },
                        parentInterface = o.optString("parentInterface", "").ifBlank { null },
                        lastSeenTime = o.optLong("lastSeenTime", 0L),
                        lastCheckTime = o.optLong("lastCheckTime", 0L)
                    )
                )
            }

            val logsList = mutableListOf<SystemLogEntry>()
            val lArr = root.optJSONArray("logs") ?: JSONArray()
            for (i in 0 until lArr.length()) {
                val o = lArr.getJSONObject(i)
                logsList.add(
                    SystemLogEntry(
                        id = o.optString("id", ""),
                        time = o.optString("time", ""),
                        topics = o.optString("topics", ""),
                        message = o.optString("message", "")
                    )
                )
            }

            val bindingsList = mutableListOf<IpBinding>()
            val bArr = root.optJSONArray("ipBindings") ?: JSONArray()
            for (i in 0 until bArr.length()) {
                val o = bArr.getJSONObject(i)
                bindingsList.add(
                    IpBinding(
                        id = o.optString("id", ""),
                        macAddress = o.optString("macAddress", ""),
                        address = o.optString("address", ""),
                        type = o.optString("type", "bypassed"),
                        comment = o.optString("comment", ""),
                        disabled = o.optBoolean("disabled", false)
                    )
                )
            }

            if (!isDemoSnapshot && !hasMeaningfulRouterData(resource, cardsList, profList, activeList, serversList, nodesList, logsList)) {
                runCatching { file.delete() }
                return null
            }

            return RouterSnapshot(
                ipAddress = ip,
                routerName = rName,
                resource = resource,
                routerBoard = routerBoard,
                cards = cardsList,
                profiles = profList,
                activeUsers = activeList,
                servers = serversList,
                nodes = nodesList,
                logs = logsList,
                ipBindings = bindingsList,
                timestamp = time,
                isDemo = isDemoSnapshot,
                isPlatformMode = resolvedPlatform
            )
        } catch (e: Exception) {
            Log.w("RouterCacheManager", "loadSnapshot failed for $ipAddress (platform=$isPlatformMode): ${e.message}")
        }
        return null
    }

    fun getCacheSummary(context: Context, ipAddress: String, isPlatformMode: Boolean = false): RouterCacheSummary? {
        val snapshot = loadSnapshot(context, ipAddress, isPlatformMode) ?: return null
        val sdf = SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.getDefault())
        val timeStr = sdf.format(Date(snapshot.timestamp))
        return RouterCacheSummary(
            cardsCount = snapshot.cards.size,
            profilesCount = snapshot.profiles.size,
            formattedTime = timeStr
        )
    }

    fun hasCachedSnapshot(context: Context, ipAddress: String, isPlatformMode: Boolean = false): Boolean {
        val file = getCacheFile(context, ipAddress, isPlatformMode)
        return file.exists() && file.length() > 20
    }

    fun getLastCacheTimestamp(context: Context, ipAddress: String, isPlatformMode: Boolean = false): Long {
        val snapshot = loadSnapshot(context, ipAddress, isPlatformMode)
        return snapshot?.timestamp ?: 0L
    }

    fun formatCacheAge(timestamp: Long): String {
        if (timestamp <= 0L) return "غير متوفر"
        val diffMs = System.currentTimeMillis() - timestamp
        val diffMin = diffMs / (60 * 1000L)
        val diffHour = diffMin / 60
        return when {
            diffMin < 1 -> "منذ لحظات"
            diffMin < 60 -> "منذ $diffMin دقيقة"
            diffHour < 24 -> "منذ $diffHour ساعة"
            else -> {
                val sdf = SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.getDefault())
                sdf.format(Date(timestamp))
            }
        }
    }

    @Synchronized
    fun getLatestSnapshot(context: Context): RouterSnapshot? {
        val files = mutableListOf<File>()
        context.filesDir.listFiles { _, name -> name.startsWith("router_snapshot_") && name.endsWith(".json") }?.let {
            files.addAll(it)
        }
        context.cacheDir.listFiles { _, name -> name.startsWith("router_snapshot_") && name.endsWith(".json") }?.let {
            files.addAll(it)
        }
        if (files.isEmpty()) return null

        var latestSnapshot: RouterSnapshot? = null
        for (f in files) {
            try {
                val root = JSONObject(f.readText())
                val ip = root.optString("ipAddress", "")
                val isPlat = root.optBoolean("isPlatformMode", f.name.startsWith("router_snapshot_p_"))
                if (ip.isNotBlank()) {
                    val snapshot = loadSnapshot(context, ip, isPlat)
                    if (snapshot != null) {
                        if (latestSnapshot == null || snapshot.timestamp > latestSnapshot.timestamp) {
                            latestSnapshot = snapshot
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w("RouterCacheManager", "Skipping unreadable snapshot ${f.name}: ${e.message}")
            }
        }
        return latestSnapshot
    }

    @Synchronized
    fun getAllCachedSnapshots(context: Context): List<RouterSnapshot> {
        val files = mutableListOf<File>()
        context.filesDir.listFiles { _, name -> name.startsWith("router_snapshot_") && name.endsWith(".json") }?.let {
            files.addAll(it)
        }
        val result = mutableListOf<RouterSnapshot>()
        val seenKeys = mutableSetOf<String>()
        for (f in files) {
            try {
                val root = JSONObject(f.readText())
                val ip = root.optString("ipAddress", "")
                val isPlat = root.optBoolean("isPlatformMode", f.name.startsWith("router_snapshot_p_"))
                if (ip.isNotBlank() && seenKeys.add("$ip|$isPlat")) {
                    loadSnapshot(context, ip, isPlat)?.let { result.add(it) }
                }
            } catch (e: Exception) {
                Log.w("RouterCacheManager", "Skipping unreadable snapshot ${f.name}: ${e.message}")
            }
        }
        return result.sortedByDescending { it.timestamp }
    }

    @Synchronized
    fun clearCacheForRouter(context: Context, ipAddress: String, isPlatformMode: Boolean? = null): Boolean {
        return try {
            val targets = when (isPlatformMode) {
                true -> listOf(snapshotFileName(ipAddress, true))
                false -> listOf(snapshotFileName(ipAddress, false))
                null -> listOf(snapshotFileName(ipAddress, false), snapshotFileName(ipAddress, true))
            }
            var deleted = false
            targets.forEach { fileName ->
                val f1 = File(context.filesDir, fileName)
                val f2 = File(context.cacheDir, fileName)
                if (f1.exists() && f1.delete()) deleted = true
                if (f2.exists() && f2.delete()) deleted = true
            }
            deleted
        } catch (e: Exception) {
            Log.w("RouterCacheManager", "clearCacheForRouter failed for $ipAddress: ${e.message}")
            false
        }
    }

    /**
     * Computes a deterministic 64-bit FNV-1a content signature across all cached snapshot sections
     * (including individual field values, not just list sizes) so any edit/consumption/node change
     * is immediately detected even when element counts stay identical.
     */
    fun computeSnapshotSignature(snapshot: RouterSnapshot): String {
        var h = -3750763034362895579L // 0xcbf29ce484222325UL.toLong()
        val prime = 1099511628211L

        fun mixStr(s: String) {
            for (i in 0 until s.length) {
                h = (h xor s[i].code.toLong()) * prime
            }
            h = (h xor 0xFFL) * prime
        }

        fun mixLong(v: Long) {
            mixStr(v.toString())
        }

        fun mixInt(v: Int) {
            mixStr(v.toString())
        }

        fun mixDouble(v: Double) {
            mixStr(v.toString())
        }

        fun mixBool(v: Boolean) {
            h = (h xor (if (v) 1L else 0L)) * prime
        }

        mixStr(snapshot.ipAddress)
        mixStr(snapshot.routerName)
        mixBool(snapshot.isDemo)

        val r = snapshot.resource
        mixStr(r.uptime); mixStr(r.version); mixStr(r.boardName)
        mixInt(r.cpuLoad); mixLong(r.freeMemoryBytes); mixLong(r.totalMemoryBytes)
        mixDouble(r.rxSpeedKbps); mixDouble(r.txSpeedKbps)
        mixStr(r.voltage); mixStr(r.temperature); mixStr(r.cpuFrequency); mixLong(r.hddFreeBytes)

        val rb = snapshot.routerBoard
        mixStr(rb.model); mixStr(rb.serialNumber); mixStr(rb.currentFirmware); mixStr(rb.upgradeFirmware); mixBool(rb.routerboard)

        mixInt(snapshot.cards.size)
        snapshot.cards.forEach { c ->
            mixStr(c.id); mixStr(c.name); mixStr(c.password); mixStr(c.profile)
            mixStr(c.uptime); mixLong(c.bytesIn); mixLong(c.bytesOut)
            mixStr(c.limitUptime); mixLong(c.limitBytesTotal); mixStr(c.comment)
            mixBool(c.disabled); mixStr(c.price); mixStr(c.posAgent); mixStr(c.cardType); mixBool(c.isActive)
        }

        mixInt(snapshot.profiles.size)
        snapshot.profiles.forEach { p ->
            mixStr(p.id); mixStr(p.name); mixStr(p.rateLimit); mixInt(p.sharedUsers)
            mixStr(p.validity); mixStr(p.price); mixDouble(p.priceNumber); mixDouble(p.costPrice)
            mixStr(p.sessionTimeout); mixStr(p.keepaliveTimeout); mixStr(p.uploadLimit); mixStr(p.downloadLimit)
            mixStr(p.dataLimit); mixStr(p.source); mixStr(p.comment)
        }

        mixInt(snapshot.activeUsers.size)
        snapshot.activeUsers.forEach { u ->
            mixStr(u.id); mixStr(u.user); mixStr(u.address); mixStr(u.macAddress)
            mixStr(u.uptime); mixLong(u.bytesIn); mixLong(u.bytesOut)
            mixStr(u.hostName); mixStr(u.nodeName); mixStr(u.serverName); mixStr(u.deviceModel)
        }

        mixInt(snapshot.servers.size)
        snapshot.servers.forEach { s ->
            mixStr(s.id); mixStr(s.name); mixStr(s.interfaceName); mixStr(s.addressPool)
            mixStr(s.profile); mixInt(s.addressesPerMac); mixBool(s.disabled)
        }

        mixInt(snapshot.nodes.size)
        snapshot.nodes.forEach { n ->
            mixStr(n.id); mixStr(n.name); mixStr(n.ipAddress); mixStr(n.macAddress); mixStr(n.interfaceName)
            mixStr(n.model); mixStr(n.role); mixStr(n.nodeType.name); mixStr(n.effectiveStatus.name)
            mixStr(n.parentTowerId.orEmpty()); mixStr(n.parentTowerName.orEmpty()); mixBool(n.isOnline); mixLong(n.pingMs)
            mixInt(n.connectedUsers); mixStr(n.uptime); mixDouble(n.rxSpeedKbps); mixDouble(n.txSpeedKbps)
            mixLong(n.totalBytesConsumed); mixInt(n.vlanId ?: -1); mixStr(n.parentInterface.orEmpty()); mixStr(n.firmwareVersion)
        }

        mixInt(snapshot.ipBindings.size)
        snapshot.ipBindings.forEach { b ->
            mixStr(b.id); mixStr(b.macAddress); mixStr(b.address)
            mixStr(b.type); mixStr(b.comment); mixBool(b.disabled)
        }

        return "${snapshot.ipAddress}|$h"
    }

    /**
     * Computes a stable inventory-only signature excluding high-frequency live telemetry
     * (CPU, free RAM, rx/tx rates, per-second uptime/byte ticks of online users) so idle
     * polling never triggers redundant Firestore uploads.
     */
    fun computeInventorySignature(snapshot: RouterSnapshot): String {
        var h = -3750763034362895579L
        val prime = 1099511628211L

        fun mixStr(s: String) {
            for (i in 0 until s.length) {
                h = (h xor s[i].code.toLong()) * prime
            }
            h = (h xor 0xFFL) * prime
        }

        fun mixLong(v: Long) = mixStr(v.toString())
        fun mixInt(v: Int) = mixStr(v.toString())
        fun mixDouble(v: Double) = mixStr(v.toString())
        fun mixBool(v: Boolean) {
            h = (h xor (if (v) 1L else 0L)) * prime
        }

        mixStr(snapshot.ipAddress)
        mixStr(snapshot.routerName)
        mixBool(snapshot.isDemo)
        mixStr(snapshot.resource.version)
        mixStr(snapshot.resource.boardName)
        mixStr(snapshot.resource.architecture)
        mixLong(snapshot.resource.totalMemoryBytes)

        val rb = snapshot.routerBoard
        mixStr(rb.model); mixStr(rb.serialNumber); mixStr(rb.currentFirmware); mixStr(rb.upgradeFirmware); mixBool(rb.routerboard)

        mixInt(snapshot.cards.size)
        snapshot.cards.forEach { c ->
            val usedBytesBucket = (c.bytesIn + c.bytesOut) / (10L * 1024L * 1024L)
            val hasUsage = (c.bytesIn + c.bytesOut) > 0L || (c.uptime.isNotBlank() && c.uptime != "0s")
            mixStr(c.id); mixStr(c.name); mixStr(c.password); mixStr(c.profile)
            mixBool(hasUsage); mixLong(usedBytesBucket)
            mixStr(c.limitUptime); mixLong(c.limitBytesTotal); mixStr(c.comment)
            mixBool(c.disabled); mixStr(c.price); mixStr(c.posAgent); mixStr(c.cardType); mixBool(c.isActive)
        }

        mixInt(snapshot.profiles.size)
        snapshot.profiles.forEach { p ->
            mixStr(p.id); mixStr(p.name); mixStr(p.rateLimit); mixInt(p.sharedUsers)
            mixStr(p.validity); mixStr(p.price); mixDouble(p.priceNumber); mixDouble(p.costPrice)
            mixStr(p.sessionTimeout); mixStr(p.keepaliveTimeout); mixStr(p.uploadLimit); mixStr(p.downloadLimit)
            mixStr(p.dataLimit); mixStr(p.source); mixStr(p.comment)
        }

        // Active user identity list (count + usernames sorted) without per-second byte/uptime ticks
        val activeUserNames = snapshot.activeUsers.map { it.user }.sorted()
        mixInt(activeUserNames.size)
        activeUserNames.forEach { mixStr(it) }

        mixInt(snapshot.servers.size)
        snapshot.servers.forEach { s ->
            mixStr(s.id); mixStr(s.name); mixStr(s.interfaceName); mixStr(s.addressPool)
            mixStr(s.profile); mixInt(s.addressesPerMac); mixBool(s.disabled)
        }

        mixInt(snapshot.nodes.size)
        snapshot.nodes.forEach { n ->
            mixStr(n.id); mixStr(n.name); mixStr(n.ipAddress); mixStr(n.macAddress); mixStr(n.interfaceName)
            mixStr(n.model); mixStr(n.role); mixStr(n.nodeType.name); mixStr(n.effectiveStatus.name)
            mixStr(n.parentTowerId.orEmpty()); mixStr(n.parentTowerName.orEmpty()); mixBool(n.isOnline)
            mixInt(n.vlanId ?: -1); mixStr(n.parentInterface.orEmpty()); mixStr(n.firmwareVersion)
        }

        mixInt(snapshot.ipBindings.size)
        snapshot.ipBindings.forEach { b ->
            mixStr(b.id); mixStr(b.macAddress); mixStr(b.address)
            mixStr(b.type); mixStr(b.comment); mixBool(b.disabled)
        }

        return "${snapshot.ipAddress}|inv|$h"
    }

    fun hasPersistableData(snapshot: RouterSnapshot): Boolean {
        return snapshot.cards.isNotEmpty() ||
            snapshot.activeUsers.isNotEmpty() ||
            snapshot.nodes.isNotEmpty() ||
            snapshot.profiles.isNotEmpty() ||
            snapshot.servers.isNotEmpty() ||
            snapshot.ipBindings.isNotEmpty() ||
            snapshot.resource.boardName.isNotBlank() ||
            snapshot.resource.version.isNotBlank()
    }

    fun serializeResourceJson(resource: RouterResource): String = JSONObject().apply {
        put("uptime", resource.uptime)
        put("version", resource.version)
        put("boardName", resource.boardName)
        put("cpuLoad", resource.cpuLoad)
        put("freeMemoryBytes", resource.freeMemoryBytes)
        put("totalMemoryBytes", resource.totalMemoryBytes)
        put("architecture", resource.architecture)
        put("rxSpeedKbps", resource.rxSpeedKbps)
        put("txSpeedKbps", resource.txSpeedKbps)
        put("voltage", resource.voltage)
        put("temperature", resource.temperature)
        put("cpuFrequency", resource.cpuFrequency)
        put("hddFreeBytes", resource.hddFreeBytes)
    }.toString()

    fun parseResourceJson(raw: String): RouterResource {
        if (raw.isBlank()) return RouterResource()
        val resObj = runCatching { JSONObject(raw) }.getOrNull() ?: return RouterResource()
        return RouterResource(
            uptime = resObj.optString("uptime", ""),
            version = resObj.optString("version", ""),
            boardName = resObj.optString("boardName", ""),
            cpuLoad = resObj.optInt("cpuLoad", 0),
            freeMemoryBytes = resObj.optLong("freeMemoryBytes", 0L),
            totalMemoryBytes = resObj.optLong("totalMemoryBytes", 0L),
            architecture = resObj.optString("architecture", ""),
            rxSpeedKbps = resObj.optDouble("rxSpeedKbps", 0.0),
            txSpeedKbps = resObj.optDouble("txSpeedKbps", 0.0),
            voltage = resObj.optString("voltage", ""),
            temperature = resObj.optString("temperature", ""),
            cpuFrequency = resObj.optString("cpuFrequency", ""),
            hddFreeBytes = resObj.optLong("hddFreeBytes", 0L)
        )
    }

    private const val GZIP_PREFIX = "GZ:"

    private fun compressStringGzipBase64(plain: String): String {
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.write(plain)
        }
        return GZIP_PREFIX + Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
    }

    private fun decompressIfGzip(raw: String): String {
        if (!raw.startsWith(GZIP_PREFIX)) return raw
        val compressed = Base64.decode(raw.removePrefix(GZIP_PREFIX), Base64.NO_WRAP)
        return GZIPInputStream(ByteArrayInputStream(compressed)).bufferedReader(Charsets.UTF_8).use {
            it.readText()
        }
    }

    private fun cardToCompactJsonObject(c: HotspotCard): JSONObject {
        return JSONObject().apply {
            if (c.id.isNotEmpty()) put("id", c.id)
            put("name", c.name)
            if (c.password.isNotEmpty()) put("password", c.password)
            if (c.profile.isNotEmpty()) put("profile", c.profile)
            if (c.uptime.isNotEmpty() && c.uptime != "0s") put("uptime", c.uptime)
            if (c.bytesIn != 0L) put("bytesIn", c.bytesIn)
            if (c.bytesOut != 0L) put("bytesOut", c.bytesOut)
            if (c.limitUptime.isNotEmpty()) put("limitUptime", c.limitUptime)
            if (c.limitBytesTotal != 0L) put("limitBytesTotal", c.limitBytesTotal)
            if (c.comment.isNotEmpty()) put("comment", c.comment)
            if (c.disabled) put("disabled", true)
            if (c.price.isNotEmpty()) put("price", c.price)
            if (c.posAgent.isNotEmpty()) put("posAgent", c.posAgent)
            if (c.cardType.isNotEmpty() && c.cardType != "hotspot") put("cardType", c.cardType)
            if (c.createdAtHint != 0L) put("createdAtHint", c.createdAtHint)
        }
    }

    private fun <T> serializeBoundedJsonArray(
        items: List<T>,
        maxBytes: Int,
        label: String,
        toJsonObj: (T) -> JSONObject
    ): String {
        if (items.isEmpty()) return "[]"
        fun buildJson(count: Int): String {
            val arr = JSONArray()
            for (i in 0 until count) {
                arr.put(toJsonObj(items[i]))
            }
            return arr.toString()
        }
        val full = buildJson(items.size)
        if (full.length <= maxBytes) return full
        var lo = 0
        var hi = items.size
        var best = "[]"
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val candidate = buildJson(mid)
            if (candidate.length <= maxBytes) {
                best = candidate
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        Log.w("RouterCacheManager", "$label truncated from ${items.size} to ${hi.coerceAtLeast(0)} items to stay under $maxBytes bytes")
        return best
    }

    fun compressTextIfLarge(raw: String, maxBytes: Int = 250_000, thresholdBytes: Int = 2048): String {
        if (raw.isEmpty()) return ""
        val encoded = if (raw.length > thresholdBytes) compressStringGzipBase64(raw) else raw
        return encoded.take(maxBytes)
    }

    fun decompressTextIfGzip(raw: String): String {
        if (raw.isBlank()) return ""
        return runCatching { decompressIfGzip(raw) }
            .onFailure { Log.w("RouterCacheManager", "decompressTextIfGzip failed: ${it.message}") }
            .getOrDefault(raw)
    }

    /**
     * Splits arbitrary-sized card lists (e.g. 25,000+ cards) into GZIP-compressed Firestore-safe
     * payload chunks each under [maxChunkBytes], avoiding silent data truncation on massive routers.
     */
    fun serializeCardsChunks(cards: List<HotspotCard>, maxChunkBytes: Int = 620_000): List<String> {
        if (cards.isEmpty()) return listOf("[]")
        fun encodeSlice(startIdx: Int, endExclusive: Int): String {
            val arr = JSONArray()
            for (i in startIdx until endExclusive) {
                arr.put(cardToCompactJsonObject(cards[i]))
            }
            val raw = arr.toString()
            return if (raw.length > 4096) compressStringGzipBase64(raw) else raw
        }

        val whole = encodeSlice(0, cards.size)
        if (whole.length <= maxChunkBytes) return listOf(whole)

        val chunks = mutableListOf<String>()
        var cursor = 0
        while (cursor < cards.size) {
            var lo = cursor + 1
            var hi = cards.size
            var bestEnd = cursor + 1
            var bestEncoded = encodeSlice(cursor, bestEnd)
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val candidate = encodeSlice(cursor, mid)
                if (candidate.length <= maxChunkBytes) {
                    bestEnd = mid
                    bestEncoded = candidate
                    lo = mid + 1
                } else {
                    hi = mid - 1
                }
            }
            chunks.add(bestEncoded)
            cursor = bestEnd
        }
        return chunks
    }

    fun serializeCardsJson(cards: List<HotspotCard>, maxBytes: Int = 720_000): String {
        if (cards.isEmpty()) return "[]"
        fun encodeRange(count: Int): String {
            val arr = JSONArray()
            for (i in 0 until count) {
                arr.put(cardToCompactJsonObject(cards[i]))
            }
            val raw = arr.toString()
            return if (raw.length > 4096) {
                compressStringGzipBase64(raw)
            } else {
                raw
            }
        }

        val fullEncoded = encodeRange(cards.size)
        if (fullEncoded.length <= maxBytes) return fullEncoded

        var lo = 0
        var hi = cards.size
        var best = "[]"
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val candidate = encodeRange(mid)
            if (candidate.length <= maxBytes) {
                best = candidate
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        Log.w("RouterCacheManager", "cardsJson truncated from ${cards.size} to ${hi.coerceAtLeast(0)} cards to stay under $maxBytes bytes")
        return best
    }

    fun parseCardsJson(raw: String): List<HotspotCard> {
        if (raw.isBlank()) return emptyList()
        val jsonText = runCatching { decompressIfGzip(raw) }
            .onFailure { Log.w("RouterCacheManager", "Failed to decompress cardsJson: ${it.message}") }
            .getOrNull() ?: return emptyList()
        val arr = runCatching { JSONArray(jsonText) }
            .onFailure { Log.w("RouterCacheManager", "Failed to parse cardsJson: ${it.message}") }
            .getOrNull() ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(
                    HotspotCard(
                        id = o.optString("id", ""),
                        name = o.optString("name", ""),
                        password = o.optString("password", ""),
                        profile = o.optString("profile", ""),
                        uptime = o.optString("uptime", ""),
                        bytesIn = o.optLong("bytesIn", 0L),
                        bytesOut = o.optLong("bytesOut", 0L),
                        limitUptime = o.optString("limitUptime", ""),
                        limitBytesTotal = o.optLong("limitBytesTotal", 0L),
                        comment = o.optString("comment", ""),
                        disabled = o.optBoolean("disabled", false),
                        price = o.optString("price", ""),
                        posAgent = o.optString("posAgent", ""),
                        cardType = o.optString("cardType", "hotspot"),
                        createdAtHint = o.optLong("createdAtHint", 0L)
                    )
                )
            }
        }
    }

    fun serializeProfilesJson(profiles: List<HotspotProfile>, maxBytes: Int = 115_000): String {
        return serializeBoundedJsonArray(profiles, maxBytes, "profilesJson") { p ->
            JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("sharedUsers", p.sharedUsers)
                put("rateLimit", p.rateLimit)
                put("sessionTimeout", p.sessionTimeout)
                put("keepaliveTimeout", p.keepaliveTimeout)
                put("uploadLimit", p.uploadLimit)
                put("downloadLimit", p.downloadLimit)
                put("validity", p.validity)
                put("price", p.price)
                put("dataLimit", p.dataLimit)
                put("source", p.source)
                put("comment", p.comment)
                put("priceNumber", p.priceNumber)
                put("costPrice", p.costPrice)
            }
        }
    }

    fun parseProfilesJson(raw: String): List<HotspotProfile> {
        if (raw.isBlank()) return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(
                    HotspotProfile(
                        id = o.optString("id", ""),
                        name = o.optString("name", ""),
                        sharedUsers = o.optInt("sharedUsers", 1),
                        rateLimit = o.optString("rateLimit", ""),
                        sessionTimeout = o.optString("sessionTimeout", "1d"),
                        keepaliveTimeout = o.optString("keepaliveTimeout", "5m"),
                        uploadLimit = o.optString("uploadLimit", ""),
                        downloadLimit = o.optString("downloadLimit", ""),
                        validity = o.optString("validity", ""),
                        price = o.optString("price", ""),
                        dataLimit = o.optString("dataLimit", ""),
                        source = o.optString("source", "hotspot"),
                        comment = o.optString("comment", ""),
                        priceNumber = o.optDouble("priceNumber", 0.0),
                        costPrice = o.optDouble("costPrice", 0.0)
                    )
                )
            }
        }
    }

    fun serializeNodesJson(nodes: List<NetworkNode>, maxBytes: Int = 115_000): String {
        return serializeBoundedJsonArray(nodes, maxBytes, "nodesJson") { n ->
            JSONObject().apply {
                put("id", n.id)
                put("name", n.name)
                put("ipAddress", n.ipAddress)
                put("macAddress", n.macAddress)
                put("interfaceName", n.interfaceName)
                put("model", n.model)
                put("role", n.role)
                put("nodeType", n.nodeType.name)
                put("status", n.status.name)
                put("parentTowerId", n.parentTowerId ?: "")
                put("parentTowerName", n.parentTowerName ?: "")
                put("isOnline", n.isOnline)
                put("pingMs", n.pingMs)
                put("connectedUsers", n.connectedUsers)
                put("uptime", n.uptime)
                put("rxSpeedKbps", n.rxSpeedKbps)
                put("txSpeedKbps", n.txSpeedKbps)
                put("totalBytesConsumed", n.totalBytesConsumed)
                put("signalDbm", n.signalDbm)
                put("location", n.location)
                put("cpuLoadPercent", n.cpuLoadPercent)
                put("memoryUsagePercent", n.memoryUsagePercent)
                put("temperature", n.temperature)
                put("voltage", n.voltage)
                put("frequency", n.frequency)
                put("channelWidth", n.channelWidth)
                put("ssid", n.ssid)
                put("firmwareVersion", n.firmwareVersion)
                put("vlanId", n.vlanId ?: -1)
                put("parentInterface", n.parentInterface ?: "")
                put("lastSeenTime", n.lastSeenTime)
                put("lastCheckTime", n.lastCheckTime)
            }
        }
    }

    fun parseNodesJson(raw: String): List<NetworkNode> {
        if (raw.isBlank()) return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val nType = runCatching { NetworkNodeType.valueOf(o.optString("nodeType")) }.getOrDefault(NetworkNodeType.DISTRIBUTION)
                val isOn = o.optBoolean("isOnline", true)
                val nStatus = runCatching { NodeStatus.valueOf(o.optString("status")) }.getOrDefault(if (isOn) NodeStatus.ACTIVE else NodeStatus.OFFLINE)
                add(
                    NetworkNode(
                        id = o.optString("id", ""),
                        name = o.optString("name", ""),
                        ipAddress = o.optString("ipAddress", ""),
                        macAddress = o.optString("macAddress", ""),
                        interfaceName = o.optString("interfaceName", ""),
                        model = o.optString("model", ""),
                        role = o.optString("role", ""),
                        nodeType = nType,
                        status = nStatus,
                        parentTowerId = o.optString("parentTowerId", "").ifBlank { null },
                        parentTowerName = o.optString("parentTowerName", "").ifBlank { null },
                        isOnline = isOn,
                        pingMs = o.optLong("pingMs", 0L),
                        connectedUsers = o.optInt("connectedUsers", 0),
                        uptime = o.optString("uptime", ""),
                        rxSpeedKbps = o.optDouble("rxSpeedKbps", 0.0),
                        txSpeedKbps = o.optDouble("txSpeedKbps", 0.0),
                        totalBytesConsumed = o.optLong("totalBytesConsumed", 0L),
                        signalDbm = o.optString("signalDbm", ""),
                        location = o.optString("location", ""),
                        cpuLoadPercent = o.optInt("cpuLoadPercent", 0),
                        memoryUsagePercent = o.optInt("memoryUsagePercent", 0),
                        temperature = o.optString("temperature", ""),
                        voltage = o.optString("voltage", ""),
                        frequency = o.optString("frequency", ""),
                        channelWidth = o.optString("channelWidth", ""),
                        ssid = o.optString("ssid", ""),
                        firmwareVersion = o.optString("firmwareVersion", ""),
                        vlanId = o.optInt("vlanId", -1).takeIf { it > 0 },
                        parentInterface = o.optString("parentInterface", "").ifBlank { null },
                        lastSeenTime = o.optLong("lastSeenTime", 0L),
                        lastCheckTime = o.optLong("lastCheckTime", 0L)
                    )
                )
            }
        }
    }

    fun serializeServersJson(servers: List<HotspotServerInfo>, maxBytes: Int = 55_000): String {
        return serializeBoundedJsonArray(servers, maxBytes, "serversJson") { s ->
            JSONObject().apply {
                put("id", s.id)
                put("name", s.name)
                put("interfaceName", s.interfaceName)
                put("profile", s.profile)
                put("addressPool", s.addressPool)
                put("addressesPerMac", s.addressesPerMac)
                put("disabled", s.disabled)
            }
        }
    }

    fun parseServersJson(raw: String): List<HotspotServerInfo> {
        if (raw.isBlank()) return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(
                    HotspotServerInfo(
                        id = o.optString("id", ""),
                        name = o.optString("name", ""),
                        interfaceName = o.optString("interfaceName", ""),
                        profile = o.optString("profile", ""),
                        addressPool = o.optString("addressPool", ""),
                        addressesPerMac = o.optInt("addressesPerMac", 1),
                        disabled = o.optBoolean("disabled", false)
                    )
                )
            }
        }
    }

    fun serializePackageBreakdownJson(items: List<MonthlyPackageSales>): String {
        if (items.isEmpty()) return ""
        val arr = JSONArray()
        for (pkg in items.take(50)) {
            arr.put(JSONObject().apply {
                put("packageName", pkg.packageName)
                put("cardsSold", pkg.cardsSold)
                put("totalRevenue", pkg.totalRevenue)
                put("netProfit", pkg.netProfit)
                put("sharePercentage", pkg.sharePercentage.toDouble())
            })
        }
        return arr.toString()
    }

    fun parsePackageBreakdownJson(raw: String): List<MonthlyPackageSales> {
        if (raw.isBlank()) return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("packageName", "").trim()
                if (name.isEmpty()) continue
                add(
                    MonthlyPackageSales(
                        packageName = name,
                        cardsSold = o.optInt("cardsSold", 0).coerceAtLeast(0),
                        totalRevenue = o.optDouble("totalRevenue", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                        netProfit = o.optDouble("netProfit", 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                        sharePercentage = o.optDouble("sharePercentage", 0.0).toFloat().coerceIn(0f, 100f)
                    )
                )
            }
        }
    }
}


