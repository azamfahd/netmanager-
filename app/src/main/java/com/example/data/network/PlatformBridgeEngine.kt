package com.example.data.network

import com.example.data.local.PlatformBridgeSavedConfig
import com.example.data.local.RouterSnapshot
import com.example.data.model.HotspotActiveUser
import com.example.data.model.HotspotCard
import com.example.data.model.HotspotProfile
import com.example.data.model.NetworkNode
import com.example.data.model.NetworkNodeType
import com.example.data.model.NodeStatus
import com.example.data.model.RouterBoardInfo
import com.example.data.model.RouterConnectionConfig
import com.example.data.model.RouterResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.util.concurrent.TimeUnit

data class PortalBridgeExtractedData(
    val pageUrl: String = "",
    val pageTitle: String = "",
    val discoveredRouterHost: String = "",
    val discoveredApiPort: Int? = null,
    val authTokens: Map<String, String> = emptyMap(),
    val activeUsers: List<HotspotActiveUser> = emptyList(),
    val cards: List<HotspotCard> = emptyList(),
    val profiles: List<HotspotProfile> = emptyList(),
    val nodes: List<NetworkNode> = emptyList(),
    val jsonCandidateUrls: List<String> = emptyList()
) {
    val hasExtractedSystemData: Boolean
        get() = activeUsers.isNotEmpty() || cards.isNotEmpty() || profiles.isNotEmpty() || nodes.isNotEmpty()
}

sealed class BridgeAttemptOutcome {
    data class SuccessViaApi(
        val resolvedConfig: RouterConnectionConfig,
        val usedHost: String,
        val usedPort: Int
    ) : BridgeAttemptOutcome()

    data class SuccessViaPlatformSession(
        val snapshot: RouterSnapshot,
        val summaryText: String
    ) : BridgeAttemptOutcome()

    data class NeedsRouterDetails(
        val reason: String,
        val prefillHost: String,
        val prefillPort: Int,
        val prefillUsername: String,
        val prefillPassword: String,
        val prefillUseHttps: Boolean = false
    ) : BridgeAttemptOutcome()
}

/**
 * Tiered bridge engine connecting an authenticated web platform (WebPortal) to the native
 * NetManager system:
 * 1) Direct or forwarded RouterOS API / REST connection using saved overrides, discovered router
 *    hints inside the platform page, or the platform host itself.
 * 2) Authenticated same-origin JSON API probing using the active WebView session cookies/tokens.
 * 3) Live DOM table & widget extraction from the open platform page.
 */
object PlatformBridgeEngine {

    private val jsonParser = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val defaultBridgeHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    private fun JsonObject.str(key: String): String {
        val el = this[key] as? JsonPrimitive ?: return ""
        return el.contentOrNull?.trim().orEmpty()
    }

    private fun JsonObject.intVal(key: String, default: Int = 0): Int {
        val el = this[key] as? JsonPrimitive ?: return default
        return el.intOrNull ?: el.contentOrNull?.trim()?.toIntOrNull() ?: default
    }

    private fun JsonObject.longVal(key: String, default: Long = 0L): Long {
        val el = this[key] as? JsonPrimitive ?: return default
        return el.longOrNull ?: el.contentOrNull?.trim()?.toLongOrNull() ?: default
    }

    private fun JsonObject.boolVal(key: String, default: Boolean = false): Boolean {
        val el = this[key] as? JsonPrimitive ?: return default
        return el.booleanOrNull ?: when (el.contentOrNull?.trim()?.lowercase()) {
            "true", "1", "yes" -> true
            "false", "0", "no" -> false
            else -> default
        }
    }

    /**
     * Read-only JS inspection script executed inside the active WebView.
     * Collects auth tokens/CSRF hints, visible MikroTik router host/port hints,
     * recent same-origin XHR/fetch JSON endpoints, and visible HTML tables.
     */
    fun buildDomAndSessionInspectionScript(): String = """
        (function() {
            try {
                var pageUrl = window.location.href || '';
                var origin = window.location.origin || '';
                var title = document.title || '';

                var tokens = {};
                function scanStorage(store) {
                    if (!store) return;
                    try {
                        for (var i = 0; i < store.length; i++) {
                            var k = store.key(i) || '';
                            if (/token|auth|jwt|bearer|access|session|api[_-]?key|xsrf|csrf/i.test(k)) {
                                var v = (store.getItem(k) || '').trim();
                                if (v && v.length <= 2048 && v !== 'null' && v !== 'undefined') {
                                    tokens[k] = v;
                                }
                            }
                        }
                    } catch (e) {}
                }
                scanStorage(window.localStorage);
                scanStorage(window.sessionStorage);

                var csrfMeta = document.querySelector('meta[name="csrf-token"], meta[name="xsrf-token"]');
                if (csrfMeta && csrfMeta.getAttribute('content')) {
                    tokens['csrf_meta'] = csrfMeta.getAttribute('content');
                }

                var candidateUrls = [];
                var seenUrls = {};
                if (window.performance && typeof window.performance.getEntriesByType === 'function') {
                    var entries = window.performance.getEntriesByType('resource') || [];
                    for (var r = entries.length - 1; r >= 0 && candidateUrls.length < 18; r--) {
                        var entry = entries[r];
                        var rUrl = (entry && entry.name) ? entry.name : '';
                        var initType = (entry && entry.initiatorType) ? entry.initiatorType : '';
                        if (!rUrl || seenUrls[rUrl]) continue;
                        if (origin && rUrl.indexOf(origin) !== 0) continue;
                        if (initType === 'fetch' || initType === 'xmlhttprequest' || /\/api\/|\.json(\?|$)/i.test(rUrl)) {
                            if (/user|client|active|online|card|voucher|code|profile|package|plan|router|mikrotik|hotspot|node|tower|nas|session|stat|dashboard|overview/i.test(rUrl)) {
                                seenUrls[rUrl] = true;
                                candidateUrls.push(rUrl);
                            }
                        }
                    }
                }

                var discoveredHost = '';
                var discoveredPort = 0;
                var hintTextParts = [];
                var inputs = document.querySelectorAll('input:not([type="password"]):not([type="hidden"])');
                for (var ipIdx = 0; ipIdx < inputs.length; ipIdx++) {
                    var inp = inputs[ipIdx];
                    var meta = ((inp.name || '') + ' ' + (inp.id || '') + ' ' + (inp.placeholder || '')).toLowerCase();
                    if (/router|mikrotik|nas|host|ip|api|port|منفذ|راوتر/.test(meta) && inp.value) {
                        hintTextParts.push(meta + '=' + inp.value);
                    }
                }
                var bodyText = (document.body ? (document.body.innerText || '') : '').slice(0, 12000);
                hintTextParts.push(bodyText);
                var combinedHints = hintTextParts.join('\n');

                var hostPortMatch = combinedHints.match(/(?:mikrotik|router|nas|api|host|winbox|ip|الراوتر|مايكروتك|منفذ)[^\n]{0,40}?((?:\d{1,3}\.){3}\d{1,3}|[a-zA-Z0-9.-]+\.(?:sn\.mynetname\.net|dyndns\.org|no-ip\.org|ddns\.net|net|com|org|local))(?::(\d{2,5}))?/i);
                if (hostPortMatch) {
                    discoveredHost = hostPortMatch[1] || '';
                    discoveredPort = parseInt(hostPortMatch[2] || '0', 10) || 0;
                }
                if (!discoveredPort) {
                    var portOnly = combinedHints.match(/(?:api[\s_-]*port|منفذ[\s_-]*api|router[\s_-]*port|port)[^\d\n]{0,16}(\d{2,5})/i);
                    if (portOnly) {
                        var parsedP = parseInt(portOnly[1], 10);
                        if (parsedP >= 22 && parsedP <= 65535 && parsedP !== 80 && parsedP !== 443) {
                            discoveredPort = parsedP;
                        }
                    }
                }

                var tablesData = [];
                var tables = document.querySelectorAll('table');
                for (var t = 0; t < tables.length && tablesData.length < 6; t++) {
                    var tbl = tables[t];
                    var headers = [];
                    var ths = tbl.querySelectorAll('thead th, tr:first-child th');
                    for (var h = 0; h < ths.length; h++) {
                        headers.push((ths[h].innerText || ths[h].textContent || '').trim());
                    }
                    var rows = [];
                    var bodyTrs = tbl.querySelectorAll('tbody tr');
                    if (!bodyTrs || bodyTrs.length === 0) {
                        bodyTrs = tbl.querySelectorAll('tr');
                    }
                    var startRow = (headers.length === 0 || tbl.querySelector('thead')) ? 0 : 1;
                    for (var ri = startRow; ri < bodyTrs.length && rows.length < 250; ri++) {
                        var cells = bodyTrs[ri].querySelectorAll('td');
                        if (!cells || cells.length === 0) continue;
                        var rowVals = [];
                        for (var c = 0; c < cells.length; c++) {
                            rowVals.push((cells[c].innerText || cells[c].textContent || '').trim());
                        }
                        if (rowVals.some(function(x) { return x.length > 0; })) {
                            rows.push(rowVals);
                        }
                    }
                    if (rows.length > 0) {
                        tablesData.push({ headers: headers, rows: rows });
                    }
                }

                return JSON.stringify({
                    pageUrl: pageUrl,
                    pageTitle: title,
                    discoveredHost: discoveredHost,
                    discoveredPort: discoveredPort,
                    tokens: tokens,
                    candidateUrls: candidateUrls,
                    tables: tablesData
                });
            } catch (err) {
                return JSON.stringify({ error: String(err) });
            }
        })();
    """.trimIndent()

    internal fun unwrapEvaluateJavascriptResult(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isBlank() || trimmed == "null") return "{}"
        if (trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            return runCatching {
                jsonParser.parseToJsonElement(trimmed).jsonPrimitive.content
            }.getOrDefault("{}")
        }
        return trimmed
    }

    fun parseInspectionJson(rawEvalResult: String?, fallbackUrl: String): PortalBridgeExtractedData {
        val jsonText = unwrapEvaluateJavascriptResult(rawEvalResult)
        val root = runCatching { jsonParser.parseToJsonElement(jsonText).jsonObject }.getOrNull()
            ?: return PortalBridgeExtractedData(pageUrl = fallbackUrl)
        val pageUrl = root.str("pageUrl").ifBlank { fallbackUrl }
        val pageTitle = root.str("pageTitle")
        val discoveredHost = root.str("discoveredHost")
        val discoveredPort = root.intVal("discoveredPort", 0).takeIf { it in 1..65535 }

        val tokensMap = linkedMapOf<String, String>()
        (root["tokens"] as? JsonObject)?.forEach { (k, v) ->
            val str = (v as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (str.isNotBlank()) tokensMap[k] = str
        }

        val candidateUrls = buildList {
            (root["candidateUrls"] as? JsonArray)?.forEach { el ->
                val u = (el as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                if (u.startsWith("http", ignoreCase = true)) add(u)
            }
        }

        val activeUsers = mutableListOf<HotspotActiveUser>()
        val cards = mutableListOf<HotspotCard>()
        val profiles = mutableListOf<HotspotProfile>()
        val nodes = mutableListOf<NetworkNode>()

        (root["tables"] as? JsonArray)?.forEach { tblEl ->
            val tbl = tblEl as? JsonObject ?: return@forEach
            val headers = (tbl["headers"] as? JsonArray)?.mapNotNull {
                (it as? JsonPrimitive)?.contentOrNull?.trim()
            }.orEmpty()
            val rows = (tbl["rows"] as? JsonArray)?.mapNotNull { rEl ->
                val rArr = rEl as? JsonArray ?: return@mapNotNull null
                rArr.map { cEl -> (cEl as? JsonPrimitive)?.contentOrNull?.trim().orEmpty() }
            }.orEmpty()
            classifyAndExtractTable(headers, rows, activeUsers, cards, profiles, nodes)
        }

        return PortalBridgeExtractedData(
            pageUrl = pageUrl,
            pageTitle = pageTitle,
            discoveredRouterHost = discoveredHost,
            discoveredApiPort = discoveredPort,
            authTokens = tokensMap,
            activeUsers = activeUsers.distinctBy { it.user.ifBlank { it.id } },
            cards = cards.distinctBy { it.name },
            profiles = profiles.distinctBy { it.name },
            nodes = nodes.distinctBy { it.name.ifBlank { it.ipAddress } },
            jsonCandidateUrls = candidateUrls
        )
    }

    private fun classifyAndExtractTable(
        headers: List<String>,
        rows: List<List<String>>,
        activeUsers: MutableList<HotspotActiveUser>,
        cards: MutableList<HotspotCard>,
        profiles: MutableList<HotspotProfile>,
        nodes: MutableList<NetworkNode>
    ) {
        if (rows.isEmpty()) return
        val normalizedHeaders = headers.map { it.lowercase() }
        val joined = normalizedHeaders.joinToString(" | ")

        fun idxOf(vararg keywords: String): Int {
            return normalizedHeaders.indexOfFirst { h -> keywords.any { kw -> h.contains(kw) } }
        }

        val userIdx = idxOf("user", "username", "code", "voucher", "login", "اسم المستخدم", "الكود", "الكرت", "المشترك", "اسم", "name")
        val passIdx = idxOf("pass", "pin", "secret", "كلمة المرور", "الرمز", "الرقم السري")
        val ipIdx = idxOf("ip", "address", "عنوان", "ايبي")
        val macIdx = idxOf("mac", "ماك")
        val profileIdx = idxOf("profile", "package", "plan", "الباقة", "الفئة")
        val uptimeIdx = idxOf("uptime", "duration", "time", "validity", "الوقت", "المدة", "الصلاحية")
        val priceIdx = idxOf("price", "cost", "amount", "السعر", "القيمة", "التكلفة")
        val rateIdx = idxOf("rate", "limit", "bandwidth", "rx/tx", "speed", "السرعة")
        val statusIdx = idxOf("status", "state", "الحالة", "متصل")
        val commentIdx = idxOf("comment", "note", "desc", "ملاحظة", "دفعة", "batch")
        val nodeIdx = idxOf("node", "tower", "ap", "server", "البرج", "النقطة", "السيرفر")

        val isNodeTable = nodeIdx >= 0 && ipIdx >= 0 && userIdx < 0 && passIdx < 0 &&
            (joined.contains("برج") || joined.contains("نقطة") || joined.contains("tower") || joined.contains("node") || joined.contains("access point"))
        val isProfileTable = profileIdx >= 0 && (rateIdx >= 0 || priceIdx >= 0) && userIdx < 0 && macIdx < 0
        val isActiveSessionTable = (macIdx >= 0 || ipIdx >= 0 || joined.contains("متصل") || joined.contains("active") || joined.contains("online")) && passIdx < 0

        rows.forEachIndexed { rowIdx, cells ->
            fun cell(idx: Int): String = if (idx in cells.indices) cells[idx].trim() else ""

            when {
                isNodeTable -> {
                    val nName = cell(nodeIdx).ifBlank { cell(0) }
                    val nIp = cell(ipIdx)
                    if (nName.isNotBlank() || nIp.isNotBlank()) {
                        val st = cell(statusIdx).lowercase()
                        val online = !st.contains("off") && !st.contains("down") && !st.contains("مغلق") && !st.contains("غير متصل")
                        nodes.add(
                            NetworkNode(
                                id = "bridge_node_${rowIdx}_${nName.ifBlank { nIp }}",
                                name = nName.ifBlank { nIp },
                                ipAddress = nIp,
                                macAddress = cell(macIdx),
                                nodeType = NetworkNodeType.DISTRIBUTION,
                                status = if (online) NodeStatus.ACTIVE else NodeStatus.OFFLINE,
                                isOnline = online,
                                uptime = cell(uptimeIdx)
                            )
                        )
                    }
                }

                isProfileTable -> {
                    val pName = cell(profileIdx).ifBlank { cell(0) }
                    if (pName.isNotBlank()) {
                        val priceStr = cell(priceIdx)
                        profiles.add(
                            HotspotProfile(
                                id = "bridge_prof_${rowIdx}_$pName",
                                name = pName,
                                rateLimit = cell(rateIdx),
                                price = priceStr,
                                validity = cell(uptimeIdx),
                                priceNumber = priceStr.replace(Regex("[^0-9.]"), "").toDoubleOrNull() ?: 0.0,
                                source = "hotspot"
                            )
                        )
                    }
                }

                isActiveSessionTable -> {
                    val uName = cell(userIdx).ifBlank {
                        cells.firstOrNull { it.isNotBlank() && !it.contains(":") && !it.matches(Regex("""(\d+\.){3}\d+""")) }.orEmpty()
                    }
                    val uIp = cell(ipIdx).ifBlank { cells.firstOrNull { it.matches(Regex("""(\d{1,3}\.){3}\d{1,3}""")) }.orEmpty() }
                    val uMac = cell(macIdx).ifBlank { cells.firstOrNull { it.matches(Regex("""([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}""")) }.orEmpty() }
                    if (uName.isNotBlank() || uIp.isNotBlank()) {
                        activeUsers.add(
                            HotspotActiveUser(
                                id = "bridge_act_${rowIdx}_${uName.ifBlank { uIp }}",
                                user = uName.ifBlank { uIp },
                                address = uIp,
                                macAddress = uMac,
                                uptime = cell(uptimeIdx).ifBlank { "0s" },
                                bytesIn = 0L,
                                bytesOut = 0L,
                                comment = cell(commentIdx),
                                nodeName = cell(nodeIdx).ifBlank { "وسيط المنصة" }
                            )
                        )
                    }
                }

                else -> {
                    val code = cell(userIdx).ifBlank { cells.firstOrNull().orEmpty() }
                    if (code.isNotBlank() && code.length <= 64) {
                        val st = cell(statusIdx).lowercase()
                        val disabled = st.contains("disabled") || st.contains("expired") || st.contains("معطل") || st.contains("منتهي")
                        cards.add(
                            HotspotCard(
                                id = "bridge_card_${rowIdx}_$code",
                                name = code,
                                password = cell(passIdx),
                                profile = cell(profileIdx).ifBlank { "default" },
                                uptime = cell(uptimeIdx).ifBlank { "0s" },
                                price = cell(priceIdx),
                                comment = cell(commentIdx),
                                disabled = disabled
                            )
                        )
                    }
                }
            }
        }
    }

    /**
     * Probes same-origin JSON API endpoints discovered in the active WebView session
     * (never leaks cookies/tokens to third-party domains).
     */
    suspend fun probePlatformJsonEndpoints(
        portalUrl: String,
        cookieHeader: String,
        extracted: PortalBridgeExtractedData,
        httpClient: OkHttpClient = defaultBridgeHttpClient
    ): PortalBridgeExtractedData = withContext(Dispatchers.IO) {
        val originUri = runCatching { URI(portalUrl) }.getOrNull()
        val originHost = originUri?.host?.lowercase().orEmpty()
        val baseOrigin = if (originUri != null && !originUri.scheme.isNullOrBlank() && originHost.isNotBlank()) {
            val portSuffix = if (originUri.port > 0) ":${originUri.port}" else ""
            "${originUri.scheme}://$originHost$portSuffix"
        } else ""

        val urlsToProbe = linkedSetOf<String>()
        extracted.jsonCandidateUrls.forEach { candidate ->
            val candHost = runCatching { URI(candidate).host?.lowercase().orEmpty() }.getOrDefault("")
            if (originHost.isBlank() || candHost == originHost) {
                urlsToProbe.add(candidate)
            }
        }
        if (urlsToProbe.isEmpty() && baseOrigin.isNotBlank()) {
            listOf(
                "/api/dashboard",
                "/api/hotspot/active",
                "/api/hotspot/users",
                "/api/vouchers",
                "/api/cards",
                "/api/profiles",
                "/api/routers"
            ).forEach { path -> urlsToProbe.add("$baseOrigin$path") }
        }

        val bearerToken = extracted.authTokens.entries.firstOrNull { (k, v) ->
            !k.contains("csrf", ignoreCase = true) && v.length >= 12 && !v.startsWith("{")
        }?.value?.removePrefix("Bearer ")?.removePrefix("bearer ")?.trim()
        val csrfToken = extracted.authTokens.entries.firstOrNull { (k, _) ->
            k.contains("csrf", ignoreCase = true) || k.contains("xsrf", ignoreCase = true)
        }?.value

        val mergedActive = extracted.activeUsers.toMutableList()
        val mergedCards = extracted.cards.toMutableList()
        val mergedProfiles = extracted.profiles.toMutableList()
        val mergedNodes = extracted.nodes.toMutableList()
        var discoveredHost = extracted.discoveredRouterHost
        var discoveredPort = extracted.discoveredApiPort

        for (targetUrl in urlsToProbe.take(10)) {
            val candHost = runCatching { URI(targetUrl).host?.lowercase().orEmpty() }.getOrDefault("")
            if (originHost.isNotBlank() && candHost != originHost) continue

            val reqBuilder = Request.Builder()
                .url(targetUrl)
                .get()
                .header("Accept", "application/json, text/plain, */*")
            if (cookieHeader.isNotBlank()) reqBuilder.header("Cookie", cookieHeader)
            if (!bearerToken.isNullOrBlank()) reqBuilder.header("Authorization", "Bearer $bearerToken")
            if (!csrfToken.isNullOrBlank()) reqBuilder.header("X-CSRF-TOKEN", csrfToken)

            runCatching {
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val contentType = resp.header("Content-Type").orEmpty().lowercase()
                    val body = resp.body?.string().orEmpty().trim()
                    if (body.isBlank() || contentType.contains("text/html") || body.startsWith("<")) return@use
                    if (!(body.startsWith("{") || body.startsWith("["))) return@use

                    val hint = parseJsonPayloadIntoEntities(
                        jsonBody = body,
                        sourceUrl = targetUrl,
                        activeUsers = mergedActive,
                        cards = mergedCards,
                        profiles = mergedProfiles,
                        nodes = mergedNodes
                    )
                    if (discoveredHost.isBlank() && hint.first.isNotBlank()) {
                        discoveredHost = hint.first
                    }
                    if (discoveredPort == null && hint.second != null) {
                        discoveredPort = hint.second
                    }
                }
            }
        }

        extracted.copy(
            discoveredRouterHost = discoveredHost,
            discoveredApiPort = discoveredPort,
            activeUsers = mergedActive.distinctBy { it.user.ifBlank { it.id } },
            cards = mergedCards.distinctBy { it.name },
            profiles = mergedProfiles.distinctBy { it.name },
            nodes = mergedNodes.distinctBy { it.name.ifBlank { it.ipAddress } }
        )
    }

    internal fun parseJsonPayloadIntoEntities(
        jsonBody: String,
        sourceUrl: String,
        activeUsers: MutableList<HotspotActiveUser>,
        cards: MutableList<HotspotCard>,
        profiles: MutableList<HotspotProfile>,
        nodes: MutableList<NetworkNode>
    ): Pair<String, Int?> {
        var foundHost = ""
        var foundPort: Int? = null
        val urlLower = sourceUrl.lowercase()

        fun extractArrayFromObject(obj: JsonObject, vararg keys: String): JsonArray? {
            for (k in keys) {
                val arr = obj[k] as? JsonArray
                if (arr != null && arr.isNotEmpty()) return arr
            }
            return null
        }

        fun inspectRouterHintObj(obj: JsonObject) {
            if (foundHost.isBlank()) {
                foundHost = listOf("router_ip", "routerIp", "mikrotik_ip", "mikrotikHost", "nas_ip", "nasname", "host", "ip")
                    .firstNotNullOfOrNull { k -> obj.str(k).takeIf { it.isNotBlank() && !it.startsWith("0.") } }
                    .orEmpty()
            }
            if (foundPort == null) {
                foundPort = listOf("api_port", "apiPort", "mikrotik_port", "router_port", "port")
                    .firstNotNullOfOrNull { k -> obj.intVal(k, 0).takeIf { it in 1..65535 && it != 80 && it != 443 } }
            }
        }

        fun ingestArray(arr: JsonArray, categoryHint: String) {
            for (i in 0 until minOf(arr.size, 400)) {
                val item = arr[i] as? JsonObject ?: continue
                inspectRouterHintObj(item)
                val looksLikeProfile = categoryHint == "profile" ||
                    ((item.containsKey("rate_limit") || item.containsKey("rateLimit") || item.containsKey("download_speed")) &&
                        !item.containsKey("mac_address") && !item.containsKey("username"))
                val looksLikeNode = categoryHint == "node" ||
                    ((item.containsKey("tower") || item.containsKey("node_name") || item.containsKey("nasname")) && item.containsKey("ip"))
                val looksLikeActive = categoryHint == "active" ||
                    item.containsKey("mac_address") || item.containsKey("macAddress") || item.containsKey("mac") || item.boolVal("online", false)

                when {
                    looksLikeNode -> {
                        val name = item.str("name").ifBlank { item.str("node_name") }.ifBlank { item.str("nasname") }
                        val ip = item.str("ip").ifBlank { item.str("ip_address") }.ifBlank { item.str("host") }
                        if (name.isNotBlank() || ip.isNotBlank()) {
                            val online = item.boolVal("online", true) && !item.str("status").equals("offline", true)
                            nodes.add(
                                NetworkNode(
                                    id = item.str("id").ifBlank { "json_node_${i}_${name.ifBlank { ip }}" },
                                    name = name.ifBlank { ip },
                                    ipAddress = ip,
                                    macAddress = item.str("mac").ifBlank { item.str("mac_address") },
                                    status = if (online) NodeStatus.ACTIVE else NodeStatus.OFFLINE,
                                    isOnline = online,
                                    connectedUsers = item.intVal("connected_users", item.intVal("active_count", 0))
                                )
                            )
                        }
                    }

                    looksLikeProfile -> {
                        val name = item.str("name").ifBlank { item.str("profile_name") }.ifBlank { item.str("title") }
                        if (name.isNotBlank()) {
                            val price = item.str("price").ifBlank { item.str("cost") }
                            profiles.add(
                                HotspotProfile(
                                    id = item.str("id").ifBlank { "json_prof_${i}_$name" },
                                    name = name,
                                    rateLimit = item.str("rate_limit").ifBlank { item.str("rateLimit") },
                                    price = price,
                                    validity = item.str("validity").ifBlank { item.str("duration") },
                                    priceNumber = price.replace(Regex("[^0-9.]"), "").toDoubleOrNull() ?: 0.0
                                )
                            )
                        }
                    }

                    looksLikeActive -> {
                        val user = item.str("user").ifBlank { item.str("username") }.ifBlank { item.str("name") }
                        val ip = item.str("address").ifBlank { item.str("ip") }.ifBlank { item.str("ip_address") }
                        val mac = item.str("mac_address").ifBlank { item.str("macAddress") }.ifBlank { item.str("mac") }
                        if (user.isNotBlank() || ip.isNotBlank()) {
                            activeUsers.add(
                                HotspotActiveUser(
                                    id = item.str("id").ifBlank { "json_act_${i}_${user.ifBlank { ip }}" },
                                    user = user.ifBlank { ip },
                                    address = ip,
                                    macAddress = mac,
                                    uptime = item.str("uptime").ifBlank { "0s" },
                                    bytesIn = item.longVal("bytes_in", item.longVal("rx_bytes", 0L)),
                                    bytesOut = item.longVal("bytes_out", item.longVal("tx_bytes", 0L)),
                                    comment = item.str("comment"),
                                    nodeName = item.str("node").ifBlank { item.str("server") }.ifBlank { "وسيط المنصة" }
                                )
                            )
                        }
                    }

                    else -> {
                        val code = item.str("username").ifBlank { item.str("code") }.ifBlank { item.str("voucher") }.ifBlank { item.str("name") }
                        if (code.isNotBlank()) {
                            cards.add(
                                HotspotCard(
                                    id = item.str("id").ifBlank { "json_card_${i}_$code" },
                                    name = code,
                                    password = item.str("password").ifBlank { item.str("pin") },
                                    profile = item.str("profile").ifBlank { item.str("plan") }.ifBlank { "default" },
                                    uptime = item.str("uptime").ifBlank { "0s" },
                                    bytesIn = item.longVal("bytes_in", 0L),
                                    bytesOut = item.longVal("bytes_out", 0L),
                                    price = item.str("price"),
                                    comment = item.str("comment").ifBlank { item.str("batch") },
                                    disabled = item.boolVal("disabled", false)
                                )
                            )
                        }
                    }
                }
            }
        }

        runCatching {
            val element: JsonElement = jsonParser.parseToJsonElement(jsonBody.trim())
            if (element is JsonArray) {
                val hint = when {
                    urlLower.contains("active") || urlLower.contains("online") || urlLower.contains("session") -> "active"
                    urlLower.contains("profile") || urlLower.contains("package") || urlLower.contains("plan") -> "profile"
                    urlLower.contains("node") || urlLower.contains("tower") || urlLower.contains("router") -> "node"
                    else -> "card"
                }
                ingestArray(element, hint)
            } else if (element is JsonObject) {
                inspectRouterHintObj(element)
                (element["router"] as? JsonObject)?.let { inspectRouterHintObj(it) }
                (element["mikrotik"] as? JsonObject)?.let { inspectRouterHintObj(it) }

                extractArrayFromObject(element, "active", "active_users", "online", "sessions")?.let { ingestArray(it, "active") }
                extractArrayFromObject(element, "cards", "vouchers", "users", "codes")?.let { ingestArray(it, "card") }
                extractArrayFromObject(element, "profiles", "packages", "plans")?.let { ingestArray(it, "profile") }
                extractArrayFromObject(element, "nodes", "towers", "routers", "nas")?.let { ingestArray(it, "node") }
                extractArrayFromObject(element, "data", "items", "rows", "results", "records")?.let { arr ->
                    val hint = when {
                        urlLower.contains("active") || urlLower.contains("online") || urlLower.contains("session") -> "active"
                        urlLower.contains("profile") || urlLower.contains("package") -> "profile"
                        urlLower.contains("node") || urlLower.contains("tower") -> "node"
                        else -> "card"
                    }
                    ingestArray(arr, hint)
                }
            }
        }
        return foundHost to foundPort
    }

    /**
     * Executes the smart 3-tier bridge from an authenticated WebPortal to the native app system.
     */
    suspend fun bridgePlatformToSystem(
        portalUrl: String,
        serverName: String,
        portalUsername: String,
        portalPassword: String,
        cookieHeader: String,
        extractedFromWebView: PortalBridgeExtractedData,
        savedConfig: PlatformBridgeSavedConfig?,
        manualOverrideHost: String? = null,
        manualOverridePort: Int? = null,
        manualOverrideUser: String? = null,
        manualOverridePass: String? = null,
        manualOverrideUseHttps: Boolean? = null,
        repository: MikrotikRepository,
        onStepUpdate: (String) -> Unit = {}
    ): BridgeAttemptOutcome = withContext(Dispatchers.IO) {
        val portalParsed = RouterConnectionParser.normalizeHostInput(portalUrl)
        val portalHost = portalParsed.host.ifBlank {
            runCatching { URI(portalUrl).host.orEmpty() }.getOrDefault("")
        }

        // Enrich extracted data via same-origin authenticated JSON probe (also uncovers linked router IP/port)
        onStepUpdate("فحص جلسة المنصة واكتشاف ارتباط الراوتر...")
        val enrichedSessionData = probePlatformJsonEndpoints(
            portalUrl = portalUrl,
            cookieHeader = cookieHeader,
            extracted = extractedFromWebView
        )

        val candidates = mutableListOf<RouterConnectionConfig>()
        val hasManualOverride = !manualOverrideHost.isNullOrBlank() || manualOverridePort != null ||
            !manualOverrideUser.isNullOrBlank() || !manualOverridePass.isNullOrBlank()

        if (hasManualOverride) {
            val targetHost = manualOverrideHost?.trim()?.takeIf { it.isNotBlank() }
                ?: savedConfig?.routerHost?.takeIf { it.isNotBlank() }
                ?: enrichedSessionData.discoveredRouterHost.takeIf { it.isNotBlank() }
                ?: portalHost
            if (targetHost.isNotBlank()) {
                val parsedTarget = RouterConnectionParser.normalizeHostInput(targetHost)
                candidates.add(
                    RouterConnectionConfig(
                        name = serverName.ifBlank { parsedTarget.host },
                        ipAddress = parsedTarget.host.ifBlank { targetHost },
                        port = parsedTarget.explicitPort ?: manualOverridePort ?: savedConfig?.apiPort ?: 8728,
                        username = manualOverrideUser?.takeIf { it.isNotBlank() } ?: portalUsername.ifBlank { "admin" },
                        password = manualOverridePass ?: portalPassword,
                        useHttps = manualOverrideUseHttps ?: (parsedTarget.inferredHttps ?: false),
                        autoDetectProtocol = true,
                        directApiOnly = true
                    )
                )
            }
        } else {
            if (savedConfig != null && savedConfig.routerHost.isNotBlank()) {
                candidates.add(
                    RouterConnectionConfig(
                        name = serverName.ifBlank { savedConfig.routerHost },
                        ipAddress = savedConfig.routerHost,
                        port = savedConfig.apiPort,
                        username = savedConfig.username.ifBlank { portalUsername.ifBlank { "admin" } },
                        password = savedConfig.password.ifBlank { portalPassword },
                        useHttps = savedConfig.useHttps,
                        autoDetectProtocol = true,
                        directApiOnly = true
                    )
                )
            }
            if (enrichedSessionData.discoveredRouterHost.isNotBlank() &&
                enrichedSessionData.discoveredRouterHost != savedConfig?.routerHost
            ) {
                candidates.add(
                    RouterConnectionConfig(
                        name = serverName.ifBlank { enrichedSessionData.discoveredRouterHost },
                        ipAddress = enrichedSessionData.discoveredRouterHost,
                        port = enrichedSessionData.discoveredApiPort ?: 8728,
                        username = portalUsername.ifBlank { "admin" },
                        password = portalPassword,
                        useHttps = false,
                        autoDetectProtocol = true,
                        directApiOnly = true
                    )
                )
            }
            if (portalHost.isNotBlank() && candidates.none { it.ipAddress.equals(portalHost, ignoreCase = true) }) {
                candidates.add(
                    RouterConnectionConfig(
                        name = serverName.ifBlank { portalHost },
                        ipAddress = portalHost,
                        port = enrichedSessionData.discoveredApiPort ?: 8728,
                        username = portalUsername.ifBlank { "admin" },
                        password = portalPassword,
                        useHttps = portalParsed.inferredHttps ?: false,
                        autoDetectProtocol = true,
                        directApiOnly = true
                    )
                )
            }
        }

        // Tier 1: Attempt direct RouterOS API / REST connection through candidate hosts
        var lastApiFailureMessage = ""
        for (candidate in candidates) {
            onStepUpdate("محاولة الربط المباشر عبر المايكروتك (${candidate.ipAddress}:${candidate.port})...")
            val isExplicitRouter = hasManualOverride ||
                candidate.ipAddress == savedConfig?.routerHost ||
                candidate.ipAddress == enrichedSessionData.discoveredRouterHost
            if (!isExplicitRouter) {
                val apiOpen = NetworkUtils.testSocketConnection(candidate.ipAddress, candidate.port, 750) ||
                    NetworkUtils.testSocketConnection(candidate.ipAddress, 8729, 750)
                if (!apiOpen) {
                    lastApiFailureMessage = "منفذ MikroTik API غير متاح على نطاق المنصة (${candidate.ipAddress})"
                    continue
                }
            }
            when (val outcome = repository.verifyAndConnectSmart(candidate)) {
                is MikrotikRepository.VerifyConnectOutcome.MikroTikSuccess -> {
                    return@withContext BridgeAttemptOutcome.SuccessViaApi(
                        resolvedConfig = outcome.resolvedConfig,
                        usedHost = outcome.resolvedConfig.ipAddress,
                        usedPort = outcome.resolvedConfig.port
                    )
                }

                is MikrotikRepository.VerifyConnectOutcome.Failure -> {
                    lastApiFailureMessage = outcome.message
                }

                is MikrotikRepository.VerifyConnectOutcome.WebPortalDetected -> {
                    lastApiFailureMessage = "الخادم استجاب بصفحة ويب فقط دون منفذ API"
                }
            }
        }

        // Tier 2 & 3: Populate the native system directly from the authenticated platform session
        if (!hasManualOverride && enrichedSessionData.hasExtractedSystemData) {
            onStepUpdate("تجهيز البيانات المستخلصة من جلسة المنصة للنظام...")
            val targetHost = enrichedSessionData.discoveredRouterHost.ifBlank { portalHost }.ifBlank { serverName }
            val resolvedName = serverName.ifBlank { enrichedSessionData.pageTitle.ifBlank { targetHost } }
            val snapshot = RouterSnapshot(
                ipAddress = targetHost,
                routerName = resolvedName,
                resource = RouterResource(
                    uptime = "متصل عبر المنصة",
                    boardName = "وسيط: $resolvedName",
                    version = "Platform Bridge"
                ),
                routerBoard = RouterBoardInfo(model = "ربط عبر المنصة"),
                cards = enrichedSessionData.cards,
                profiles = enrichedSessionData.profiles,
                activeUsers = enrichedSessionData.activeUsers,
                servers = emptyList(),
                nodes = enrichedSessionData.nodes,
                logs = emptyList()
            )
            val counts = buildList {
                if (snapshot.activeUsers.isNotEmpty()) add("${snapshot.activeUsers.size} متصل")
                if (snapshot.cards.isNotEmpty()) add("${snapshot.cards.size} كرت")
                if (snapshot.profiles.isNotEmpty()) add("${snapshot.profiles.size} باقة")
                if (snapshot.nodes.isNotEmpty()) add("${snapshot.nodes.size} برج")
            }.joinToString(" • ")
            return@withContext BridgeAttemptOutcome.SuccessViaPlatformSession(
                snapshot = snapshot,
                summaryText = counts.ifBlank { "بيانات المنصة" }
            )
        }

        // Tier 4: Request quick completion details from the user without leaving WebPortalScreen
        val prefillHost = manualOverrideHost?.takeIf { it.isNotBlank() }
            ?: savedConfig?.routerHost?.takeIf { it.isNotBlank() }
            ?: enrichedSessionData.discoveredRouterHost.takeIf { it.isNotBlank() }
            ?: portalHost
        val prefillPort = manualOverridePort ?: savedConfig?.apiPort ?: enrichedSessionData.discoveredApiPort ?: 8728
        val prefillUser = manualOverrideUser?.takeIf { it.isNotBlank() }
            ?: savedConfig?.username?.takeIf { it.isNotBlank() }
            ?: portalUsername.ifBlank { "admin" }
        val prefillPass = manualOverridePass?.takeIf { it.isNotBlank() }
            ?: savedConfig?.password?.takeIf { it.isNotBlank() }
            ?: portalPassword
        val reason = when {
            hasManualOverride && lastApiFailureMessage.isNotBlank() -> lastApiFailureMessage
            lastApiFailureMessage.isNotBlank() ->
                "$lastApiFailureMessage. ولم يتم العثور على جداول كروت أو متصلين في صفحة المنصة الحالية. افتح صفحة المشتركين/الكروت داخل المنصة أو أدخل بيانات المايكروتك بالأسفل:"
            else ->
                "لم تظهر بيانات قابلة للاستيراد في هذه الصفحة أو منفذ API غير معروف. أدخل بيانات الراوتر المرتبط بالمنصة للربط المباشر:"
        }
        BridgeAttemptOutcome.NeedsRouterDetails(
            reason = reason,
            prefillHost = prefillHost,
            prefillPort = prefillPort,
            prefillUsername = prefillUser,
            prefillPassword = prefillPass,
            prefillUseHttps = manualOverrideUseHttps ?: savedConfig?.useHttps ?: false
        )
    }
}
