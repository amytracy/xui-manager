package dev.autorasqr.xuimanager.data.inbound

import dev.autorasqr.xuimanager.data.deploy.DeployConfig
import dev.autorasqr.xuimanager.data.panel.*
import dev.autorasqr.xuimanager.domain.model.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class SelfStealJsonTest {
    private fun inbound(profile: SelfStealProfile): JsonObject {
        val spec = InboundSpec(
            "🇪🇺 " + DeployConfig.SELFSTEAL_REMARK + profile.suffix, 8444, InboundProtocol.VLESS,
            profile.transport, RealityParams("127.0.0.1:8443", "test.example", "private-test", "public-test", "01", "firefox"),
            "/test", null, packetUp = true,
        )
        return buildJsonObject {
            put("protocol", "vless")
            put("port", spec.port)
            put("remark", spec.remark)
            put("id", 1)
            put("streamSettings", InboundJson.streamSettings(spec))
            putJsonObject("settings") {
                putJsonArray("clients") {
                    addJsonObject { put("email", "other"); put("id", "other-id") }
                    addJsonObject { put("email", "test"); put("id", "test-id") }
                }
            }
        }
    }

    @Test fun finalMaskReplacesOnlyTheFragmentDialer() {
        for (profile in SelfStealProfile.entries) {
            val text = SelfStealJson.build(inbound(profile), "test", null, finalMask = true)
            val out = Json.parseToJsonElement(text).jsonObject.getValue("outbounds").jsonArray
            val stream = out.single().jsonObject.getValue("streamSettings").jsonObject
            assertFalse(text.contains("dialerProxy"))
            if (profile == SelfStealProfile.XHTTP || profile == SelfStealProfile.XHTTP_XMUX_2) {
                assertFalse("finalmask" in stream)
            } else {
                val mask = stream.getValue("finalmask").jsonObject.getValue("tcp").jsonArray.single().jsonObject
                assertEquals(JsonPrimitive("fragment"), mask["type"])
                val settings = mask.getValue("settings").jsonObject
                assertEquals(JsonPrimitive("tlshello"), settings["packets"])
                assertEquals(JsonPrimitive("83"), settings["length"])
                assertEquals(JsonPrimitive("0"), settings["delay"])
                if (profile == SelfStealProfile.XHTTP_XMUX_1) {
                    assertEquals(JsonPrimitive(8000), stream.getValue("sockopt").jsonObject["tcpUserTimeout"])
                }
            }
        }
    }

    @Test fun pinnedTlsOnMainAndNode() {
        for (node in listOf(null, 5)) {
            val pin = (if (node == null) "a" else "b").repeat(64)
            val tls = PinnedTls("/cert-test", "/key-test", pin)
            val spec = tls.spec(5432, "🇪🇺", node)
            val raw = buildJsonObject {
                put("id", 1)
                put("remark", spec.remark)
                put("port", spec.port)
                put("protocol", "vless")
                if (node != null) put("nodeId", node)
                put("streamSettings", InboundJson.streamSettings(spec))
            }
            val ib = InboundJson.summary(Json, raw)!!
            assertEquals("tls", ib.security)
            assertEquals("", SelfStealJson.flow(listOf(ib)))
            val record = buildJsonObject { put("email", "test"); put("uuid", "test-user") }
            val host = if (node == null) "192.0.2.1" else "192.0.2.2"
            val text = SelfStealJson.build(raw, "test", record, true, host, tls)
            for (key in listOf("privateKey", "/key-test", "/cert-test", "serverName", "realitySettings", "finalmask", "xudpConcurrency")) {
                assertFalse(key, text.contains(key))
            }
            val proxy = Json.parseToJsonElement(text).jsonObject.getValue("outbounds").jsonArray.single().jsonObject
            val stream = proxy.getValue("streamSettings").jsonObject
            assertEquals(JsonPrimitive("raw"), stream["network"])
            assertEquals(JsonPrimitive("tls"), stream["security"])
            val settings = stream.getValue("tlsSettings").jsonObject
            assertEquals(JsonPrimitive("unsafe"), settings["fingerprint"])
            assertEquals(JsonPrimitive(pin), settings["pinnedPeerCertSha256"])
            assertEquals(JsonPrimitive("postgresql"), settings.getValue("alpn").jsonArray.single())
            assertEquals(JsonPrimitive(true), settings["enableSessionResumption"])
            assertEquals(JsonPrimitive(2), proxy.getValue("mux").jsonObject["concurrency"])
            val target = proxy.getValue("settings").jsonObject.getValue("vnext").jsonArray.single().jsonObject
            assertEquals(JsonPrimitive(host), target["address"])
            assertEquals(JsonPrimitive(5432), target["port"])
            assertEquals(JsonPrimitive(""), target.getValue("users").jsonArray.single().jsonObject["flow"])
            assertThrows(IllegalArgumentException::class.java) {
                SelfStealJson.build(raw, "test", record, tlsHost = host, tls = PinnedTls("/other", "/key", pin))
            }
        }
    }

    @Test fun allPresets() {
        for (profile in SelfStealProfile.entries) {
            val raw = inbound(profile)
            val flow = SelfStealJson.flow(listOf(InboundJson.summary(Json, raw)!!))
            assertEquals(profile == SelfStealProfile.VISION, flow == DeployConfig.VISION_FLOW)
            val record = buildJsonObject {
                put("email", "test")
                put("uuid", "test-id")
                put("flow", flow)
                put("password", "private-test")
            }
            val text = SelfStealJson.build(raw, "test", record)
            assertFalse(text.contains("private-test"))
            assertFalse(text.contains("routing"))
            assertTrue(text.contains("test-id"))
            assertTrue(text.contains("public-test"))
            val out = Json.parseToJsonElement(text).jsonObject.getValue("outbounds").jsonArray
            val proxy = out.first().jsonObject
            val stream = proxy.getValue("streamSettings").jsonObject
            val frag = profile !in setOf(SelfStealProfile.XHTTP, SelfStealProfile.XHTTP_XMUX_2)
            assertEquals(if (frag) 2 else 1, out.size)
            if (frag) assertEquals(out.last().jsonObject["tag"], stream.getValue("sockopt").jsonObject["dialerProxy"])
            assertEquals(profile.name.startsWith("RAW_MUX"), "mux" in proxy)
            assertEquals(profile == SelfStealProfile.VISION, text.contains(DeployConfig.VISION_FLOW))
            if (profile.transport == InboundTransport.XHTTP) {
                val x = stream.getValue("xhttpSettings").jsonObject
                assertEquals(JsonPrimitive("packet-up"), x["mode"])
                assertEquals(JsonPrimitive("/test"), x["path"])
                val n = x["extra"]?.jsonObject?.get("xmux")?.jsonObject?.get("maxConnections")
                assertEquals(profile.name.substringAfter("XMUX_", "").toIntOrNull()?.let { JsonPrimitive(it) }, n)
            }
        }
    }

    @Test fun nodeProfileUsesNodeDomainAndAssignedPort() {
        val raw = JsonObject(inbound(SelfStealProfile.XHTTP_FRAGMENT) + ("nodeId" to JsonPrimitive(7)))
        val exported = Json.parseToJsonElement(SelfStealJson.build(raw, "test", null)).jsonObject
        val proxy = exported.getValue("outbounds").jsonArray.first().jsonObject
        val server = proxy.getValue("settings").jsonObject.getValue("vnext").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("test.example"), server["address"])
        assertEquals(JsonPrimitive(8444), server["port"])
        assertFalse("nodeId" in proxy)
    }

    @Test fun embeddedClientsAreIsolated() {
        val raw = inbound(SelfStealProfile.XHTTP)
        val text = SelfStealJson.build(raw, "test", null)
        assertTrue(text.contains("test-id"))
        assertFalse(text.contains("other-id"))
        assertThrows(IllegalArgumentException::class.java) {
            SelfStealJson.build(raw, "test", buildJsonObject { put("email", "other") })
        }
    }
}
