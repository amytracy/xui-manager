package dev.autorasqr.xuimanager.data.transfer

import dev.autorasqr.xuimanager.data.db.ServerEntity
import dev.autorasqr.xuimanager.data.secure.SecretKeys
import dev.autorasqr.xuimanager.data.secure.SecretStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.Proxy
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

// Deliberately separate from TransferBundle: never read SSH credentials or API tokens.
@Serializable
internal class MacProfile(
    val name: String, val host: String, val port: Int, val path: String,
    val version: String, val username: String, val password: String?, val node: Boolean,
)

@Serializable
internal class MacExport(val profiles: List<MacProfile>, val format: String = "xuimac1") {
    fun bytes(): ByteArray {
        require(profiles.isNotEmpty())
        return json.encodeToString(serializer(), this).toByteArray()
            .also { require(it.size <= 1 shl 20) }
    }

    fun frames(): List<String> = TransferCodec.qrCodes(TransferCodec.sealBytes(bytes()))
        .map { "xuimac1:" + it.substringAfter(':') }.also { require(it.size <= 999) }

    companion object {
        private val json = Json { encodeDefaults = true }
        fun from(rows: List<ServerEntity>, secrets: SecretStore) = MacExport(rows.map { row ->
            val p = requireNotNull(row.panel)
            MacProfile(row.name, p.host ?: row.host, p.port, p.webBasePath, p.version, p.username,
                secrets.get(SecretKeys.panelPassword(row.id)), row.masterServerId != null)
        })
    }
}

internal class MacInvite private constructor(
    val ip: String, private val port: Int, private val token: String, private val pin: String,
) {
    val checkCode get() = pin.take(8).uppercase()

    companion object {
        fun parse(qr: String): MacInvite? {
            val f = qr.split(':')
            if (f.size != 5 || f[0] != "xuimwifi1") return null
            val parts = f[1].split('.').map { it.toIntOrNull() ?: return null }
            if (parts.size != 4 || parts.any { it !in 0..255 } || parts.joinToString(".") != f[1]) return null
            if (parts[0] != 10 && !(parts[0] == 172 && parts[1] in 16..31) &&
                !(parts[0] == 192 && parts[1] == 168)) return null
            val port = f[2].toIntOrNull() ?: return null
            if (port !in 1024..65535 || !f[3].matches(Regex("[a-f0-9]{32}")) ||
                !f[4].matches(Regex("[a-f0-9]{64}"))) return null
            return MacInvite(f[1], port, f[3], f[4])
        }
    }

    // Only the exact ephemeral certificate in the scanned QR can receive this POST.
    fun request(bytes: ByteArray, wifi: SocketFactory): Call {
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
                throw CertificateException()
            }
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                val cert = chain.firstOrNull() ?: throw CertificateException()
                val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
                if (digest.joinToString("") { "%02x".format(it) } != pin) throw CertificateException()
            }
        }
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).socketFactory(wifi)
            .sslSocketFactory(tls.socketFactory, trust)
            .hostnameVerifier { host, _ -> host == ip }
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .connectTimeout(8, TimeUnit.SECONDS).readTimeout(125, TimeUnit.SECONDS)
            .callTimeout(130, TimeUnit.SECONDS).build()
        val post = Request.Builder().url("https://$ip:$port/$token")
            .post(bytes.toRequestBody("application/json".toMediaType())).build()
        return client.newCall(post)
    }

    suspend fun send(bytes: ByteArray, wifi: SocketFactory): Boolean = suspendCancellableCoroutine { result ->
        val call = request(bytes, wifi)
        result.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = result.resume(false)
            override fun onResponse(call: Call, response: Response) {
                result.resume(response.use { it.code == 204 })
            }
        })
    }
}
