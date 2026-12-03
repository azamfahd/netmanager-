package com.example.data.network

import com.example.data.local.BatchHistoryEntity
import com.example.data.local.PlatformBridgeSavedConfig
import com.example.data.local.RouterSnapshot
import com.example.data.local.RouterTaskEntity
import com.example.data.local.SessionArchiveEntity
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.TimeUnit

data class PlatformEndpointMap(
    val cardsReadUrls: List<String> = emptyList(),
    val profilesReadUrls: List<String> = emptyList(),
    val activeReadUrls: List<String> = emptyList(),
    val batchesReadUrls: List<String> = emptyList(),
    val sessionsReadUrls: List<String> = emptyList(),
    val nodesReadUrls: List<String> = emptyList(),
    val mutationEndpoints: Map<String, String> = emptyMap(),
    val mutationMethods: Map<String, String> = emptyMap()
) {
    fun toJsonString(): String = JSONObject().apply {
        put("cardsReadUrls", JSONArray(cardsReadUrls))
        put("profilesReadUrls", JSONArray(profilesReadUrls))
        put("activeReadUrls", JSONArray(activeReadUrls))
        put("batchesReadUrls", JSONArray(batchesReadUrls))
        put("sessionsReadUrls", JSONArray(sessionsReadUrls))
        put("nodesReadUrls", JSONArray(nodesReadUrls))
        put("mutationEndpoints", JSONObject(mutationEndpoints))
        put("mutationMethods", JSONObject(mutationMethods))
    }.toString()

    companion object {
        fun fromJsonString(raw: String): PlatformEndpointMap {
            if (raw.isBlank()) return PlatformEndpointMap()
            return runCatching {
                val obj = JSONObject(raw)
                fun arr(key: String): List<String> {
                    val ja = obj.optJSONArray(key) ?: return emptyList()
                    return buildList {
                        for (i in 0 until ja.length()) {
                            val s = ja.optString(i).trim()
                            if (s.isNotBlank()) add(s)
                        }
                    }
                }
                fun strMap(key: String): Map<String, String> {
                    val jo = obj.optJSONObject(key) ?: return emptyMap()
                    return buildMap {
                        val it = jo.keys()
                        while (it.hasNext()) {
                            val k = it.next()
                            val v = jo.optString(k).trim()
                            if (k.isNotBlank() && v.isNotBlank()) put(k, v)
                        }
                    }
                }
                PlatformEndpointMap(
                    cardsReadUrls = arr("cardsReadUrls"),
                    profilesReadUrls = arr("profilesReadUrls"),
                    activeReadUrls = arr("activeReadUrls"),
                    batchesReadUrls = arr("batchesReadUrls"),
                    sessionsReadUrls = arr("sessionsReadUrls"),
                    nodesReadUrls = arr("nodesReadUrls"),
                    mutationEndpoints = strMap("mutationEndpoints"),
                    mutationMethods = strMap("mutationMethods")
                )
            }.getOrDefault(PlatformEndpointMap())
        }
    }
}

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
    val batches: List<BatchHistoryEntity> = emptyList(),
    val sessions: List<SessionArchiveEntity> = emptyList(),
    val jsonCandidateUrls: List<String> = emptyList(),
    val navLinks: List<String> = emptyList(),
    val endpointMap: PlatformEndpointMap = PlatformEndpointMap()
) {
    val hasExtractedSystemData: Boolean
        get() = activeUsers.isNotEmpty() || cards.isNotEmpty() || profiles.isNotEmpty() ||
            nodes.isNotEmpty() || batches.isNotEmpty() || sessions.isNotEmpty()
}

sealed class BridgeAttemptOutcome {
    data class SuccessViaApi(
        val resolvedConfig: RouterConnectionConfig,
        val usedHost: String,
        val usedPort: Int
    ) : BridgeAttemptOutcome()

    data class SuccessViaPlatformSession(
        val snapshot: RouterSnapshot,
        val summaryText: String,
        val endpointMap: PlatformEndpointMap = PlatformEndpointMap(),
        val batches: List<BatchHistoryEntity> = emptyList(),
        val sessions: List<SessionArchiveEntity> = emptyList(),
        val authTokensJson: String = "{}",
        val cookieHeader: String = ""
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
 * Multi-tier bridge & full-site crawler connecting any custom web platform (WebPortal) to
 * the native NetManager system with bidirectional live sync:
 * 1) Direct or forwarded RouterOS API / REST connection using saved overrides or platform hints.
 * 2) Multi-page same-origin JSON API probing + HTML section crawler (cards, batches/stock, profiles, active users, sessions, nodes).
 * 3) Live DOM table/form/endpoint discovery & two-way mutation dispatch.
 */
object PlatformBridgeEngine {

    private val jsonParser = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val defaultBridgeHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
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
            "true", "1", "yes", "active", "enabled" -> true
            "false", "0", "no", "disabled", "inactive" -> false
            else -> default
        }
    }

    /**
     * Read-only JS inspection script executed inside the active WebView.
     * Collects auth/CSRF tokens, MikroTik router hints, recent XHR/Fetch JSON endpoints,
     * same-origin navigation links across sections, HTML forms for mutation endpoints, and live tables.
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
                var csrfInp = document.querySelector('input[name="_token"], input[name="csrf_token"], input[name="csrf"]');
                if (csrfInp && csrfInp.value) {
                    tokens['csrf_input'] = csrfInp.value;
                }

                var candidateUrls = [];
                var seenUrls = {};
                if (window.performance && typeof window.performance.getEntriesByType === 'function') {
                    var entries = window.performance.getEntriesByType('resource') || [];
                    for (var r = entries.length - 1; r >= 0 && candidateUrls.length < 30; r--) {
                        var entry = entries[r];
                        var rUrl = (entry && entry.name) ? entry.name : '';
                        var initType = (entry && entry.initiatorType) ? entry.initiatorType : '';
                        if (!rUrl || seenUrls[rUrl]) continue;
                        if (origin && rUrl.indexOf(origin) !== 0) continue;
                        if (initType === 'fetch' || initType === 'xmlhttprequest' || /\/api\/|\.json(\?|$)/i.test(rUrl)) {
                            if (/user|client|active|online|card|voucher|code|profile|package|plan|router|mikrotik|hotspot|node|tower|nas|session|batch|stock|stat|dashboard|overview/i.test(rUrl)) {
                                seenUrls[rUrl] = true;
                                candidateUrls.push(rUrl);
                            }
                        }
                    }
                }

                var navLinks = [];
                var seenNav = {};
                var anchors = document.querySelectorAll('a[href], [data-href], [data-url]');
                for (var aIdx = 0; aIdx < anchors.length && navLinks.length < 28; aIdx++) {
                    var el = anchors[aIdx];
                    var rawHref = el.getAttribute('href') || el.getAttribute('data-href') || el.getAttribute('data-url') || '';
                    if (!rawHref || rawHref.indexOf('#') === 0 || rawHref.indexOf('javascript:') === 0 || rawHref.indexOf('mailto:') === 0) continue;
                    var absHref = '';
                    try { absHref = new URL(rawHref, pageUrl).href; } catch(e) { absHref = ''; }
                    if (!absHref || seenNav[absHref]) continue;
                    if (origin && absHref.indexOf(origin) !== 0) continue;
                    if (/logout|signout|login|signin|register|password/i.test(absHref)) continue;
                    var linkLabel = (el.innerText || el.textContent || '') + ' ' + absHref;
                    if (/card|voucher|code|batch|stock|inventory|profile|package|plan|active|online|session|history|tower|node|router|mikrotik|hotspot|user|client|dashboard|كرت|كروت|باقة|باقات|مخزن|متصل|جلس|دفعة|برج|راوتر|مشترك/i.test(linkLabel)) {
                        seenNav[absHref] = true;
                        navLinks.push(absHref);
                    }
                }

                var formEndpoints = [];
                var forms = document.querySelectorAll('form[action]');
                for (var fIdx = 0; fIdx < forms.length && formEndpoints.length < 15; fIdx++) {
                    var fm = forms[fIdx];
                    var act = fm.getAttribute('action') || '';
                    if (!act) continue;
                    var absAct = '';
                    try { absAct = new URL(act, pageUrl).href; } catch(e) { absAct = ''; }
                    if (!absAct) continue;
                    formEndpoints.push({
                        action: absAct,
                        method: (fm.getAttribute('method') || 'POST').toUpperCase(),
                        hint: ((fm.id || '') + ' ' + (fm.className || '') + ' ' + (fm.innerText || '').slice(0, 120)).trim()
                    });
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
                for (var t = 0; t < tables.length && tablesData.length < 8; t++) {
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
                    for (var ri = startRow; ri < bodyTrs.length && rows.length < 300; ri++) {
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
                    navLinks: navLinks,
                    formEndpoints: formEndpoints,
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

        val navLinks = buildList {
            (root["navLinks"] as? JsonArray)?.forEach { el ->
                val u = (el as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                if (u.startsWith("http", ignoreCase = true)) add(u)
            }
        }

        val mutEndpoints = linkedMapOf<String, String>()
        val mutMethods = linkedMapOf<String, String>()
        (root["formEndpoints"] as? JsonArray)?.forEach { el ->
            val obj = el as? JsonObject ?: return@forEach
            val action = obj.str("action")
            val method = obj.str("method").ifBlank { "POST" }
            val hint = (obj.str("hint") + " " + action).lowercase()
            if (!action.startsWith("http", ignoreCase = true)) return@forEach
            when {
                hint.contains("profile") || hint.contains("package") || hint.contains("plan") || hint.contains("باقة") -> {
                    when {
                        hint.contains("delete") || hint.contains("remove") || hint.contains("حذف") -> {
                            mutEndpoints.putIfAbsent(RouterTaskEntity.TYPE_DELETE_PROFILE, action)
                            mutMethods.putIfAbsent(RouterTaskEntity.TYPE_DELETE_PROFILE, method)
                        }
                        hint.contains("edit") || hint.contains("update") || hint.contains("تعديل") -> {
                            mutEndpoints.putIfAbsent(RouterTaskEntity.TYPE_UPDATE_PROFILE, action)
                            mutMethods.putIfAbsent(RouterTaskEntity.TYPE_UPDATE_PROFILE, method)
                        }
                        else -> {
                            mutEndpoints.putIfAbsent(RouterTaskEntity.TYPE_ADD_PROFILE, action)
                            mutMethods.putIfAbsent(RouterTaskEntity.TYPE_ADD_PROFILE, method)
                        }
                    }
                }
                hint.contains("kick") || hint.contains("disconnect") || hint.contains("فصل") -> {
                    mutEndpoints.putIfAbsent(RouterTaskEntity.TYPE_KICK_USER, action)
                    mutMethods.putIfAbsent(RouterTaskEntity.TYPE_KICK_USER, method)
                }
                hint.contains("card") || hint.contains("voucher") || hint.contains("user") || hint.contains("كرت") -> {
                    when {
                        hint.contains("delete") || hint.contains("remove") || hint.contains("حذف") -> {
                            mutEndpoints.putIfAbsent(RouterTaskEntity.TYPE_DELETE_CARD, action)
                            mutMethods.putIfAbsent(RouterTaskEntity.TYPE_DELETE_CARD, method)
                        }
                        hint.contains("toggle") || hint.contains("disable") || hint.contains("enable") || hint.contains("تعطيل") -> {
                            mutEndpoints.putIfAbsent(RouterTaskEntity.TYPE_TOGGLE_CARD, action)
                            mutMethods.putIfAbsent(RouterTaskEntity.TYPE_TOGGLE_CARD, method)
                        }
                        hint.contains("edit") || hint.contains("update") || hint.contains("تعديل") -> {
                            mutEndpoints.putIfAbsent(RouterTaskEntity.TYPE_EDIT_CARD, action)
                            mutMethods.putIfAbsent(RouterTaskEntity.TYPE_EDIT_CARD, method)
                        }
                        else -> {
                            mutEndpoints.putIfAbsent(RouterTaskEntity.TYPE_CREATE_CARD, action)
                            mutMethods.putIfAbsent(RouterTaskEntity.TYPE_CREATE_CARD, method)
                        }
                    }
                }
            }
        }

        val activeUsers = mutableListOf<HotspotActiveUser>()
        val cards = mutableListOf<HotspotCard>()
        val profiles = mutableListOf<HotspotProfile>()
        val nodes = mutableListOf<NetworkNode>()
        val batches = mutableListOf<BatchHistoryEntity>()
        val sessions = mutableListOf<SessionArchiveEntity>()

        (root["tables"] as? JsonArray)?.forEach { tblEl ->
            val tbl = tblEl as? JsonObject ?: return@forEach
            val headers = (tbl["headers"] as? JsonArray)?.mapNotNull {
                (it as? JsonPrimitive)?.contentOrNull?.trim()
            }.orEmpty()
            val rows = (tbl["rows"] as? JsonArray)?.mapNotNull { rEl ->
                val rArr = rEl as? JsonArray ?: return@mapNotNull null
                rArr.map { cEl -> (cEl as? JsonPrimitive)?.contentOrNull?.trim().orEmpty() }
            }.orEmpty()
            classifyAndExtractTable(
                headers = headers,
                rows = rows,
                sourceUrl = pageUrl,
                activeUsers = activeUsers,
                cards = cards,
                profiles = profiles,
                nodes = nodes,
                batches = batches,
                sessions = sessions
            )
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
            batches = batches.distinctBy { it.batchId },
            sessions = sessions.distinctBy { it.sessionId },
            jsonCandidateUrls = candidateUrls,
            navLinks = navLinks,
            endpointMap = PlatformEndpointMap(
                mutationEndpoints = mutEndpoints,
                mutationMethods = mutMethods
            )
        )
    }

    private fun classifyAndExtractTable(
        headers: List<String>,
        rows: List<List<String>>,
        sourceUrl: String,
        activeUsers: MutableList<HotspotActiveUser>,
        cards: MutableList<HotspotCard>,
        profiles: MutableList<HotspotProfile>,
        nodes: MutableList<NetworkNode>,
        batches: MutableList<BatchHistoryEntity>,
        sessions: MutableList<SessionArchiveEntity>
    ) {
        if (rows.isEmpty()) return
        val normalizedHeaders = headers.map { it.lowercase() }
        val joined = normalizedHeaders.joinToString(" | ")
        val urlLower = sourceUrl.lowercase()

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
        val batchIdx = idxOf("batch", "group", "stock", "الدفعة", "المجموعة", "المخزون")
        val countIdx = idxOf("count", "qty", "quantity", "total", "العدد", "الكمية")
        val loginTimeIdx = idxOf("login", "start", "from", "بداية", "دخول")
        val logoutTimeIdx = idxOf("logout", "end", "to", "نهاية", "خروج")

        val isNodeTable = nodeIdx >= 0 && ipIdx >= 0 && userIdx < 0 && passIdx < 0 &&
            (joined.contains("برج") || joined.contains("نقطة") || joined.contains("tower") || joined.contains("node") || joined.contains("access point") || urlLower.contains("node") || urlLower.contains("tower"))
        val isBatchTable = (batchIdx >= 0 && countIdx >= 0 && passIdx < 0) ||
            ((urlLower.contains("batch") || urlLower.contains("stock")) && countIdx >= 0 && passIdx < 0)
        val isProfileTable = (profileIdx >= 0 && (rateIdx >= 0 || priceIdx >= 0) && userIdx < 0 && macIdx < 0) ||
            ((urlLower.contains("profile") || urlLower.contains("package") || urlLower.contains("plan")) && macIdx < 0 && passIdx < 0)
        val isSessionArchiveTable = (loginTimeIdx >= 0 || logoutTimeIdx >= 0 || urlLower.contains("session") || urlLower.contains("history")) &&
            passIdx < 0 && !isBatchTable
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

                isBatchTable -> {
                    val bName = cell(batchIdx).ifBlank { cell(userIdx) }.ifBlank { cell(0) }
                    val cnt = cell(countIdx).replace(Regex("[^0-9]"), "").toIntOrNull() ?: 0
                    if (bName.isNotBlank() && cnt > 0) {
                        batches.add(
                            BatchHistoryEntity(
                                batchId = "plat_batch_${bName.hashCode()}_$rowIdx",
                                name = bName,
                                profileName = cell(profileIdx).ifBlank { "افتراضي" },
                                cardCount = cnt,
                                price = cell(priceIdx)
                            )
                        )
                    }
                }

                isProfileTable -> {
                    val pName = cell(profileIdx).ifBlank { cell(userIdx) }.ifBlank { cell(0) }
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

                isSessionArchiveTable -> {
                    val uName = cell(userIdx).ifBlank { cell(0) }
                    if (uName.isNotBlank()) {
                        sessions.add(
                            SessionArchiveEntity(
                                sessionId = "plat_sess_${uName}_${rowIdx}_${cell(loginTimeIdx)}".take(80),
                                username = uName,
                                ipAddress = cell(ipIdx),
                                macAddress = cell(macIdx),
                                isOnline = false,
                                loginTime = cell(loginTimeIdx),
                                logoutTime = cell(logoutTimeIdx),
                                duration = cell(uptimeIdx),
                                profile = cell(profileIdx),
                                price = cell(priceIdx),
                                nodeName = cell(nodeIdx).ifBlank { "المنصة" }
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
                                comment = cell(commentIdx).ifBlank { cell(batchIdx) },
                                disabled = disabled
                            )
                        )
                    }
                }
            }
        }
    }

    private fun decodeHtmlEntities(input: String): String {
        return input
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .replace(Regex("<[^>]+>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun extractHtmlTablesAndEmbeddedJson(
        htmlBody: String,
        sourceUrl: String,
        activeUsers: MutableList<HotspotActiveUser>,
        cards: MutableList<HotspotCard>,
        profiles: MutableList<HotspotProfile>,
        nodes: MutableList<NetworkNode>,
        batches: MutableList<BatchHistoryEntity>,
        sessions: MutableList<SessionArchiveEntity>
    ): Pair<String, Int?> {
        var foundHost = ""
        var foundPort: Int? = null

        val tableRegex = Regex("<table\\b[^>]*>(.*?)</table>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val trRegex = Regex("<tr\\b[^>]*>(.*?)</tr>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val thRegex = Regex("<th\\b[^>]*>(.*?)</th>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val tdRegex = Regex("<td\\b[^>]*>(.*?)</td>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

        tableRegex.findAll(htmlBody).take(8).forEach { tblMatch ->
            val tblHtml = tblMatch.groupValues[1]
            val headers = mutableListOf<String>()
            val rows = mutableListOf<List<String>>()
            trRegex.findAll(tblHtml).take(320).forEach { trMatch ->
                val trInner = trMatch.groupValues[1]
                val thCells = thRegex.findAll(trInner).map { decodeHtmlEntities(it.groupValues[1]) }.toList()
                if (thCells.isNotEmpty() && headers.isEmpty()) {
                    headers.addAll(thCells)
                } else {
                    val tdCells = tdRegex.findAll(trInner).map { decodeHtmlEntities(it.groupValues[1]) }.toList()
                    if (tdCells.isNotEmpty() && tdCells.any { it.isNotBlank() }) {
                        rows.add(tdCells)
                    }
                }
            }
            if (rows.isNotEmpty()) {
                classifyAndExtractTable(
                    headers = headers,
                    rows = rows,
                    sourceUrl = sourceUrl,
                    activeUsers = activeUsers,
                    cards = cards,
                    profiles = profiles,
                    nodes = nodes,
                    batches = batches,
                    sessions = sessions
                )
            }
        }

        // Also inspect inline <script type="application/json"> or window.__STATE__ JSON literals
        val jsonScriptRegex = Regex(
            "<script\\b[^>]*type=[\"']application/(?:ld\\+)?json[\"'][^>]*>(.*?)</script>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        jsonScriptRegex.findAll(htmlBody).take(6).forEach { m ->
            val rawJson = m.groupValues[1].trim()
            if (rawJson.startsWith("{") || rawJson.startsWith("[")) {
                val hint = parseJsonPayloadIntoEntities(
                    jsonBody = rawJson,
                    sourceUrl = sourceUrl,
                    activeUsers = activeUsers,
                    cards = cards,
                    profiles = profiles,
                    nodes = nodes,
                    batches = batches,
                    sessions = sessions
                )
                if (foundHost.isBlank() && hint.first.isNotBlank()) foundHost = hint.first
                if (foundPort == null && hint.second != null) foundPort = hint.second
            }
        }

        return foundHost to foundPort
    }

    private fun extractBearerAndCsrf(authTokens: Map<String, String>): Pair<String?, String?> {
        val bearerToken = authTokens.entries.firstOrNull { (k, v) ->
            !k.contains("csrf", ignoreCase = true) && v.length >= 12 && !v.startsWith("{")
        }?.value?.removePrefix("Bearer ")?.removePrefix("bearer ")?.trim()
        val csrfToken = authTokens.entries.firstOrNull { (k, _) ->
            k.contains("csrf", ignoreCase = true) || k.contains("xsrf", ignoreCase = true)
        }?.value
        return bearerToken to csrfToken
    }

    /**
     * Multi-page crawler + JSON probe across ALL same-origin platform sections:
     * cards, batches/stock, profiles, active users, sessions, and nodes/towers.
     */
    suspend fun crawlAllPlatformSections(
        portalUrl: String,
        cookieHeader: String,
        extracted: PortalBridgeExtractedData,
        onStepUpdate: (String) -> Unit = {},
        httpClient: OkHttpClient = defaultBridgeHttpClient
    ): PortalBridgeExtractedData = withContext(Dispatchers.IO) {
        val originUri = runCatching { URI(portalUrl) }.getOrNull()
        val originHost = originUri?.host?.lowercase().orEmpty()
        val baseOrigin = if (originUri != null && !originUri.scheme.isNullOrBlank() && originHost.isNotBlank()) {
            val portSuffix = if (originUri.port > 0) ":${originUri.port}" else ""
            "${originUri.scheme}://$originHost$portSuffix"
        } else ""

        val jsonUrlsToProbe = linkedSetOf<String>()
        extracted.jsonCandidateUrls.forEach { candidate ->
            val candHost = runCatching { URI(candidate).host?.lowercase().orEmpty() }.getOrDefault("")
            if (originHost.isBlank() || candHost == originHost) {
                jsonUrlsToProbe.add(candidate)
            }
        }
        if (baseOrigin.isNotBlank()) {
            listOf(
                "/api/dashboard",
                "/api/hotspot/active",
                "/api/hotspot/users",
                "/api/vouchers",
                "/api/cards",
                "/api/batches",
                "/api/stock",
                "/api/profiles",
                "/api/packages",
                "/api/plans",
                "/api/sessions",
                "/api/nodes",
                "/api/towers",
                "/api/routers"
            ).forEach { path -> jsonUrlsToProbe.add("$baseOrigin$path") }
        }

        val pageUrlsToCrawl = linkedSetOf<String>()
        extracted.navLinks.forEach { link ->
            val candHost = runCatching { URI(link).host?.lowercase().orEmpty() }.getOrDefault("")
            if ((originHost.isBlank() || candHost == originHost) && !link.equals(portalUrl, ignoreCase = true)) {
                pageUrlsToCrawl.add(link)
            }
        }

        val (bearerToken, csrfToken) = extractBearerAndCsrf(extracted.authTokens)

        val mergedActive = extracted.activeUsers.toMutableList()
        val mergedCards = extracted.cards.toMutableList()
        val mergedProfiles = extracted.profiles.toMutableList()
        val mergedNodes = extracted.nodes.toMutableList()
        val mergedBatches = extracted.batches.toMutableList()
        val mergedSessions = extracted.sessions.toMutableList()

        val workingCardsUrls = linkedSetOf<String>()
        val workingProfilesUrls = linkedSetOf<String>()
        val workingActiveUrls = linkedSetOf<String>()
        val workingBatchesUrls = linkedSetOf<String>()
        val workingSessionsUrls = linkedSetOf<String>()
        val workingNodesUrls = linkedSetOf<String>()

        var discoveredHost = extracted.discoveredRouterHost
        var discoveredPort = extracted.discoveredApiPort

        fun buildReq(targetUrl: String): Request {
            val reqBuilder = Request.Builder()
                .url(targetUrl)
                .get()
                .header("Accept", "application/json, text/html, text/plain, */*")
            if (cookieHeader.isNotBlank()) reqBuilder.header("Cookie", cookieHeader)
            if (!bearerToken.isNullOrBlank()) reqBuilder.header("Authorization", "Bearer $bearerToken")
            if (!csrfToken.isNullOrBlank()) reqBuilder.header("X-CSRF-TOKEN", csrfToken)
            return reqBuilder.build()
        }

        onStepUpdate("فحص واجهات API وجلب الكروت والباقات والمتصلين...")
        val jsonTargets = jsonUrlsToProbe.take(20)
        val jsonResponses = coroutineScope {
            jsonTargets.map { targetUrl ->
                async {
                    val body = runCatching {
                        httpClient.newCall(buildReq(targetUrl)).execute().use { resp ->
                            if (!resp.isSuccessful) null
                            else {
                                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                                val text = resp.body?.string().orEmpty().trim()
                                if (text.isBlank() || contentType.contains("text/html") || text.startsWith("<")) null
                                else if (text.startsWith("{") || text.startsWith("[")) text else null
                            }
                        }
                    }.getOrNull()
                    targetUrl to body
                }
            }.awaitAll()
        }

        jsonResponses.forEach { (targetUrl, body) ->
            if (body != null) {
                val prevCards = mergedCards.size
                val prevProfs = mergedProfiles.size
                val prevAct = mergedActive.size
                val prevBatches = mergedBatches.size
                val prevSess = mergedSessions.size
                val prevNodes = mergedNodes.size

                val hint = parseJsonPayloadIntoEntities(
                    jsonBody = body,
                    sourceUrl = targetUrl,
                    activeUsers = mergedActive,
                    cards = mergedCards,
                    profiles = mergedProfiles,
                    nodes = mergedNodes,
                    batches = mergedBatches,
                    sessions = mergedSessions
                )
                if (discoveredHost.isBlank() && hint.first.isNotBlank()) discoveredHost = hint.first
                if (discoveredPort == null && hint.second != null) discoveredPort = hint.second

                if (mergedCards.size > prevCards) workingCardsUrls.add(targetUrl)
                if (mergedProfiles.size > prevProfs) workingProfilesUrls.add(targetUrl)
                if (mergedActive.size > prevAct) workingActiveUrls.add(targetUrl)
                if (mergedBatches.size > prevBatches) workingBatchesUrls.add(targetUrl)
                if (mergedSessions.size > prevSess) workingSessionsUrls.add(targetUrl)
                if (mergedNodes.size > prevNodes) workingNodesUrls.add(targetUrl)
            }
        }

        if (pageUrlsToCrawl.isNotEmpty()) {
            onStepUpdate("زحف تلقائي لصفحات المنصة (المخزن والدفعات والباقات والجلسات)...")
            val pageTargets = pageUrlsToCrawl.take(16)
            val pageResponses = coroutineScope {
                pageTargets.map { pageTarget ->
                    async {
                        val content = runCatching {
                            httpClient.newCall(buildReq(pageTarget)).execute().use { resp ->
                                if (!resp.isSuccessful) null
                                else resp.body?.string()?.takeIf { it.isNotBlank() }
                            }
                        }.getOrNull()
                        pageTarget to content
                    }
                }.awaitAll()
            }

            pageResponses.forEach { (pageTarget, content) ->
                if (content != null) {
                    val trimmed = content.trim()
                    val prevCards = mergedCards.size
                    val prevProfs = mergedProfiles.size
                    val prevAct = mergedActive.size
                    val prevBatches = mergedBatches.size
                    val prevSess = mergedSessions.size
                    val prevNodes = mergedNodes.size

                    val hint = if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                        parseJsonPayloadIntoEntities(
                            jsonBody = trimmed,
                            sourceUrl = pageTarget,
                            activeUsers = mergedActive,
                            cards = mergedCards,
                            profiles = mergedProfiles,
                            nodes = mergedNodes,
                            batches = mergedBatches,
                            sessions = mergedSessions
                        )
                    } else {
                        extractHtmlTablesAndEmbeddedJson(
                            htmlBody = trimmed,
                            sourceUrl = pageTarget,
                            activeUsers = mergedActive,
                            cards = mergedCards,
                            profiles = mergedProfiles,
                            nodes = mergedNodes,
                            batches = mergedBatches,
                            sessions = mergedSessions
                        )
                    }
                    if (discoveredHost.isBlank() && hint.first.isNotBlank()) discoveredHost = hint.first
                    if (discoveredPort == null && hint.second != null) discoveredPort = hint.second

                    if (mergedCards.size > prevCards) workingCardsUrls.add(pageTarget)
                    if (mergedProfiles.size > prevProfs) workingProfilesUrls.add(pageTarget)
                    if (mergedActive.size > prevAct) workingActiveUrls.add(pageTarget)
                    if (mergedBatches.size > prevBatches) workingBatchesUrls.add(pageTarget)
                    if (mergedSessions.size > prevSess) workingSessionsUrls.add(pageTarget)
                    if (mergedNodes.size > prevNodes) workingNodesUrls.add(pageTarget)
                }
            }
        }

        // Synthesize batch records from card comments if platform didn't expose an explicit batch table
        if (mergedBatches.isEmpty() && mergedCards.isNotEmpty()) {
            val groupedByBatch = mergedCards
                .filter { it.comment.isNotBlank() }
                .groupBy { it.comment.trim() }
            groupedByBatch.entries.take(40).forEachIndexed { idx, (batchLabel, groupCards) ->
                mergedBatches.add(
                    BatchHistoryEntity(
                        batchId = "crawled_batch_${batchLabel.hashCode()}_$idx",
                        name = batchLabel,
                        profileName = groupCards.firstOrNull()?.profile ?: "افتراضي",
                        cardCount = groupCards.size,
                        price = groupCards.firstOrNull()?.price ?: ""
                    )
                )
            }
        }

        val mutEndpoints = extracted.endpointMap.mutationEndpoints.toMutableMap()
        val mutMethods = extracted.endpointMap.mutationMethods.toMutableMap()
        val firstCardsApi = workingCardsUrls.firstOrNull { it.contains("/api/", true) || it.endsWith(".json", true) }
        if (!firstCardsApi.isNullOrBlank()) {
            val cleanBase = firstCardsApi.substringBefore("?").trimEnd('/')
            mutEndpoints.putIfAbsent(RouterTaskEntity.TYPE_CREATE_CARD, cleanBase)
            mutMethods.putIfAbsent(RouterTaskEntity.TYPE_CREATE_CARD, "POST")
            mutEndpoints.putIfAbsent(RouterTaskEntity.TYPE_EDIT_CARD, "$cleanBase/{id}")
            mutMethods.putIfAbsent(RouterTaskEntity.TYPE_EDIT_CARD, "PUT")
            mutEndpoints.putIfAbsent(RouterTaskEntity.TYPE_DELETE_CARD, "$cleanBase/{id}")
            mutMethods.putIfAbsent(RouterTaskEntity.TYPE_DELETE_CARD, "DELETE")
            mutEndpoints.putIfAbsent(RouterTaskEntity.TYPE_TOGGLE_CARD, "$cleanBase/{id}/toggle")
            mutMethods.putIfAbsent(RouterTaskEntity.TYPE_TOGGLE_CARD, "POST")
        }
        val firstProfsApi = workingProfilesUrls.firstOrNull { it.contains("/api/", true) || it.endsWith(".json", true) }
        if (!firstProfsApi.isNullOrBlank()) {
            val cleanBase = firstProfsApi.substringBefore("?").trimEnd('/')
            mutEndpoints.putIfAbsent(RouterTaskEntity.TYPE_ADD_PROFILE, cleanBase)
            mutMethods.putIfAbsent(RouterTaskEntity.TYPE_ADD_PROFILE, "POST")
            mutEndpoints.putIfAbsent(RouterTaskEntity.TYPE_UPDATE_PROFILE, "$cleanBase/{id}")
            mutMethods.putIfAbsent(RouterTaskEntity.TYPE_UPDATE_PROFILE, "PUT")
            mutEndpoints.putIfAbsent(RouterTaskEntity.TYPE_DELETE_PROFILE, "$cleanBase/{id}")
            mutMethods.putIfAbsent(RouterTaskEntity.TYPE_DELETE_PROFILE, "DELETE")
        }
        val firstActiveApi = workingActiveUrls.firstOrNull { it.contains("/api/", true) || it.endsWith(".json", true) }
        if (!firstActiveApi.isNullOrBlank()) {
            val cleanBase = firstActiveApi.substringBefore("?").trimEnd('/')
            mutEndpoints.putIfAbsent(RouterTaskEntity.TYPE_KICK_USER, "$cleanBase/{id}/kick")
            mutMethods.putIfAbsent(RouterTaskEntity.TYPE_KICK_USER, "POST")
        }

        val updatedMap = PlatformEndpointMap(
            cardsReadUrls = workingCardsUrls.toList(),
            profilesReadUrls = workingProfilesUrls.toList(),
            activeReadUrls = workingActiveUrls.toList(),
            batchesReadUrls = workingBatchesUrls.toList(),
            sessionsReadUrls = workingSessionsUrls.toList(),
            nodesReadUrls = workingNodesUrls.toList(),
            mutationEndpoints = mutEndpoints,
            mutationMethods = mutMethods
        )

        extracted.copy(
            discoveredRouterHost = discoveredHost,
            discoveredApiPort = discoveredPort,
            activeUsers = mergedActive.distinctBy { it.user.ifBlank { it.id } },
            cards = mergedCards.distinctBy { it.name },
            profiles = mergedProfiles.distinctBy { it.name },
            nodes = mergedNodes.distinctBy { it.name.ifBlank { it.ipAddress } },
            batches = mergedBatches.distinctBy { it.name },
            sessions = mergedSessions.distinctBy { it.sessionId },
            endpointMap = updatedMap
        )
    }

    /**
     * Backward-compatible wrapper calling the full multi-page platform crawler.
     */
    suspend fun probePlatformJsonEndpoints(
        portalUrl: String,
        cookieHeader: String,
        extracted: PortalBridgeExtractedData,
        httpClient: OkHttpClient = defaultBridgeHttpClient
    ): PortalBridgeExtractedData = crawlAllPlatformSections(
        portalUrl = portalUrl,
        cookieHeader = cookieHeader,
        extracted = extracted,
        httpClient = httpClient
    )

    internal fun parseJsonPayloadIntoEntities(
        jsonBody: String,
        sourceUrl: String,
        activeUsers: MutableList<HotspotActiveUser>,
        cards: MutableList<HotspotCard>,
        profiles: MutableList<HotspotProfile>,
        nodes: MutableList<NetworkNode>,
        batches: MutableList<BatchHistoryEntity> = mutableListOf(),
        sessions: MutableList<SessionArchiveEntity> = mutableListOf()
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
            for (i in 0 until minOf(arr.size, 600)) {
                val item = arr[i] as? JsonObject ?: continue
                inspectRouterHintObj(item)
                val looksLikeBatch = categoryHint == "batch" ||
                    ((item.containsKey("batch_name") || item.containsKey("batchId") || item.containsKey("card_count") || item.containsKey("quantity")) &&
                        !item.containsKey("mac_address") && !item.containsKey("password"))
                val looksLikeSession = categoryHint == "session" ||
                    ((item.containsKey("login_time") || item.containsKey("logout_time") || item.containsKey("session_id")) &&
                        !item.containsKey("password"))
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

                    looksLikeBatch -> {
                        val bName = item.str("name").ifBlank { item.str("batch_name") }.ifBlank { item.str("title") }
                        val count = item.intVal("card_count", item.intVal("count", item.intVal("quantity", 0)))
                        if (bName.isNotBlank() && count >= 0) {
                            batches.add(
                                BatchHistoryEntity(
                                    batchId = item.str("id").ifBlank { item.str("batchId") }.ifBlank { "json_batch_${i}_$bName" },
                                    name = bName,
                                    profileName = item.str("profile").ifBlank { item.str("package") }.ifBlank { "افتراضي" },
                                    cardCount = count,
                                    price = item.str("price")
                                )
                            )
                        }
                    }

                    looksLikeSession -> {
                        val user = item.str("username").ifBlank { item.str("user") }.ifBlank { item.str("card") }
                        if (user.isNotBlank()) {
                            sessions.add(
                                SessionArchiveEntity(
                                    sessionId = item.str("id").ifBlank { item.str("session_id") }.ifBlank { "json_sess_${i}_$user" },
                                    username = user,
                                    ipAddress = item.str("ip").ifBlank { item.str("ip_address") }.ifBlank { item.str("address") },
                                    macAddress = item.str("mac").ifBlank { item.str("mac_address") },
                                    isOnline = item.boolVal("online", false),
                                    loginTime = item.str("login_time").ifBlank { item.str("start_time") },
                                    logoutTime = item.str("logout_time").ifBlank { item.str("end_time") },
                                    duration = item.str("duration").ifBlank { item.str("uptime") },
                                    bytesIn = item.longVal("bytes_in", item.longVal("rx_bytes", 0L)),
                                    bytesOut = item.longVal("bytes_out", item.longVal("tx_bytes", 0L)),
                                    totalBytes = item.longVal("total_bytes", 0L),
                                    profile = item.str("profile").ifBlank { item.str("package") },
                                    price = item.str("price"),
                                    nodeName = item.str("node").ifBlank { "المنصة" }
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
                    urlLower.contains("batch") || urlLower.contains("stock") -> "batch"
                    urlLower.contains("session") || urlLower.contains("history") -> "session"
                    urlLower.contains("active") || urlLower.contains("online") -> "active"
                    urlLower.contains("profile") || urlLower.contains("package") || urlLower.contains("plan") -> "profile"
                    urlLower.contains("node") || urlLower.contains("tower") || urlLower.contains("router") -> "node"
                    else -> "card"
                }
                ingestArray(element, hint)
            } else if (element is JsonObject) {
                inspectRouterHintObj(element)
                (element["router"] as? JsonObject)?.let { inspectRouterHintObj(it) }
                (element["mikrotik"] as? JsonObject)?.let { inspectRouterHintObj(it) }

                extractArrayFromObject(element, "active", "active_users", "online")?.let { ingestArray(it, "active") }
                extractArrayFromObject(element, "sessions", "session_history", "history")?.let { ingestArray(it, "session") }
                extractArrayFromObject(element, "batches", "stock", "groups")?.let { ingestArray(it, "batch") }
                extractArrayFromObject(element, "cards", "vouchers", "users", "codes")?.let { ingestArray(it, "card") }
                extractArrayFromObject(element, "profiles", "packages", "plans")?.let { ingestArray(it, "profile") }
                extractArrayFromObject(element, "nodes", "towers", "routers", "nas")?.let { ingestArray(it, "node") }
                extractArrayFromObject(element, "data", "items", "rows", "results", "records")?.let { arr ->
                    val hint = when {
                        urlLower.contains("batch") || urlLower.contains("stock") -> "batch"
                        urlLower.contains("session") || urlLower.contains("history") -> "session"
                        urlLower.contains("active") || urlLower.contains("online") -> "active"
                        urlLower.contains("profile") || urlLower.contains("package") || urlLower.contains("plan") -> "profile"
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
     * Executes a single two-way mutation against a discovered or inferred custom platform HTTP endpoint
     * using the saved session cookie/Bearer/CSRF credentials.
     */
    suspend fun executePlatformMutation(
        baseUrl: String,
        endpointMap: PlatformEndpointMap,
        cookieHeader: String,
        authTokensJson: String,
        taskType: String,
        payloadJson: String,
        httpClient: OkHttpClient = defaultBridgeHttpClient
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        val originUri = runCatching { URI(baseUrl) }.getOrNull()
        val originHost = originUri?.host?.lowercase().orEmpty()
        val baseOrigin = if (originUri != null && !originUri.scheme.isNullOrBlank() && originHost.isNotBlank()) {
            val portSuffix = if (originUri.port > 0) ":${originUri.port}" else ""
            "${originUri.scheme}://$originHost$portSuffix"
        } else ""
        if (baseOrigin.isBlank()) {
            return@withContext Result.failure(IllegalStateException("عنوان المنصة الأساسي غير معروف للمزامنة"))
        }

        val payload = runCatching { JSONObject(payloadJson) }.getOrElse { JSONObject() }
        val itemId = payload.optString("id").ifBlank { payload.optString("name") }
        val encodedId = java.net.URLEncoder.encode(itemId, "UTF-8")

        val rawTemplate = endpointMap.mutationEndpoints[taskType] ?: when (taskType) {
            RouterTaskEntity.TYPE_CREATE_CARD -> "$baseOrigin/api/cards"
            RouterTaskEntity.TYPE_EDIT_CARD -> "$baseOrigin/api/cards/{id}"
            RouterTaskEntity.TYPE_DELETE_CARD -> "$baseOrigin/api/cards/{id}"
            RouterTaskEntity.TYPE_TOGGLE_CARD,
            RouterTaskEntity.TYPE_REACTIVATE_CARD,
            RouterTaskEntity.TYPE_VERIFY_ACTIVATE_CARD -> "$baseOrigin/api/cards/{id}/toggle"
            RouterTaskEntity.TYPE_ADD_PROFILE -> "$baseOrigin/api/profiles"
            RouterTaskEntity.TYPE_UPDATE_PROFILE -> "$baseOrigin/api/profiles/{id}"
            RouterTaskEntity.TYPE_DELETE_PROFILE -> "$baseOrigin/api/profiles/{id}"
            RouterTaskEntity.TYPE_KICK_USER -> "$baseOrigin/api/hotspot/active/{id}/kick"
            else -> ""
        }
        if (rawTemplate.isBlank()) {
            return@withContext Result.failure(IllegalStateException("لم يتم اكتشاف مسار API لتنفيذ ($taskType)"))
        }
        val targetUrl = rawTemplate
            .replace("{id}", encodedId)
            .replace("{name}", java.net.URLEncoder.encode(payload.optString("name"), "UTF-8"))

        val method = endpointMap.mutationMethods[taskType] ?: when (taskType) {
            RouterTaskEntity.TYPE_EDIT_CARD, RouterTaskEntity.TYPE_UPDATE_PROFILE -> "PUT"
            RouterTaskEntity.TYPE_DELETE_CARD, RouterTaskEntity.TYPE_DELETE_PROFILE -> "DELETE"
            else -> "POST"
        }

        val authMap = runCatching {
            val obj = JSONObject(authTokensJson)
            buildMap {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    put(k, obj.optString(k))
                }
            }
        }.getOrDefault(emptyMap())
        val (bearerToken, csrfToken) = extractBearerAndCsrf(authMap)

        val bodyPayload = payload.toString().toRequestBody(jsonMediaType)
        val reqBuilder = Request.Builder()
            .url(targetUrl)
            .header("Accept", "application/json, */*")
            .header("X-Requested-With", "XMLHttpRequest")
        if (cookieHeader.isNotBlank()) reqBuilder.header("Cookie", cookieHeader)
        if (!bearerToken.isNullOrBlank()) reqBuilder.header("Authorization", "Bearer $bearerToken")
        if (!csrfToken.isNullOrBlank()) reqBuilder.header("X-CSRF-TOKEN", csrfToken)

        when (method.uppercase()) {
            "DELETE" -> reqBuilder.delete(bodyPayload)
            "PUT" -> reqBuilder.put(bodyPayload)
            "PATCH" -> reqBuilder.patch(bodyPayload)
            else -> reqBuilder.post(bodyPayload)
        }

        runCatching {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.isSuccessful) {
                    Result.success(true)
                } else {
                    Result.failure(IllegalStateException("استجابة المنصة (${resp.code}) أثناء تنفيذ $taskType"))
                }
            }
        }.getOrElse { err ->
            Result.failure(err)
        }
    }

    /**
     * Periodically polls discovered read endpoints for custom platform sessions to keep
     * cards, profiles, active users, and nodes synchronized in real time.
     */
    suspend fun pollPlatformDeltaSync(
        baseUrl: String,
        endpointMap: PlatformEndpointMap,
        cookieHeader: String,
        authTokensJson: String,
        httpClient: OkHttpClient = defaultBridgeHttpClient
    ): PortalBridgeExtractedData? = withContext(Dispatchers.IO) {
        val urls = (
            endpointMap.activeReadUrls +
                endpointMap.cardsReadUrls +
                endpointMap.profilesReadUrls +
                endpointMap.nodesReadUrls +
                endpointMap.batchesReadUrls +
                endpointMap.sessionsReadUrls
            ).distinct().take(12)
        if (urls.isEmpty() && baseUrl.isBlank()) return@withContext null

        val authMap = runCatching {
            val obj = JSONObject(authTokensJson)
            buildMap {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    put(k, obj.optString(k))
                }
            }
        }.getOrDefault(emptyMap())

        val seed = PortalBridgeExtractedData(
            pageUrl = baseUrl,
            authTokens = authMap,
            jsonCandidateUrls = urls,
            navLinks = emptyList(),
            endpointMap = endpointMap
        )
        val result = crawlAllPlatformSections(
            portalUrl = baseUrl,
            cookieHeader = cookieHeader,
            extracted = seed,
            httpClient = httpClient
        )
        if (result.hasExtractedSystemData) result else null
    }

    /**
     * Executes the smart 4-tier bridge from an authenticated WebPortal to the native app system.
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

        onStepUpdate("فحص جلسة المنصة والزحف التلقائي لكل الأقسام...")
        val enrichedSessionData = crawlAllPlatformSections(
            portalUrl = portalUrl,
            cookieHeader = cookieHeader,
            extracted = extractedFromWebView,
            onStepUpdate = onStepUpdate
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
            if (savedConfig != null && savedConfig.routerHost.isNotBlank() && savedConfig.connectionKind != "SESSION_EXTRACTED") {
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

        // Tier 2 & 3: Populate the native system directly from the crawled authenticated platform session
        if (!hasManualOverride && enrichedSessionData.hasExtractedSystemData) {
            onStepUpdate("حفظ وترتيب كافة بيانات المنصة داخل النظام...")
            val targetHost = enrichedSessionData.discoveredRouterHost.ifBlank { portalHost }.ifBlank { serverName }
            val resolvedName = serverName.ifBlank { enrichedSessionData.pageTitle.ifBlank { targetHost } }
            val snapshot = RouterSnapshot(
                ipAddress = targetHost,
                routerName = resolvedName,
                resource = RouterResource(
                    uptime = "متصل عبر المنصة",
                    boardName = "وسيط: $resolvedName",
                    version = "Platform Sync"
                ),
                routerBoard = RouterBoardInfo(model = "مزامنة كاملة عبر المنصة"),
                cards = enrichedSessionData.cards,
                profiles = enrichedSessionData.profiles,
                activeUsers = enrichedSessionData.activeUsers,
                servers = emptyList(),
                nodes = enrichedSessionData.nodes,
                logs = emptyList()
            )
            val counts = buildList {
                if (snapshot.cards.isNotEmpty()) add("${snapshot.cards.size} كرت")
                if (snapshot.profiles.isNotEmpty()) add("${snapshot.profiles.size} باقة")
                if (enrichedSessionData.batches.isNotEmpty()) add("${enrichedSessionData.batches.size} دفعة")
                if (snapshot.activeUsers.isNotEmpty()) add("${snapshot.activeUsers.size} متصل")
                if (enrichedSessionData.sessions.isNotEmpty()) add("${enrichedSessionData.sessions.size} جلسة")
                if (snapshot.nodes.isNotEmpty()) add("${snapshot.nodes.size} برج")
            }.joinToString(" • ")
            return@withContext BridgeAttemptOutcome.SuccessViaPlatformSession(
                snapshot = snapshot,
                summaryText = counts.ifBlank { "بيانات المنصة" },
                endpointMap = enrichedSessionData.endpointMap,
                batches = enrichedSessionData.batches,
                sessions = enrichedSessionData.sessions,
                authTokensJson = JSONObject(enrichedSessionData.authTokens).toString(),
                cookieHeader = cookieHeader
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
                "$lastApiFailureMessage. لم يتم العثور على جداول أو API في المنصة الحالية. افتح لوحة التحكم داخل المنصة أو أدخل بيانات المايكروتك بالأسفل:"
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
