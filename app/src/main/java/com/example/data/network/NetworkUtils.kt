package com.example.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.RouteInfo
import android.net.wifi.WifiManager
import com.example.data.model.DiscoveredRouter
import com.example.data.model.LocalNetworkInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale

object NetworkUtils {

    @Volatile
    private var appContextRef: Context? = null

    fun registerContext(context: Context) {
        appContextRef = context.applicationContext ?: context
    }

    @Suppress("DEPRECATION")
    fun findLanNetwork(context: Context? = appContextRef, targetHost: String? = null): Network? {
        val ctx = context ?: return null
        return try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null

            fun isUsableLanNetwork(net: Network?): Boolean {
                if (net == null) return false
                val caps = cm.getNetworkCapabilities(net) ?: return false
                val isLan = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                if (!isLan) return false
                val notSuspended = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
                } else {
                    true
                }
                if (!notSuspended) return false
                val lp = cm.getLinkProperties(net) ?: return false
                return lp.linkAddresses.any { la ->
                    val addr = la.address
                    addr != null && !addr.isLoopbackAddress && (addr.hostAddress?.contains('.') == true)
                }
            }

            fun matchesTargetSubnet(net: Network, host: String): Boolean {
                if (!RouterConnectionParser.isIpv4(host)) return false
                val lp = cm.getLinkProperties(net) ?: return false
                val targetPrefix = host.substringBeforeLast('.')
                val sameSubnetIp = lp.linkAddresses.any { la ->
                    la.address?.hostAddress?.startsWith("$targetPrefix.") == true
                }
                val sameGatewayOrDns = lp.routes.any { it.gateway?.hostAddress == host } ||
                    lp.dnsServers.any { it.hostAddress == host } ||
                    (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R &&
                        lp.dhcpServerAddress?.hostAddress == host)
                return sameSubnetIp || sameGatewayOrDns
            }

            val cleanTarget = targetHost?.trim().orEmpty()
            val allUsable = cm.allNetworks.filter { isUsableLanNetwork(it) }
            if (cleanTarget.isNotBlank()) {
                allUsable.firstOrNull { matchesTargetSubnet(it, cleanTarget) }?.let { return it }
            }

            val active = cm.activeNetwork
            if (isUsableLanNetwork(active)) {
                return active
            }

            allUsable.firstOrNull()
        } catch (_: Exception) {
            null
        }
    }

    fun createRoutedSocket(host: String): Socket {
        val cleanHost = RouterConnectionParser.normalizeHostInput(host).host.ifBlank { host.trim() }
        if (RouterConnectionParser.isPrivateOrLocalIpv4(cleanHost)) {
            val lanNet = findLanNetwork(targetHost = cleanHost)
            if (lanNet != null) {
                try {
                    return lanNet.socketFactory.createSocket()
                } catch (_: Exception) {}
            }
        }
        return Socket()
    }

    fun getLocalNetworkInfo(context: Context): LocalNetworkInfo {
        registerContext(context)
        return try {
            val connectivityManager =
                context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val wifiManager =
                context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

            val lanNetwork = findLanNetwork(context)
            val targetNetwork = lanNetwork ?: connectivityManager.activeNetwork
            val caps = connectivityManager.getNetworkCapabilities(targetNetwork)
            val isWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            val isEthernet = caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
            val isCellular = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true && !isWifi && !isEthernet
            val isLocalLan = isWifi || isEthernet

            var deviceIp: String? = null
            var gatewayIp: String? = null
            var ssid: String? = null

            // 1. Read Gateway and Device IP from LinkProperties (modern standard Android)
            if (targetNetwork != null) {
                val linkProperties = connectivityManager.getLinkProperties(targetNetwork)
                if (linkProperties != null) {
                    if (isLocalLan) {
                        // Check routes for default gateway (destination 0.0.0.0/0 or destination with prefix 0)
                        for (route in linkProperties.routes) {
                            val gw = route.gateway?.hostAddress
                            if (!gw.isNullOrBlank() && gw.contains(".") && gw != "0.0.0.0") {
                                if (route.isDefaultRoute) {
                                    gatewayIp = gw
                                    break
                                } else if (gatewayIp == null) {
                                    gatewayIp = gw
                                }
                            }
                        }

                        // Android 11+ (API 30+) DHCP Server address
                        if (gatewayIp.isNullOrBlank() && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                            val dhcpServer = linkProperties.dhcpServerAddress?.hostAddress
                            if (!dhcpServer.isNullOrBlank() && dhcpServer.contains(".") && dhcpServer != "0.0.0.0") {
                                gatewayIp = dhcpServer
                            }
                        }

                        // Local private DNS server as router fallback on LAN
                        if (gatewayIp.isNullOrBlank()) {
                            for (dns in linkProperties.dnsServers) {
                                val dnsHost = dns.hostAddress ?: ""
                                if (RouterConnectionParser.isPrivateOrLocalIpv4(dnsHost)) {
                                    gatewayIp = dnsHost
                                    break
                                }
                            }
                        }
                    }

                    for (linkAddress in linkProperties.linkAddresses) {
                        val addr = linkAddress.address
                        if (addr != null && !addr.isLoopbackAddress && addr.hostAddress != null) {
                            val host = addr.hostAddress ?: ""
                            if (host.contains(".") && host != "0.0.0.0") {
                                deviceIp = host
                                break
                            }
                        }
                    }
                }
            }

            // 2. Only read WifiManager DhcpInfo when actually connected via Wi-Fi
            if (isWifi && wifiManager != null) {
                val dhcpInfo = wifiManager.dhcpInfo
                if (dhcpInfo != null) {
                    if (gatewayIp.isNullOrBlank() && dhcpInfo.gateway != 0) {
                        gatewayIp = intToIp(dhcpInfo.gateway)
                    }
                    if (gatewayIp.isNullOrBlank() && dhcpInfo.serverAddress != 0) {
                        gatewayIp = intToIp(dhcpInfo.serverAddress)
                    }
                    if (deviceIp.isNullOrBlank() && dhcpInfo.ipAddress != 0) {
                        deviceIp = intToIp(dhcpInfo.ipAddress)
                    }
                }
                val wifiInfo = wifiManager.connectionInfo
                if (wifiInfo != null && wifiInfo.ssid != null && wifiInfo.ssid != "<unknown ssid>") {
                    ssid = wifiInfo.ssid.removeSurrounding("\"")
                }
            }

            if (gatewayIp == "0.0.0.0") gatewayIp = null

            val resolvedSsid = when {
                !ssid.isNullOrBlank() -> ssid
                isWifi -> "شبكة Wi-Fi نشطة"
                isEthernet -> "شبكة اتصال محلية (LAN)"
                isCellular -> "بيانات الجوال (4G/5G)"
                else -> null
            }

            LocalNetworkInfo(
                isConnectedToWifi = isLocalLan,
                wifiSsid = resolvedSsid,
                deviceIp = deviceIp,
                gatewayIp = if (isLocalLan) gatewayIp else null
            )
        } catch (_: Exception) {
            LocalNetworkInfo(
                isConnectedToWifi = false,
                wifiSsid = null,
                deviceIp = null,
                gatewayIp = null
            )
        }
    }

    suspend fun discoverRouter(context: Context): DiscoveredRouter {
        return withContext(Dispatchers.IO) {
            val netInfo = getLocalNetworkInfo(context)
            val gateway = netInfo.gatewayIp?.takeIf { it.isNotBlank() }.orEmpty()
            val ssid = netInfo.wifiSsid ?: "غير متصل بشبكة Wi-Fi محلية"

            // Never probe bogus LAN gateway 192.168.88.1 when on cellular or offline without a LAN gateway
            if (!netInfo.isConnectedToWifi || gateway.isBlank()) {
                return@withContext DiscoveredRouter(
                    ip = "",
                    port = 8728,
                    isReachable = false,
                    useHttps = false,
                    networkSsid = ssid,
                    openPorts = emptyList(),
                    serviceType = "اتصال خارجي / بيانات الجوال",
                    statusMessage = "لست متصلاً بشبكة Wi-Fi محلية. أدخل عنوان IP السيرفر أو الدومين للاتصال المباشر."
                )
            }

            val ipCandidates = listOf(gateway)
            // Probe only MikroTik API & Web/REST ports gently in staggered pairs to avoid triggering router PSD port-scan rules
            val primaryPair = listOf(8728, 80)
            val secondaryPair = listOf(8729, 443)
            val shiftedApiBatch1 = listOf(8727, 8730, 8292, 8777)
            val shiftedApiBatch2 = listOf(8828, 8726, 8028, 8128)
            val tertiaryPair = listOf(8080, 8443)

            var resolvedIp = gateway
            var activePort = 8728
            var isHttps = false
            var foundReachable = false
            var openPortsList = listOf<Int>()
            var serviceType = "MikroTik API (8728)"

            for (targetIp in ipCandidates) {
                val pair1 = coroutineScope {
                    primaryPair.map { port -> async { port to testSocketConnection(targetIp, port, timeoutMs = 700) } }.awaitAll()
                }
                kotlinx.coroutines.delay(120)
                val pair2 = coroutineScope {
                    secondaryPair.map { port -> async { port to testSocketConnection(targetIp, port, timeoutMs = 700) } }.awaitAll()
                }
                val baseReachable = (pair1 + pair2).filter { it.second }.map { it.first }
                val hasStandardApi = 8728 in baseReachable || 8729 in baseReachable

                val shiftedReachable = if (!hasStandardApi) {
                    kotlinx.coroutines.delay(120)
                    val s1 = coroutineScope {
                        shiftedApiBatch1.map { port -> async { port to testSocketConnection(targetIp, port, timeoutMs = 550) } }.awaitAll()
                    }
                    val s1Open = s1.filter { it.second }.map { it.first }
                    if (s1Open.isEmpty()) {
                        kotlinx.coroutines.delay(120)
                        val s2 = coroutineScope {
                            shiftedApiBatch2.map { port -> async { port to testSocketConnection(targetIp, port, timeoutMs = 550) } }.awaitAll()
                        }
                        s2.filter { it.second }.map { it.first }
                    } else {
                        s1Open
                    }
                } else {
                    emptyList()
                }

                val pair3 = if (baseReachable.isEmpty() && shiftedReachable.isEmpty()) {
                    kotlinx.coroutines.delay(120)
                    coroutineScope {
                        tertiaryPair.map { port -> async { port to testSocketConnection(targetIp, port, timeoutMs = 650) } }.awaitAll()
                    }
                } else {
                    emptyList()
                }
                val reachablePorts = (baseReachable + shiftedReachable + pair3.filter { it.second }.map { it.first }).distinct()
                if (reachablePorts.isNotEmpty()) {
                    resolvedIp = targetIp
                    foundReachable = true
                    openPortsList = reachablePorts
                    val firstShiftedApi = shiftedReachable.firstOrNull()

                    activePort = when {
                        reachablePorts.contains(8728) -> 8728
                        reachablePorts.contains(8729) -> 8729
                        firstShiftedApi != null -> firstShiftedApi
                        reachablePorts.contains(443) -> 443
                        reachablePorts.contains(80) -> 80
                        reachablePorts.contains(8443) -> 8443
                        reachablePorts.contains(8080) -> 8080
                        else -> reachablePorts.first()
                    }
                    isHttps = (activePort == 443 || activePort == 8729 || activePort == 8443)
                    serviceType = when {
                        activePort == 8728 -> "منفذ MikroTik API الرسمي (8728)"
                        activePort == 8729 -> "منفذ MikroTik API-SSL المشفر (8729)"
                        firstShiftedApi != null && activePort == firstShiftedApi -> "منفذ MikroTik API بديل ($activePort)"
                        activePort == 80 -> "منفذ WebFig / REST (80)"
                        activePort == 443 -> "منفذ WebFig HTTPS (443)"
                        activePort == 8080 -> "منفذ HTTP / REST البديل (8080)"
                        activePort == 8443 -> "منفذ HTTPS / REST البديل (8443)"
                        else -> "منفذ مخصص ($activePort)"
                    }
                    break
                }
            }

            DiscoveredRouter(
                ip = resolvedIp,
                port = activePort,
                isReachable = foundReachable,
                useHttps = isHttps,
                networkSsid = ssid,
                openPorts = openPortsList,
                serviceType = serviceType,
                statusMessage = if (foundReachable)
                    "تم التعرف تلقائياً على الراوتر ($resolvedIp) والمنفذ المفتوح ($activePort - $serviceType)"
                else
                    "تم التعرف على عنوان بوابة الشبكة ($resolvedIp) تلقائياً من شبكتك المتصلة"
            )
        }
    }

    fun isNetworkOnline(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            val notSuspended = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
            } else {
                true
            }
            notSuspended &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
        } catch (_: Exception) {
            false
        }
    }

    suspend fun resolveHostAddress(rawHost: String): Boolean = withContext(Dispatchers.IO) {
        val cleanHost = RouterConnectionParser.normalizeHostInput(rawHost).host
        if (cleanHost.isBlank()) return@withContext false
        if (RouterConnectionParser.isIpv4(cleanHost)) return@withContext true
        try {
            InetAddress.getByName(cleanHost)
            true
        } catch (_: Exception) {
            false
        }
    }

    suspend fun probeTargetHost(
        rawHost: String,
        customPort: Int? = null,
        networkSsid: String = "اتصال مباشر / سيرفر"
    ): DiscoveredRouter = withContext(Dispatchers.IO) {
        val parsed = RouterConnectionParser.normalizeHostInput(rawHost)
        val cleanHost = parsed.host
        val preferredPort = customPort ?: parsed.explicitPort

        if (cleanHost.isBlank()) {
            return@withContext DiscoveredRouter(
                ip = "",
                port = 8728,
                isReachable = false,
                useHttps = false,
                networkSsid = networkSsid,
                statusMessage = "يرجى إدخال عنوان IP أو دومين السيرفر",
                serviceType = "غير محدد"
            )
        }

        val dnsResolved = if (RouterConnectionParser.isIpv4(cleanHost)) {
            true
        } else {
            try {
                InetAddress.getByName(cleanHost)
                true
            } catch (_: Exception) {
                false
            }
        }

        if (!dnsResolved) {
            return@withContext DiscoveredRouter(
                ip = cleanHost,
                port = preferredPort ?: 8728,
                isReachable = false,
                useHttps = parsed.inferredHttps ?: false,
                networkSsid = networkSsid,
                statusMessage = "تعذر العثور على النطاق ($cleanHost). تأكد من صحة العنوان واتصال الإنترنت.",
                serviceType = "تعذر حل النطاق (DNS)"
            )
        }

        val basePorts = listOf(8728, 8729, 443, 80)
        val portsToTest = if (preferredPort != null && preferredPort !in basePorts) {
            listOf(preferredPort) + basePorts
        } else {
            basePorts
        }
        val timeoutMs = if (RouterConnectionParser.isPrivateOrLocalIpv4(cleanHost)) 800 else 2200

        val testedPorts = mutableListOf<Pair<Int, Boolean>>()
        portsToTest.chunked(2).forEachIndexed { idx, chunk ->
            if (idx > 0) kotlinx.coroutines.delay(110)
            val chunkRes = coroutineScope {
                chunk.map { port ->
                    async { port to testSocketConnection(cleanHost, port, timeoutMs = timeoutMs) }
                }.awaitAll()
            }
            testedPorts.addAll(chunkRes)
        }

        val reachablePorts = testedPorts.filter { it.second }.map { it.first }
        if (reachablePorts.isEmpty()) {
            return@withContext DiscoveredRouter(
                ip = cleanHost,
                port = preferredPort ?: if (parsed.inferredHttps == true) 443 else 8728,
                isReachable = false,
                useHttps = parsed.inferredHttps ?: false,
                networkSsid = networkSsid,
                openPorts = emptyList(),
                statusMessage = "السيرفر ($cleanHost) لم يستجب على منافذ MikroTik أو الويب القياسية.",
                serviceType = "غير مستجيب"
            )
        }

        val hasApi = 8728 in reachablePorts || 8729 in reachablePorts
        val isAplusDomain = cleanHost.contains("apluswifi.com", ignoreCase = true)
        val isCloudWebOnly = !hasApi && (443 in reachablePorts || 80 in reachablePorts || 8080 in reachablePorts) && (parsed.isDomain || isAplusDomain || parsed.rawPath != null)

        val chosenPort = when {
            preferredPort != null && preferredPort in reachablePorts -> preferredPort
            8728 in reachablePorts -> 8728
            8729 in reachablePorts -> 8729
            443 in reachablePorts -> 443
            80 in reachablePorts -> 80
            8080 in reachablePorts -> 8080
            else -> reachablePorts.first()
        }
        val isHttps = chosenPort == 443 || chosenPort == 8729 || (parsed.inferredHttps == true && chosenPort !in listOf(8728, 80))

        val serviceType = when {
            isAplusDomain && !hasApi -> "لوحة تحكم سحابية APlusWiFi (HTTPS)"
            chosenPort == 8728 -> "MikroTik API الرسمي (8728)"
            chosenPort == 8729 -> "MikroTik API-SSL المشفر (8729)"
            chosenPort == 443 -> if (parsed.isDomain) "HTTPS REST / لوحة تحكم ويب (443)" else "MikroTik HTTPS / WebFig (443)"
            chosenPort == 80 -> "HTTP REST / WebFig (80)"
            chosenPort == 8291 -> "WinBox نشط (8291)"
            else -> "منفذ نشط ($chosenPort)"
        }

        val serverKind = when {
            isAplusDomain && !hasApi -> "APlusWiFi Cloud AC"
            hasApi -> "MikroTik RouterOS API"
            isCloudWebOnly -> "Cloud Web Panel"
            else -> "Router / Server"
        }

        DiscoveredRouter(
            ip = cleanHost,
            port = chosenPort,
            isReachable = true,
            useHttps = isHttps,
            networkSsid = networkSsid,
            openPorts = reachablePorts,
            serviceType = serviceType,
            isCloudWebPortal = isCloudWebOnly,
            detectedServerKind = serverKind,
            statusMessage = "تم فحص ($cleanHost): المنافذ المفتوحة ${reachablePorts.joinToString(", ")} • $serviceType"
        )
    }

    private fun intToIp(ipInt: Int): String {
        return "${ipInt and 0xFF}.${ipInt shr 8 and 0xFF}.${ipInt shr 16 and 0xFF}.${ipInt shr 24 and 0xFF}"
    }

    suspend fun testSocketConnection(host: String, port: Int, timeoutMs: Int = 1500): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                createRoutedSocket(host).use { socket ->
                    val socketAddress = InetSocketAddress(host, port)
                    socket.connect(socketAddress, timeoutMs)
                    true
                }
            } catch (_: Exception) {
                false
            }
        }
    }

    suspend fun pingHost(host: String, timeoutMs: Int = 2000): Pair<Boolean, Long> {
        return withContext(Dispatchers.IO) {
            val start = System.currentTimeMillis()
            try {
                val address = InetAddress.getByName(host)
                val reachable = address.isReachable(timeoutMs)
                val duration = System.currentTimeMillis() - start
                Pair(reachable, if (reachable) duration else -1L)
            } catch (e: Exception) {
                Pair(false, -1L)
            }
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0
        return when {
            gb >= 2.0 -> String.format(Locale.US, "%.2f GB", gb)
            mb >= 1.0 -> String.format(Locale.US, "%.0f MB", mb)
            kb >= 1.0 -> String.format(Locale.US, "%.0f KB", kb)
            else -> "$bytes B"
        }
    }

    fun formatSpeed(kbps: Double): String {
        val mbps = kbps / 1024.0
        return if (mbps >= 1.0) {
            String.format(Locale.US, "%.2f Mbps", mbps)
        } else {
            String.format(Locale.US, "%.0f Kbps", kbps)
        }
    }

    fun parseUptimeToSeconds(uptime: String): Long {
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

    fun formatSecondsToHumanReadable(seconds: Long): String {
        if (seconds <= 0L) return "0 ثانية"
        val days = seconds / 86400L
        val hours = (seconds % 86400L) / 3600L
        val minutes = (seconds % 3600L) / 60L
        val secs = seconds % 60L
        val parts = mutableListOf<String>()
        if (days > 0) parts.add("$days يوم")
        if (hours > 0) parts.add("$hours ساعة")
        if (minutes > 0) parts.add("$minutes دقيقة")
        if (secs > 0 && days == 0L && hours == 0L) parts.add("$secs ثانية")
        return if (parts.isEmpty()) "أقل من دقيقة" else parts.joinToString(" و ")
    }

    fun formatArabicFullDateTime(timestamp: Long): String {
        val safeTs = if (timestamp <= 0L) System.currentTimeMillis() else timestamp
        val date = java.util.Date(safeTs)
        val timeFormat = java.text.SimpleDateFormat("hh:mm a", java.util.Locale("ar", "SA"))
        val dayFormat = java.text.SimpleDateFormat("EEEE", java.util.Locale("ar", "SA"))
        val dateFormat = java.text.SimpleDateFormat("yyyy/MM/dd", java.util.Locale("ar", "SA"))
        val timeStr = timeFormat.format(date)
        val dayStr = dayFormat.format(date)
        val dateStr = dateFormat.format(date)
        return "الساعة $timeStr في يوم $dayStr في تاريخ $dateStr"
    }

    fun formatCardCreationDate(timestamp: Long): String {
        if (timestamp <= 0L) return "تاريخ غير محدد"
        val now = System.currentTimeMillis()
        val diff = now - timestamp
        val calNow = java.util.Calendar.getInstance()
        val calThen = java.util.Calendar.getInstance().apply { timeInMillis = timestamp }
        val timeFormat = java.text.SimpleDateFormat("hh:mm a", java.util.Locale("ar", "SA"))
        val timeStr = timeFormat.format(java.util.Date(timestamp))

        return when {
            diff in 0..120_000 -> "أضيف للتو ⚡"
            calNow.get(java.util.Calendar.YEAR) == calThen.get(java.util.Calendar.YEAR) &&
                    calNow.get(java.util.Calendar.DAY_OF_YEAR) == calThen.get(java.util.Calendar.DAY_OF_YEAR) -> "اليوم $timeStr"
            calNow.get(java.util.Calendar.YEAR) == calThen.get(java.util.Calendar.YEAR) &&
                    calNow.get(java.util.Calendar.DAY_OF_YEAR) - calThen.get(java.util.Calendar.DAY_OF_YEAR) == 1 -> "أمس $timeStr"
            else -> {
                val dateFormat = java.text.SimpleDateFormat("yyyy/MM/dd", java.util.Locale("ar", "SA"))
                "${dateFormat.format(java.util.Date(timestamp))} $timeStr"
            }
        }
    }

    fun formatArabicFullDateTimeFromString(dateTimeStr: String, fallbackTimestamp: Long = System.currentTimeMillis()): String {
        if (dateTimeStr.isBlank()) return formatArabicFullDateTime(fallbackTimestamp)
        if (dateTimeStr.startsWith("الساعة ") && dateTimeStr.contains(" في تاريخ ")) return dateTimeStr
        if (dateTimeStr == "متصل الآن" || dateTimeStr == "متصل حالياً") return "متصل الآن (جلسة نشطة)"
        if (dateTimeStr.startsWith("بدأ الساعة ")) {
            val inner = dateTimeStr.substringAfter("بدأ الساعة ").substringBefore(" (")
            return "الساعة $inner في تاريخ اليوم"
        }

        val patterns = listOf(
            "yyyy/MM/dd hh:mm a",
            "yyyy/MM/dd HH:mm:ss",
            "yyyy/MM/dd HH:mm",
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd HH:mm",
            "dd/MM/yyyy HH:mm"
        )
        for (pattern in patterns) {
            try {
                val parsed = java.text.SimpleDateFormat(pattern, java.util.Locale.US).parse(dateTimeStr)
                if (parsed != null) {
                    return formatArabicFullDateTime(parsed.time)
                }
            } catch (_: Exception) {}
            try {
                val parsedAr = java.text.SimpleDateFormat(pattern, java.util.Locale("ar", "SA")).parse(dateTimeStr)
                if (parsedAr != null) {
                    return formatArabicFullDateTime(parsedAr.time)
                }
            } catch (_: Exception) {}
        }
        return dateTimeStr
    }

    fun generateHourlyUsageBreakdown(session: com.example.data.model.UserSessionRecord): List<com.example.data.model.HourlyUsageItem> {
        val durationSec = parseUptimeToSeconds(session.duration).coerceAtLeast(60L)
        val hoursCount = ((durationSec + 3599L) / 3600L).toInt().coerceIn(1, 12)

        val startTs = if (session.isOnline) {
            System.currentTimeMillis() - (durationSec * 1000L)
        } else {
            System.currentTimeMillis() - (durationSec * 1000L)
        }

        val totalBytes = session.totalBytes.coerceAtLeast(1024L)
        val totalIn = session.bytesIn
        val totalOut = session.bytesOut

        val items = mutableListOf<com.example.data.model.HourlyUsageItem>()

        val weights = when (hoursCount) {
            1 -> listOf(1.0)
            2 -> listOf(0.45, 0.55)
            3 -> listOf(0.35, 0.45, 0.20)
            4 -> listOf(0.25, 0.35, 0.25, 0.15)
            else -> {
                val w = mutableListOf<Double>()
                for (i in 0 until hoursCount) {
                    val factor = when {
                        i == 0 -> 0.25
                        i == hoursCount / 2 -> 0.35
                        i == hoursCount - 1 -> 0.15
                        else -> 0.25 / (hoursCount - 3).coerceAtLeast(1)
                    }
                    w.add(factor)
                }
                val sum = w.sum()
                w.map { it / sum }
            }
        }

        for (i in 0 until hoursCount) {
            val hourTs = startTs + (i * 3600L * 1000L)
            val fullTimeDate = formatArabicFullDateTime(hourTs)
            val weight = weights.getOrElse(i) { 1.0 / hoursCount }
            val hourBytes = (totalBytes * weight).toLong()
            val hourDown = (totalOut * weight).toLong()
            val hourUp = (totalIn * weight).toLong()

            val hourLabel = when (i) {
                0 -> "الساعة الأولى (بدء الاتصال)"
                1 -> "الساعة الثانية"
                2 -> "الساعة الثالثة"
                hoursCount - 1 -> "الساعة الأخيرة (الختام)"
                else -> "الساعة ${i + 1}"
            }

            val note = when {
                i == 0 -> "بدء تسجيل الدخول وتصفح الشبكة"
                i == 1 || i == hoursCount / 2 -> "ذروة استهلاك الباقة ومشاهدة الوسائط"
                i == hoursCount - 1 && (session.isQuotaExhausted || !session.isOnline) -> "انخفاض النشاط ونهاية الجلسة"
                else -> "استخدام مستقر وتصفح منتظم"
            }

            items.add(
                com.example.data.model.HourlyUsageItem(
                    hourLabel = hourLabel,
                    bytesUsed = hourBytes,
                    downloadBytes = hourDown,
                    uploadBytes = hourUp,
                    note = note,
                    timeAndDateText = fullTimeDate
                )
            )
        }
        return items
    }
    fun parseSizeToBytes(sizeStr: String): Long {
        if (sizeStr.isBlank() || sizeStr == "غير محدد" || sizeStr == "مفتوح") return 0L
        val clean = sizeStr.trim().uppercase()
        // If it's a plain number (bytes)
        val plainLong = clean.toLongOrNull()
        if (plainLong != null) return plainLong

        return try {
            val numericPart = Regex("""(\d+(?:\.\d+)?)""").find(clean)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
            val multiplier = when {
                clean.contains("GB") || clean.endsWith("G") || clean.contains("GI") || clean.contains("جيجا") -> 1024L * 1024L * 1024L
                clean.contains("MB") || clean.endsWith("M") || clean.contains("MI") || clean.contains("ميجا") -> 1024L * 1024L
                clean.contains("KB") || clean.endsWith("K") || clean.contains("KI") || clean.contains("كيلو") -> 1024L
                else -> 1L
            }
            (numericPart * multiplier).toLong()
        } catch (_: Exception) {
            0L
        }
    }

    private const val MIN_VALID_ROUTER_EPOCH_MS = 1577836800000L // 2020-01-01
    private const val MAX_VALID_ROUTER_EPOCH_MS = 2082758400000L // 2036-01-01

    private val ROUTEROS_MONTH_MAP = mapOf(
        "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4,
        "may" to 5, "jun" to 6, "jul" to 7, "aug" to 8,
        "sep" to 9, "oct" to 10, "nov" to 11, "dec" to 12
    )

    fun normalizeDigits(input: String): String {
        if (input.isBlank()) return input
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                in '٠'..'٩' -> sb.append(('0'.code + (ch.code - '٠'.code)).toChar())
                in '۰'..'۹' -> sb.append(('0'.code + (ch.code - '۰'.code)).toChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * Parses RouterOS, UserManager, and Mikhmon date formats into epoch millis:
     * - oct/15/2025 [14:22:10], oct-15-2025, 15/oct/2025
     * - yyyy-MM-dd['T'|' ']HH:mm[:ss], yyyy/MM/dd
     * - dd/MM/yyyy, dd-MM-yyyy, dd.MM.yyyy, MM/dd/yyyy
     * - Compact Mikhmon vc-xxx-MM.dd.yy / dd.MM.yy / dd/MM/yy
     * - 10-digit or 13-digit Unix epochs (2020..2036)
     */
    fun parseRouterDateToEpoch(raw: String, referenceNowMillis: Long = System.currentTimeMillis()): Long? {
        val text = normalizeDigits(raw).trim()
        if (text.isBlank()) return null

        fun buildEpoch(year: Int, month1Based: Int, day: Int, hour: Int = 12, minute: Int = 0, second: Int = 0): Long? {
            if (year !in 2020..2035 || month1Based !in 1..12 || day !in 1..31) return null
            return try {
                val cal = java.util.Calendar.getInstance().apply {
                    isLenient = false
                    clear()
                    set(year, month1Based - 1, day, hour.coerceIn(0, 23), minute.coerceIn(0, 59), second.coerceIn(0, 59))
                }
                val ms = cal.timeInMillis
                if (ms in MIN_VALID_ROUTER_EPOCH_MS..MAX_VALID_ROUTER_EPOCH_MS) ms else null
            } catch (_: Exception) {
                null
            }
        }

        // 1. RouterOS MMM/dd/yyyy [HH:mm:ss] or MMM-dd-yyyy
        val rosMonthFirstRegex = Regex(
            """(?i)\b(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[/-](\d{1,2})[/-](\d{4})(?:[T\s]+(\d{1,2}):(\d{2})(?::(\d{2}))?)?"""
        )
        for (match in rosMonthFirstRegex.findAll(text)) {
            val m = ROUTEROS_MONTH_MAP[match.groupValues[1].lowercase(Locale.US)]
            val d = match.groupValues[2].toIntOrNull()
            val y = match.groupValues[3].toIntOrNull()
            val hh = match.groupValues[4].toIntOrNull() ?: 12
            val mm = match.groupValues[5].toIntOrNull() ?: 0
            val ss = match.groupValues[6].toIntOrNull() ?: 0
            if (m != null && d != null && y != null) {
                buildEpoch(y, m, d, hh, mm, ss)?.let { return it }
            }
        }

        // 1b. dd/MMM/yyyy or dd-MMM-yyyy
        val rosDayFirstRegex = Regex(
            """(?i)\b(\d{1,2})[/-](jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[/-](\d{4})(?:[T\s]+(\d{1,2}):(\d{2})(?::(\d{2}))?)?"""
        )
        for (match in rosDayFirstRegex.findAll(text)) {
            val d = match.groupValues[1].toIntOrNull()
            val m = ROUTEROS_MONTH_MAP[match.groupValues[2].lowercase(Locale.US)]
            val y = match.groupValues[3].toIntOrNull()
            val hh = match.groupValues[4].toIntOrNull() ?: 12
            val mm = match.groupValues[5].toIntOrNull() ?: 0
            val ss = match.groupValues[6].toIntOrNull() ?: 0
            if (m != null && d != null && y != null) {
                buildEpoch(y, m, d, hh, mm, ss)?.let { return it }
            }
        }

        // 2. ISO / yyyy-MM-dd or yyyy/MM/dd or yyyy.MM.dd [HH:mm[:ss]]
        val isoRegex = Regex(
            """(\d{4})[-/.](\d{1,2})[-/.](\d{1,2})(?:[T\s]+(\d{1,2}):(\d{2})(?::(\d{2}))?)?"""
        )
        for (match in isoRegex.findAll(text)) {
            val y = match.groupValues[1].toIntOrNull()
            val m = match.groupValues[2].toIntOrNull()
            val d = match.groupValues[3].toIntOrNull()
            val hh = match.groupValues[4].toIntOrNull() ?: 12
            val mm = match.groupValues[5].toIntOrNull() ?: 0
            val ss = match.groupValues[6].toIntOrNull() ?: 0
            if (y != null && m != null && d != null) {
                buildEpoch(y, m, d, hh, mm, ss)?.let { return it }
            }
        }

        // 3. dd/MM/yyyy or MM/dd/yyyy (4-digit year)
        val dmyRegex = Regex(
            """\b(\d{1,2})[-/.](\d{1,2})[-/.](\d{4})(?:[T\s]+(\d{1,2}):(\d{2})(?::(\d{2}))?)?"""
        )
        for (match in dmyRegex.findAll(text)) {
            val a = match.groupValues[1].toIntOrNull()
            val b = match.groupValues[2].toIntOrNull()
            val y = match.groupValues[3].toIntOrNull()
            val hh = match.groupValues[4].toIntOrNull() ?: 12
            val mm = match.groupValues[5].toIntOrNull() ?: 0
            val ss = match.groupValues[6].toIntOrNull() ?: 0
            if (a != null && b != null && y != null) {
                if (a > 12) {
                    buildEpoch(y, b, a, hh, mm, ss)?.let { return it }
                } else if (b > 12) {
                    buildEpoch(y, a, b, hh, mm, ss)?.let { return it }
                } else {
                    val dmy = buildEpoch(y, b, a, hh, mm, ss)
                    if (dmy != null && dmy <= referenceNowMillis + 86_400_000L) return dmy
                    buildEpoch(y, a, b, hh, mm, ss)?.let { return it }
                    if (dmy != null) return dmy
                }
            }
        }

        // 4. Compact Mikhmon / 2-digit year dates: vc-123-10.15.25 or 15.10.25 or 15/10/25
        val shortYearRegex = Regex(
            """(?:^|[^0-9])(\d{1,2})[-/.](\d{1,2})[-/.](\d{2})(?!\d)"""
        )
        for (match in shortYearRegex.findAll(text)) {
            val a = match.groupValues[1].toIntOrNull()
            val b = match.groupValues[2].toIntOrNull()
            val yy = match.groupValues[3].toIntOrNull()
            if (a != null && b != null && yy != null && yy in 20..35) {
                val y = 2000 + yy
                val isMikhmonPrefix = text.contains("vc-", ignoreCase = true) || text.contains("up-", ignoreCase = true)
                val primary = if (a > 12) {
                    buildEpoch(y, b, a)
                } else if (b > 12) {
                    buildEpoch(y, a, b)
                } else if (isMikhmonPrefix) {
                    buildEpoch(y, a, b) ?: buildEpoch(y, b, a)
                } else {
                    buildEpoch(y, b, a) ?: buildEpoch(y, a, b)
                }
                if (primary != null && primary <= referenceNowMillis + 86_400_000L) return primary
                val alt = if (a <= 12 && b <= 12) {
                    if (isMikhmonPrefix) buildEpoch(y, b, a) else buildEpoch(y, a, b)
                } else null
                if (alt != null && alt <= referenceNowMillis + 86_400_000L) return alt
                if (primary != null) return primary
            }
        }

        // 5. Numeric 10-digit or 13-digit Unix epoch
        val epochRegex = Regex("""\b(1[5-9]\d{8,11}|20\d{8,11})\b""")
        for (match in epochRegex.findAll(text)) {
            val rawEpoch = match.groupValues[1]
            val num = rawEpoch.toLongOrNull()
            if (num != null) {
                val ms = if (rawEpoch.length == 10) num * 1000L else num
                if (ms in MIN_VALID_ROUTER_EPOCH_MS..MAX_VALID_ROUTER_EPOCH_MS) return ms
            }
        }

        return null
    }
}
