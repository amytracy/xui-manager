package dev.autorasqr.xuimanager.ui.inbounds

import dev.autorasqr.xuimanager.domain.model.TlsHost
import dev.autorasqr.xuimanager.domain.model.SelfStealHost
import dev.autorasqr.xuimanager.domain.model.SelfStealProfile
import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.autorasqr.xuimanager.R
import dev.autorasqr.xuimanager.data.deploy.SniPresets
import dev.autorasqr.xuimanager.domain.model.AppError
import dev.autorasqr.xuimanager.domain.model.DEFAULT_FINGERPRINT
import dev.autorasqr.xuimanager.domain.model.DeployState
import dev.autorasqr.xuimanager.domain.model.InboundItem
import dev.autorasqr.xuimanager.domain.model.InboundsSnapshot
import dev.autorasqr.xuimanager.domain.model.SelfStealAction
import dev.autorasqr.xuimanager.domain.model.SelfStealProgress
import dev.autorasqr.xuimanager.domain.model.SniCheck
import dev.autorasqr.xuimanager.domain.model.ValidationField
import dev.autorasqr.xuimanager.domain.repository.InboundRepository
import dev.autorasqr.xuimanager.ui.common.SitePageChoice
import dev.autorasqr.xuimanager.ui.common.asAppError
import dev.autorasqr.xuimanager.ui.navigation.InboundsRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Quick edit of a VLESS + TCP + Reality inbound: its target site and fingerprint. */
data class RealityForm(
    val editingId: Int,
    val sni: String = SniPresets.targets.first(),
    val fingerprint: String = DEFAULT_FINGERPRINT,
    val fieldError: ValidationField? = null,
    val error: AppError? = null,
    val saving: Boolean = false,
    val checking: Boolean = false,
    val check: SniCheck? = null,
    /** Node the inbound lives on, so the site is checked from there; null for the panel's own server. */
    val nodeId: Int? = null,
)

data class SelfStealForm(
    val hosts: List<SelfStealHost>,
    val host: SelfStealHost,
    /** Reality inbounds on port 443 that can be moved onto the decoy site, keeping their clients. */
    val candidates: List<InboundItem>,
    /** Null creates a new inbound. */
    val convertId: Int?,
    val selfStealProfile: SelfStealProfile = SelfStealProfile.VISION,
    val fingerprint: String = DEFAULT_FINGERPRINT,
    val sitePage: SitePageChoice = SitePageChoice(),
)

/** The server hosting a decoy site: this one, or a node's own server. */
data class SitePageTarget(val serverId: Long, val domain: String)

data class InboundsUiState(
    val snapshot: InboundsSnapshot? = null,
    val loading: Boolean = true,
    val error: AppError? = null,
    val busyIds: Set<Int> = emptySet(),
    @param:StringRes val message: Int? = null,
    val addMenu: Boolean = false,
    val realityForm: RealityForm? = null,
    val selfStealForm: SelfStealForm? = null,
    val tlsHost: TlsHost? = null,
    val tlsPort: String = "5432",
    /** "Change page" dialog for an installed decoy site, and whose site it is. */
    val sitePageForm: SitePageChoice? = null,
    val sitePageTarget: SitePageTarget? = null,
    val confirmDelete: InboundItem? = null,
    /** After the last self-steal inbound is deleted: offer to remove the decoy site too. */
    val offerRemoveSite: Boolean = false,
    val selfSteal: SelfStealProgress? = null,
)

@HiltViewModel
class InboundsViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val repository: InboundRepository,
) : ViewModel() {

    val serverId: Long = savedStateHandle.toRoute<InboundsRoute>().serverId
    private val _state = MutableStateFlow(InboundsUiState())
    val state: StateFlow<InboundsUiState> = _state.asStateFlow()

    init {
        refresh()
        viewModelScope.launch {
            var previous: DeployState? = null
            repository.selfStealProgress(serverId).collect { progress ->
                _state.update { it.copy(selfSteal = progress) }
                // Reload once a run finishes so the list shows the new or moved inbound.
                if (previous == DeployState.RUNNING && progress?.state != DeployState.RUNNING) refresh()
                previous = progress?.state
            }
        }
    }

    fun refresh() {
        _state.update { it.copy(loading = true) }
        viewModelScope.launch {
            try {
                val snapshot = repository.load(serverId)
                _state.update { it.copy(snapshot = snapshot, loading = false, error = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = e.asAppError()) }
            }
        }
    }

    fun consumeMessage() = _state.update { it.copy(message = null) }

    fun setEnabled(item: InboundItem, enabled: Boolean) = perform(item.id, if (enabled) R.string.inbound_enabled else R.string.inbound_disabled) {
        repository.setEnabled(serverId, item.id, enabled)
    }

    fun requestDelete(item: InboundItem) = _state.update { it.copy(confirmDelete = item) }
    fun dismissDelete() = _state.update { it.copy(confirmDelete = null) }

    fun confirmDelete() {
        val item = _state.value.confirmDelete ?: return
        _state.update { it.copy(confirmDelete = null) }
        perform(item.id, R.string.inbound_deleted) {
            repository.delete(serverId, item.id)
            val snapshot = _state.value.snapshot
            // Only this server's own site is offered for removal; a node's site stays with the node.
            val ownSite = { it: InboundItem -> it.selfSteal && it.siteServerId == serverId }
            val othersUseSite = snapshot?.items.orEmpty().any { ownSite(it) && it.id != item.id }
            if (ownSite(item) && snapshot?.selfStealPort != null && !othersUseSite) {
                _state.update { it.copy(offerRemoveSite = true) }
            }
        }
    }

    fun dismissRemoveSite() = _state.update { it.copy(offerRemoveSite = false) }

    fun removeSite() {
        _state.update { it.copy(offerRemoveSite = false) }
        repository.removeSelfSteal(serverId)
    }

    // --- add menu ---

    fun openAddMenu() = _state.update { it.copy(addMenu = true) }
    fun closeAddMenu() = _state.update { it.copy(addMenu = false) }

    fun openEditReality(item: InboundItem) {
        val reality = item.reality ?: return
        _state.update {
            it.copy(
                realityForm = RealityForm(
                    editingId = item.id,
                    sni = reality.sni,
                    fingerprint = reality.fingerprint.ifBlank { DEFAULT_FINGERPRINT },
                    nodeId = item.nodeId,
                ),
            )
        }
    }

    fun closeRealityForm() = _state.update { it.copy(realityForm = null) }
    fun onSni(value: String) = editForm { copy(sni = value.trim().lowercase(), fieldError = null, check = null, error = null) }
    fun onFingerprint(value: String) = editForm { copy(fingerprint = value) }

    fun checkSni() {
        val form = _state.value.realityForm ?: return
        editForm { copy(checking = true, check = null, error = null) }
        viewModelScope.launch {
            try {
                val check = repository.checkSni(serverId, form.sni, form.nodeId)
                editForm { copy(checking = false, check = check) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failForm(e.asAppError())
            }
        }
    }

    fun saveReality() {
        val form = _state.value.realityForm ?: return
        editForm { copy(saving = true, error = null) }
        viewModelScope.launch {
            try {
                repository.updateReality(serverId, form.editingId, form.sni, form.fingerprint)
                _state.update { it.copy(realityForm = null, message = R.string.inbound_updated) }
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failForm(e.asAppError())
            }
        }
    }

    // --- self-steal ---

    fun openTls() = _state.update {
        it.copy(addMenu = false, tlsHost = it.snapshot?.tlsHosts?.firstOrNull(), tlsPort = "5432")
    }
    fun selectTlsHost(host: TlsHost?) = _state.update { it.copy(tlsHost = host) }
    fun onTlsPort(value: String) = _state.update { it.copy(tlsPort = value.filter(Char::isDigit).take(5)) }
    fun startTls() {
        val state = _state.value
        val host = state.tlsHost ?: return
        val port = state.tlsPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: return
        selectTlsHost(null)
        repository.installTls(serverId, host, port)
    }

    fun openSelfSteal() {
        val snapshot = _state.value.snapshot ?: return
        val hosts = snapshot.selfStealHosts
        val first = hosts.firstOrNull() ?: return
        val candidates = snapshot.items.filter { it.quickEditable && it.port == 443 && !it.selfSteal && it.nodeId == null }
        val form = SelfStealForm(hosts, first, candidates, candidates.firstOrNull()?.id)
        _state.update { it.copy(addMenu = false, selfStealForm = form) }
    }

    fun onSelfStealHost(host: SelfStealHost) = _state.update { state ->
        val form = state.selfStealForm ?: return@update state
        if (form.host == host) state else state.copy(
            selfStealForm = form.copy(host = host, convertId = null, sitePage = SitePageChoice()),
        )
    }

    fun closeSelfSteal() = _state.update { it.copy(selfStealForm = null) }
    fun onConvert(id: Int?) = _state.update { it.copy(selfStealForm = it.selfStealForm?.copy(convertId = id)) }
    fun onSelfStealProfile(value: SelfStealProfile) = _state.update {
        it.copy(selfStealForm = it.selfStealForm?.copy(selfStealProfile = value, fingerprint = "firefox"))
    }
    fun onSelfStealFingerprint(value: String) = _state.update { it.copy(selfStealForm = it.selfStealForm?.copy(fingerprint = value)) }

    fun onSelfStealPage(page: SitePageChoice) = _state.update {
        it.copy(selfStealForm = it.selfStealForm?.copy(sitePage = page))
    }

    fun startSelfSteal() {
        val form = _state.value.selfStealForm ?: return
        if (form.sitePage.invalid) return
        _state.update { it.copy(selfStealForm = null) }
        repository.installSelfSteal(serverId, form.host, form.convertId, form.fingerprint, form.sitePage.bytes, form.selfStealProfile)
    }

    // --- decoy page of an installed site ---

    /** The decoy site of [item]'s server, or this server's own site without one. */
    fun openSitePage(item: InboundItem? = null) {
        val target = if (item?.siteServerId != null && item.siteDomain != null) {
            SitePageTarget(item.siteServerId, item.siteDomain)
        } else {
            _state.value.snapshot?.domain?.let { SitePageTarget(serverId, it) } ?: return
        }
        _state.update { it.copy(sitePageForm = SitePageChoice(), sitePageTarget = target) }
    }

    fun closeSitePage() = _state.update { it.copy(sitePageForm = null, sitePageTarget = null) }

    fun onSitePage(page: SitePageChoice) = _state.update {
        if (it.sitePageForm == null) it else it.copy(sitePageForm = page)
    }

    /** Uploads the chosen page; with none chosen the site gets a fresh random template. */
    fun applySitePage() {
        val page = _state.value.sitePageForm ?: return
        val target = _state.value.sitePageTarget ?: return
        if (page.invalid) return
        _state.update { it.copy(sitePageForm = null, sitePageTarget = null) }
        repository.updateSitePage(serverId, page.bytes, target.serverId)
    }

    fun dismissSelfStealProgress() = repository.clearSelfStealProgress(serverId)

    val selfStealRunning: Boolean get() = _state.value.selfSteal?.state == DeployState.RUNNING

    private fun perform(id: Int, @StringRes success: Int, action: suspend () -> Unit) {
        _state.update { it.copy(busyIds = it.busyIds + id) }
        viewModelScope.launch {
            try {
                action()
                _state.update { it.copy(busyIds = it.busyIds - id, message = success) }
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(busyIds = it.busyIds - id, error = e.asAppError()) }
            }
        }
    }

    private fun editForm(transform: RealityForm.() -> RealityForm) =
        _state.update { it.copy(realityForm = it.realityForm?.transform()) }

    private fun failForm(error: AppError) = editForm {
        if (error is AppError.Validation) copy(saving = false, checking = false, fieldError = error.field)
        else copy(saving = false, checking = false, error = error)
    }

    companion object {
        val SelfStealProgress.isInstall: Boolean get() = action == SelfStealAction.INSTALL
    }
}
