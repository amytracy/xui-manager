package dev.autorasqr.xuimanager.data.inbound

import dev.autorasqr.xuimanager.data.deploy.DeployConfig
import dev.autorasqr.xuimanager.data.panel.InboundJson
import dev.autorasqr.xuimanager.data.panel.PanelInbound
import dev.autorasqr.xuimanager.data.panel.PanelJson.array
import dev.autorasqr.xuimanager.data.panel.PanelJson.string
import dev.autorasqr.xuimanager.domain.model.InboundTransport
import dev.autorasqr.xuimanager.domain.model.SelfStealProfile
import kotlinx.serialization.json.*

/** Build a client config from an allowlist. Never serialize the panel record or the server key. */
internal object SelfStealJson {
    private val random = dev.autorasqr.xuimanager.data.deploy.RandomTokens()
    private val muxProfiles = setOf(SelfStealProfile.RAW_MUX, SelfStealProfile.RAW_MUX_KEEP)

    fun usesMux(remark: String): Boolean = PinnedTls.matches(remark) || DeployConfig.profile(remark) in muxProfiles

    // 3x-ui v3 has one flow per client. A Mux binding requires an empty flow.
    fun flowOverride(inbounds: List<PanelInbound>): String? {
        if (inbounds.any { it.supportsVision && PinnedTls.matches(it.remark) }) return ""
        val profiles = inbounds.filter { it.supportsVision }.mapNotNull { DeployConfig.profile(it.remark) }
        return when {
            profiles.any { it in muxProfiles } -> ""
            SelfStealProfile.VISION in profiles -> DeployConfig.VISION_FLOW
            else -> null
        }
    }

    fun flow(inbounds: List<PanelInbound>): String = flowOverride(inbounds)
        ?: if (inbounds.any { it.supportsVision }) DeployConfig.VISION_FLOW else ""

    private fun JsonObject.required(key: String) = requireNotNull(string(key)?.takeIf { it.isNotBlank() })

    fun build(
        raw: JsonObject, email: String, record: JsonObject?, finalMask: Boolean = false,
        tlsHost: String? = null, tls: PinnedTls? = null,
    ): String {
        val inbound = requireNotNull(InboundJson.summary(Json, raw))
        require(inbound.protocol == "vless")
        val profile = DeployConfig.profile(inbound.remark)
        val xhttp = profile?.transport == InboundTransport.XHTTP
        require(if (xhttp) inbound.network == "xhttp" else inbound.supportsVision)
        val stream = raw.getValue("streamSettings").jsonObject
        val info = inbound.reality
        val domain = if (tls != null) {
            require(PinnedTls.matches(inbound.remark) && inbound.security == "tls")
            val config = stream.getValue("tlsSettings").jsonObject
            val cert = config.getValue("certificates").jsonArray.single().jsonObject
            require(cert.string("certificateFile") == tls.certFile)
            require(config.array("alpn")?.singleOrNull() == JsonPrimitive("postgresql"))
            requireNotNull(tlsHost).also { require(it.isNotBlank()) }
        } else {
            require(profile != null && info != null && info.isLoopback)
            info.serverNames.first().also { require(it.isNotBlank()) }
        }
        val client = record ?: raw.getValue("settings").jsonObject.array("clients").orEmpty()
            .map { it.jsonObject }.single { it.string("email") == email }
        require(client.string("email") == email)
        val uuid = client.required(if (record == null) "id" else "uuid")
        val mux = tls != null || profile in muxProfiles
        val flow = if (xhttp) "" else client.string("flow").orEmpty()
        require(!mux || flow.isEmpty())
        val fragment = when (profile) {
            SelfStealProfile.RAW_MUX_KEEP -> "fragment-mux"
            SelfStealProfile.XHTTP_XMUX_1 -> "fragment-xh"
            null, SelfStealProfile.XHTTP, SelfStealProfile.XHTTP_XMUX_2 -> null
            else -> "fragment"
        }
        val tcp = buildJsonObject {
            if (mux) {
                put("tcpKeepAliveIdle", 10)
                put("tcpKeepAliveInterval", 5)
                put("tcpUserTimeout", 5000)
            } else if (profile == SelfStealProfile.XHTTP_XMUX_1) put("tcpUserTimeout", 8000)
        }
        return buildJsonObject {
            put("remarks", inbound.remark)
            putJsonArray("inbounds") {
                addJsonObject {
                    put("listen", "127.0.0.1")
                    put("port", 10808)
                    put("protocol", "socks")
                    putJsonObject("settings") {
                        put("udp", true)
                        put("auth", "password")
                        putJsonArray("accounts") {
                            addJsonObject {
                                put("user", "local")
                                put("pass", random.alphanumeric(24))
                            }
                        }
                    }
                }
            }
            putJsonArray("outbounds") {
                addJsonObject {
                    put("tag", "proxy")
                    put("protocol", "vless")
                    putJsonObject("settings") {
                        putJsonArray("vnext") {
                            addJsonObject {
                                put("address", domain)
                                put("port", inbound.port)
                                putJsonArray("users") {
                                    addJsonObject {
                                        put("id", uuid)
                                        put("encryption", "none")
                                        if (tls != null || flow.isNotEmpty()) put("flow", flow)
                                    }
                                }
                            }
                        }
                    }
                    if (mux) putJsonObject("mux") {
                        put("enabled", true)
                        put("concurrency", if (tls == null) 1 else 2)
                        if (tls == null) {
                            put("xudpConcurrency", 4)
                            put("xudpProxyUDP443", "reject")
                        }
                    }
                    putJsonObject("streamSettings") {
                        put("security", if (tls == null) "reality" else "tls")
                        put("network", if (xhttp) "xhttp" else "raw")
                        if (tls != null) putJsonObject("tlsSettings") {
                            put("fingerprint", "unsafe")
                            put("enableSessionResumption", true)
                            put("pinnedPeerCertSha256", tls.pin)
                            putJsonArray("alpn") { add("postgresql") }
                            if (dev.autorasqr.xuimanager.domain.usecase.HostValidator.isHostname(domain)) put("serverName", domain)
                        } else putJsonObject("realitySettings") {
                            val reality = stream.getValue("realitySettings").jsonObject
                            put("fingerprint", requireNotNull(info).fingerprint.ifBlank { "firefox" })
                            put("serverName", domain)
                            put("publicKey", reality.getValue("settings").jsonObject.required("publicKey"))
                            put("shortId", reality.getValue("shortIds").jsonArray.first().jsonPrimitive.content)
                        }
                        if (xhttp) putJsonObject("xhttpSettings") {
                            put("path", stream.getValue("xhttpSettings").jsonObject.required("path"))
                            put("mode", "packet-up")
                            val single = profile == SelfStealProfile.XHTTP_XMUX_1
                            if (single || profile == SelfStealProfile.XHTTP_XMUX_2) putJsonObject("extra") {
                                putJsonObject("xmux") {
                                    put("maxConnections", if (single) 1 else 2)
                                    put("maxConcurrency", 0)
                                    put("cMaxReuseTimes", 0)
                                    put("hMaxRequestTimes", if (single) "5000-8000" else "600-900")
                                    put("hMaxReusableSecs", "1800-3000")
                                    put("hKeepAlivePeriod", if (single) 15 else 0)
                                }
                            }
                        }
                        if (fragment != null && finalMask) putJsonObject("finalmask") {
                            putJsonArray("tcp") {
                                addJsonObject {
                                    put("type", "fragment")
                                    putJsonObject("settings") {
                                        put("packets", "tlshello")
                                        put("length", "83")
                                        put("delay", "0")
                                        putJsonArray("lengths") { add("83") }
                                        putJsonArray("delays") { add("0") }
                                    }
                                }
                            }
                        }
                        if (fragment != null && (!finalMask || tcp.isNotEmpty())) putJsonObject("sockopt") {
                            if (!finalMask) put("dialerProxy", fragment)
                            tcp.forEach { (k, v) -> put(k, v) }
                        }
                    }
                }
                if (fragment != null && !finalMask) addJsonObject {
                    put("tag", fragment)
                    put("protocol", "freedom")
                    putJsonObject("settings") {
                        putJsonObject("fragment") {
                            put("packets", "tlshello")
                            put("length", "83")
                            put("interval", "0")
                        }
                    }
                    if (fragment != "fragment") putJsonObject("streamSettings") { put("sockopt", tcp) }
                }
            }
        }.toString()
    }
}
