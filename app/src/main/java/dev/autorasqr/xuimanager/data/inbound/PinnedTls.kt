package dev.autorasqr.xuimanager.data.inbound

import dev.autorasqr.xuimanager.data.geo.Flags
import dev.autorasqr.xuimanager.data.panel.InboundSpec
import dev.autorasqr.xuimanager.data.panel.PanelApi
import dev.autorasqr.xuimanager.data.panel.PanelJson.string
import dev.autorasqr.xuimanager.domain.model.AppError
import dev.autorasqr.xuimanager.domain.model.AppException
import dev.autorasqr.xuimanager.domain.model.InboundProtocol
import dev.autorasqr.xuimanager.domain.model.InboundTransport
import kotlinx.serialization.json.*

/** Only file references are sent to the panel. Client exports contain just the leaf hash. */
class PinnedTls(val certFile: String, private val keyFile: String, val pin: String) {
    init {
        require(certFile.isNotBlank() && keyFile.isNotBlank() && pin.matches(Regex("[a-f0-9]{64}")))
    }

    fun spec(port: Int, flag: String, nodeId: Int?) = InboundSpec(
        remark = Flags.prefix(REMARK, flag), port = port, protocol = InboundProtocol.VLESS,
        transport = InboundTransport.TCP, reality = null, path = "", shadowsocksPassword = null,
        nodeId = nodeId, pinnedTls = this,
    )

    fun serverSettings() = buildJsonObject {
        put("serverName", "")
        put("rejectUnknownSni", false)
        put("enableSessionResumption", true)
        putJsonArray("alpn") { add("postgresql") }
        putJsonArray("certificates") {
            addJsonObject {
                put("certificateFile", certFile)
                put("keyFile", keyFile)
                put("usage", "encipherment")
                put("oneTimeLoading", false)
            }
        }
        putJsonObject("settings") {
            put("fingerprint", "unsafe")
            putJsonArray("pinnedPeerCertSha256") { add(pin) }
        }
    }

    companion object {
        const val REMARK = "xui-manager-tls-postgresql"
        const val PORT = 5432
        fun matches(remark: String) = Flags.strip(remark) == REMARK

        suspend fun fromPanel(api: PanelApi): PinnedTls {
            val settings = api.settings()
            val cert = settings.string("webCertFile").orEmpty()
            val key = settings.string("webKeyFile").orEmpty()
            if (cert.isBlank() || key.isBlank()) throw AppException(AppError.PanelError("Missing panel TLS certificate files"))
            val pin = api.certHash(cert, "").firstOrNull()?.trim()?.replace(":", "")?.lowercase()
            if (pin == null || !pin.matches(Regex("[a-f0-9]{64}"))) {
                throw AppException(AppError.PanelError("Missing SHA-256 certificate fingerprint"))
            }
            return PinnedTls(cert, key, pin)
        }
    }
}
