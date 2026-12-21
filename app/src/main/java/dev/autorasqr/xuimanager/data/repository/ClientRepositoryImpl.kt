package dev.autorasqr.xuimanager.data.repository

import dev.autorasqr.xuimanager.data.panel.PanelClient
import dev.autorasqr.xuimanager.domain.model.BulkAttachment
import dev.autorasqr.xuimanager.data.panel.InboundJson
import dev.autorasqr.xuimanager.data.db.ServerDao
import dev.autorasqr.xuimanager.data.inbound.PinnedTls
import dev.autorasqr.xuimanager.data.inbound.SelfStealJson
import dev.autorasqr.xuimanager.data.error.ioMapped
import dev.autorasqr.xuimanager.data.panel.ClientChanges
import dev.autorasqr.xuimanager.data.panel.NewClient
import dev.autorasqr.xuimanager.data.panel.PanelApi
import dev.autorasqr.xuimanager.data.panel.PanelApiProvider
import dev.autorasqr.xuimanager.data.panel.PanelInbound
import dev.autorasqr.xuimanager.domain.model.AppError
import dev.autorasqr.xuimanager.domain.model.AppException
import dev.autorasqr.xuimanager.domain.model.Client
import dev.autorasqr.xuimanager.domain.model.ClientDraft
import dev.autorasqr.xuimanager.domain.model.ClientsSnapshot
import dev.autorasqr.xuimanager.domain.model.InboundSummary
import dev.autorasqr.xuimanager.domain.model.ValidationField
import dev.autorasqr.xuimanager.domain.repository.ClientRepository
import dev.autorasqr.xuimanager.domain.usecase.ClientDraftValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ClientRepositoryImpl @Inject constructor(
    private val panels: PanelApiProvider,
    private val serverDao: ServerDao,
) : ClientRepository {

    override suspend fun load(serverId: Long): ClientsSnapshot = ioMapped {
        val (server, api) = panels.forServer(serverId)
        coroutineScope {
            val clients = async { api.listClients() }
            val inbounds = async { api.listInbounds() }
            val online = async {
                try {
                    api.onlineEmails()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptySet()
                }
            }
            val onlineEmails = online.await()
            ClientsSnapshot(
                clients = clients.await()
                    .map { it.toClient(it.email in onlineEmails) }
                    .sortedBy { it.email.lowercase() },
                inbounds = inbounds.await().filter(::canHoldClients).map(::summary),
                multiInbound = api.capabilities.multiInboundClients,
                defaultInboundId = server.panel?.defaultInboundId,
            )
        }
    }

    override suspend fun attachAll(serverId: Long, plan: BulkAttachment) = ioMapped {
        if (plan.additions == 0) return@ioMapped
        val (_, api) = panels.forServer(serverId)
        if (!api.capabilities.multiInboundClients) throw AppException(AppError.Validation(ValidationField.INBOUNDS))
        val available = api.listInbounds().filter(::canHoldClients).map { it.id }.toSet()
        if (!available.containsAll(plan.selected)) throw AppException(AppError.NoInbound)
        val current = api.listClients().map { it.toClient(false) }
        val groups = plan.missing(current).entries.groupBy({ it.value }, { it.key })
        for ((ids, emails) in groups) {
            for (batch in emails.chunked(100)) api.bulkAttach(batch, ids)
        }
    }

    override suspend fun createClient(serverId: Long, draft: ClientDraft) = ioMapped {
        val (_, api) = panels.forServer(serverId)
        val existing = api.listClients().map { it.email }
        val inbounds = resolveInbounds(api, draft.inboundIds)
        ClientDraftValidator.validate(draft, existing)?.let { throw AppException(AppError.Validation(it)) }
        api.addClient(
            NewClient(
                email = draft.email,
                subId = draft.subId,
                totalBytes = draft.totalBytes,
                expiryTime = draft.expiryTime,
                flow = SelfStealJson.flow(inbounds),
                inboundIds = inbounds.map { it.id },
                enabled = draft.enabled,
            ),
        )
    }

    override suspend fun updateClient(serverId: Long, originalEmail: String, draft: ClientDraft) = ioMapped {
        val (_, api) = panels.forServer(serverId)
        val clients = api.listClients()
        val previous = clients.firstOrNull { it.email == originalEmail }
        val others = clients.map { it.email }.filterNot { it.equals(originalEmail, ignoreCase = true) }
        val inbounds = resolveInbounds(api, draft.inboundIds)
        ClientDraftValidator.validate(draft, others, previous?.email, previous?.subId)?.let { throw AppException(AppError.Validation(it)) }
        api.updateClient(
            originalEmail,
            ClientChanges(
                email = draft.email,
                subId = draft.subId,
                totalBytes = draft.totalBytes,
                expiryTime = draft.expiryTime,
                enabled = draft.enabled,
                flowOverride = SelfStealJson.flowOverride(inbounds),
                inboundIds = inbounds.map { it.id },
            ),
        )
    }

    override suspend fun deleteClient(serverId: Long, email: String) = ioMapped {
        panels.forServer(serverId).second.deleteClient(email)
    }

    override suspend fun setEnabled(serverId: Long, email: String, enabled: Boolean) = ioMapped {
        panels.forServer(serverId).second.setClientEnabled(email, enabled)
    }

    override suspend fun resetTraffic(serverId: Long, email: String) = ioMapped {
        panels.forServer(serverId).second.resetClientTraffic(email)
    }

    override suspend fun selfStealJson(serverId: Long, inboundId: Int, email: String, finalMask: Boolean): String = ioMapped {
        val (_, api) = panels.forServer(serverId)
        require(api.listClients().any { it.email == email && inboundId in it.inboundIds })
        val raw = api.getInbound(inboundId)
        val ib = requireNotNull(InboundJson.summary(kotlinx.serialization.json.Json, raw))
        val client = api.vlessClient(email)
        if (PinnedTls.matches(ib.remark)) {
            val hostId = ib.nodeId?.let { nodeId ->
                serverDao.nodesOf(serverId).single { it.nodeId == nodeId && it.panel != null }.id
            } ?: serverId
            val (host, local) = panels.forServer(hostId)
            if (ib.nodeId != null) require(api.listNodes().any {
                it.id == ib.nodeId && !it.transitive && it.address.equals(host.panelHost, true) && it.port == host.panel?.port
            })
            SelfStealJson.build(raw, email, client, tlsHost = host.host, tls = PinnedTls.fromPanel(local))
        } else SelfStealJson.build(raw, email, client, finalMask)
    }

    override suspend fun subscriptionUrl(serverId: Long, subId: String): String = ioMapped {
        val (server, api) = panels.forServer(serverId)
        api.subscriptionSettings().url(server.panelHost, subId)
    }

    /** Checks the requested inbounds exist and, on 2.x, that there is exactly one. */
    private suspend fun resolveInbounds(api: PanelApi, ids: List<Int>): List<PanelInbound> {
        if (ids.isEmpty()) throw AppException(AppError.Validation(ValidationField.INBOUNDS))
        val available = api.listInbounds().associateBy { it.id }
        val selected = ids.distinct().map { id -> available[id] ?: throw AppException(AppError.NoInbound) }
        if (!api.capabilities.multiInboundClients && selected.size != 1) {
            throw AppException(AppError.Validation(ValidationField.INBOUNDS))
        }
        return selected
    }

    /** Protocols whose clients the app can create; others (socks, wireguard, …) are left to the web panel. */
    private fun canHoldClients(inbound: PanelInbound) = inbound.protocol in setOf("vless", "vmess", "trojan", "shadowsocks")

    private fun summary(inbound: PanelInbound) = InboundSummary(
        id = inbound.id,
        remark = inbound.remark,
        protocol = inbound.protocol,
        port = inbound.port,
        network = inbound.network,
        security = inbound.security,
    )
}

private fun PanelClient.toClient(online: Boolean) = Client(
    email = email, enabled = enabled, subId = subId, totalBytes = totalBytes,
    expiryTime = expiryTime, up = up, down = down, online = online, inboundIds = inboundIds, comment = comment,
)
