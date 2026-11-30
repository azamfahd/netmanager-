package com.example

import com.example.data.network.BridgeAttemptOutcome
import com.example.data.network.MikrotikRepository
import com.example.data.network.PlatformBridgeEngine
import com.example.data.network.PortalBridgeExtractedData
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean

class PlatformBridgeEngineTest {

    private fun readRosWord(inp: InputStream): String {
        val first = inp.read()
        if (first <= 0) return ""
        val len = when {
            (first and 0x80) == 0 -> first
            (first and 0xC0) == 0x80 -> ((first and 0x3F) shl 8) or inp.read()
            else -> first
        }
        val bytes = ByteArray(len)
        var off = 0
        while (off < len) {
            val r = inp.read(bytes, off, len - off)
            if (r <= 0) break
            off += r
        }
        return String(bytes, 0, off, Charsets.UTF_8)
    }

    private fun readRosSentence(inp: InputStream): List<String> {
        val list = mutableListOf<String>()
        while (true) {
            val w = readRosWord(inp)
            if (w.isEmpty()) break
            list.add(w)
        }
        return list
    }

    private fun writeRosWord(out: OutputStream, word: String) {
        val b = word.toByteArray(Charsets.UTF_8)
        if (b.size < 0x80) {
            out.write(b.size)
        } else {
            out.write((b.size shr 8) or 0x80)
            out.write(b.size and 0xFF)
        }
        out.write(b)
    }

    private fun writeRosSentence(out: OutputStream, words: List<String>) {
        words.forEach { writeRosWord(out, it) }
        out.write(0)
        out.flush()
    }

    @Test
    fun parseInspectionJson_extractsArabicAndEnglishTablesTokensAndRouterHints() {
        val rawEval = """
            {
              "pageUrl": "https://panel.example.com/hotspot/dashboard",
              "pageTitle": "لوحة تحكم الشبكة",
              "discoveredHost": "10.20.30.1",
              "discoveredPort": 8730,
              "tokens": {
                "auth_token": "tok_secret_1234567890",
                "csrf_meta": "csrf_abc"
              },
              "candidateUrls": [
                "https://panel.example.com/api/v1/active"
              ],
              "tables": [
                {
                  "headers": ["المشترك", "IP", "MAC", "الوقت", "السيرفر"],
                  "rows": [
                    ["ali_101", "10.0.0.55", "AA:BB:CC:DD:EE:01", "2h15m", "Tower-A"]
                  ]
                },
                {
                  "headers": ["الكود", "كلمة المرور", "الباقة", "السعر"],
                  "rows": [
                    ["998877", "1234", "500MB", "200"]
                  ]
                },
                {
                  "headers": ["الباقة", "السرعة", "السعر"],
                  "rows": [
                    ["VIP-10M", "10M/10M", "5000"]
                  ]
                }
              ]
            }
        """.trimIndent()

        val extracted = PlatformBridgeEngine.parseInspectionJson(rawEval, "https://panel.example.com")
        assertEquals("10.20.30.1", extracted.discoveredRouterHost)
        assertEquals(8730, extracted.discoveredApiPort)
        assertEquals("tok_secret_1234567890", extracted.authTokens["auth_token"])
        assertEquals(1, extracted.activeUsers.size)
        assertEquals("ali_101", extracted.activeUsers.first().user)
        assertEquals("AA:BB:CC:DD:EE:01", extracted.activeUsers.first().macAddress)
        assertEquals("Tower-A", extracted.activeUsers.first().nodeName)
        assertEquals(1, extracted.cards.size)
        assertEquals("998877", extracted.cards.first().name)
        assertEquals("500MB", extracted.cards.first().profile)
        assertEquals(1, extracted.profiles.size)
        assertEquals("VIP-10M", extracted.profiles.first().name)
        assertTrue(extracted.hasExtractedSystemData)
    }

    @Test
    fun probePlatformJsonEndpoints_sendsCookiesAndBearerOnlyToSameOriginAndMapsData() = runBlocking {
        val thirdPartyTouched = AtomicBoolean(false)
        val thirdPartyServer = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val thirdPartyThread = Thread {
            runCatching {
                thirdPartyServer.accept().use {
                    thirdPartyTouched.set(true)
                }
            }
        }.apply { isDaemon = true; start() }

        val platformServer = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val receivedAuth = StringBuilder()
        val receivedCookie = StringBuilder()
        val serverThread = Thread {
            while (!platformServer.isClosed) {
                val sock = runCatching { platformServer.accept() }.getOrNull() ?: break
                sock.use { client ->
                    val reader = client.getInputStream().bufferedReader()
                    val firstLine = reader.readLine().orEmpty()
                    val headers = mutableListOf<String>()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        headers.add(line)
                    }
                    headers.forEach { h ->
                        if (h.startsWith("Authorization:", ignoreCase = true)) {
                            receivedAuth.append(h.substringAfter(":").trim())
                        }
                        if (h.startsWith("Cookie:", ignoreCase = true)) {
                            receivedCookie.append(h.substringAfter(":").trim())
                        }
                    }
                    val body = if (firstLine.contains("/api/hotspot/active")) {
                        """
                        {
                          "router": { "router_ip": "172.16.88.1", "api_port": 8728 },
                          "active": [
                            { "username": "ahmed_77", "ip": "172.16.88.12", "mac_address": "11:22:33:44:55:66", "uptime": "45m" }
                          ],
                          "cards": [
                            { "code": "CARD500", "password": "777", "profile": "Gold" }
                          ]
                        }
                        """.trimIndent()
                    } else {
                        """{}"""
                    }
                    val resp = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
                    client.getOutputStream().write(resp.toByteArray())
                    client.getOutputStream().flush()
                }
            }
        }.apply { isDaemon = true; start() }

        try {
            val port = platformServer.localPort
            val thirdPort = thirdPartyServer.localPort
            val initial = PortalBridgeExtractedData(
                pageUrl = "http://127.0.0.1:$port/panel",
                authTokens = mapOf("jwt_token" to "jwt_abc_999999999"),
                jsonCandidateUrls = listOf(
                    "http://127.0.0.1:$port/api/hotspot/active",
                    "http://evil.localhost:$thirdPort/steal"
                )
            )
            val result = PlatformBridgeEngine.probePlatformJsonEndpoints(
                portalUrl = "http://127.0.0.1:$port/panel",
                cookieHeader = "SESSION=sess_xyz",
                extracted = initial
            )

            assertFalse("Third-party host must never receive cookies/tokens", thirdPartyTouched.get())
            assertEquals("Bearer jwt_abc_999999999", receivedAuth.toString())
            assertEquals("SESSION=sess_xyz", receivedCookie.toString())
            assertEquals("172.16.88.1", result.discoveredRouterHost)
            assertEquals(8728, result.discoveredApiPort)
            assertEquals(1, result.activeUsers.size)
            assertEquals("ahmed_77", result.activeUsers.first().user)
            assertEquals(1, result.cards.size)
            assertEquals("CARD500", result.cards.first().name)
        } finally {
            platformServer.close()
            thirdPartyServer.close()
            serverThread.join(500)
            thirdPartyThread.join(500)
        }
    }

    @Test
    fun bridgePlatformToSystem_succeedsViaSessionOrPromptsQuickDetailsOrConnectsViaApi() = runBlocking {
        val repo = MikrotikRepository()

        // Case 1: API unavailable, rich DOM data -> SuccessViaPlatformSession
        val sessionOutcome = PlatformBridgeEngine.bridgePlatformToSystem(
            portalUrl = "https://127.0.0.1:65000/dashboard",
            serverName = "منصة السحابة",
            portalUsername = "owner",
            portalPassword = "pw",
            cookieHeader = "",
            extractedFromWebView = PlatformBridgeEngine.parseInspectionJson(
                """{"tables":[{"headers":["الكود","الباقة"],"rows":[["554433","1GB"]]}]}""",
                "https://127.0.0.1:65000/dashboard"
            ),
            savedConfig = null,
            repository = repo
        )
        assertTrue(sessionOutcome is BridgeAttemptOutcome.SuccessViaPlatformSession)
        val snap = (sessionOutcome as BridgeAttemptOutcome.SuccessViaPlatformSession).snapshot
        assertEquals(1, snap.cards.size)
        assertEquals("554433", snap.cards.first().name)

        // Case 2: No API open & blank page -> NeedsRouterDetails prefilled
        val promptOutcome = PlatformBridgeEngine.bridgePlatformToSystem(
            portalUrl = "https://127.0.0.1:65000/login",
            serverName = "منصة السحابة",
            portalUsername = "owner",
            portalPassword = "pw",
            cookieHeader = "",
            extractedFromWebView = PortalBridgeExtractedData(pageUrl = "https://127.0.0.1:65000/login"),
            savedConfig = null,
            repository = repo
        )
        assertTrue(promptOutcome is BridgeAttemptOutcome.NeedsRouterDetails)
        val details = promptOutcome as BridgeAttemptOutcome.NeedsRouterDetails
        assertEquals("127.0.0.1", details.prefillHost)
        assertEquals("owner", details.prefillUsername)

        // Case 3: Manual override / linked RouterOS API socket succeeds -> SuccessViaApi
        val apiServer = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val apiThread = Thread {
            while (!apiServer.isClosed) {
                val client = runCatching { apiServer.accept() }.getOrNull() ?: break
                Thread {
                    client.use { sock ->
                        val inp = sock.getInputStream()
                        val out = sock.getOutputStream()
                        while (true) {
                            val req = readRosSentence(inp)
                            if (req.isEmpty()) break
                            val cmd = req.firstOrNull().orEmpty()
                            when {
                                cmd == "/login" -> {
                                    writeRosSentence(out, listOf("!done"))
                                }
                                cmd.startsWith("/system/resource/print") -> {
                                    writeRosSentence(out, listOf("!re", "=uptime=1d", "=version=7.15", "=board-name=RB5009", "=cpu-load=5", "=free-memory=1000", "=total-memory=2000"))
                                    writeRosSentence(out, listOf("!done"))
                                }
                                cmd.startsWith("/system/identity/print") -> {
                                    writeRosSentence(out, listOf("!re", "=name=PlatformLinkedRouter"))
                                    writeRosSentence(out, listOf("!done"))
                                }
                                cmd.startsWith("/ip/hotspot/active/print") -> {
                                    writeRosSentence(out, listOf("!re", "=.id=*1", "=user=bridgeUser", "=address=10.0.0.9", "=mac-address=AA:11:22:33:44:55", "=uptime=10m", "=bytes-in=100", "=bytes-out=200"))
                                    writeRosSentence(out, listOf("!done"))
                                }
                                cmd.startsWith("/ip/hotspot/user/profile/print") -> {
                                    writeRosSentence(out, listOf("!re", "=.id=*p1", "=name=2Mbps", "=rate-limit=2M/2M"))
                                    writeRosSentence(out, listOf("!done"))
                                }
                                else -> writeRosSentence(out, listOf("!done"))
                            }
                        }
                    }
                }.apply { isDaemon = true; start() }
            }
        }.apply { isDaemon = true; start() }

        try {
            val apiOutcome = PlatformBridgeEngine.bridgePlatformToSystem(
                portalUrl = "https://panel.example.com/routers",
                serverName = "منصة السحابة",
                portalUsername = "owner",
                portalPassword = "pw",
                cookieHeader = "",
                extractedFromWebView = PortalBridgeExtractedData(),
                savedConfig = null,
                manualOverrideHost = "127.0.0.1",
                manualOverridePort = apiServer.localPort,
                manualOverrideUser = "admin",
                manualOverridePass = "secret",
                manualOverrideUseHttps = false,
                repository = repo
            )
            assertTrue(apiOutcome is BridgeAttemptOutcome.SuccessViaApi)
            val apiSuccess = apiOutcome as BridgeAttemptOutcome.SuccessViaApi
            assertEquals("127.0.0.1", apiSuccess.usedHost)
            assertEquals(apiServer.localPort, apiSuccess.usedPort)
            assertTrue(repo.activeUsers.value.any { it.user == "bridgeUser" })
        } finally {
            apiServer.close()
            apiThread.join(500)
        }
    }
}
