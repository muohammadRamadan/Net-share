package com.example.service

import com.example.model.BridgeRuntimeState
import com.example.model.HotspotCredentials
import com.example.model.VpnInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

object BridgeStateHolder {

    private val _state = MutableStateFlow(BridgeRuntimeState())
    val state: StateFlow<BridgeRuntimeState> = _state.asStateFlow()

    @Volatile
    var onClearLogsRequested: (() -> Unit)? = null

    fun update(transform: (BridgeRuntimeState) -> BridgeRuntimeState) {
        _state.update(transform)
    }

    fun updateVpnInfo(info: VpnInfo) {
        _state.update { current ->
            val updatedCreds: HotspotCredentials = if (
                current.credentials.hostIp.isNullOrBlank() ||
                current.credentials.hostIp == "0.0.0.0"
            ) {
                current.credentials.copy(hostIp = info.localShareIp ?: current.credentials.hostIp)
            } else {
                current.credentials
            }
            current.copy(vpnInfo = info, credentials = updatedCreds)
        }
    }

    fun clearError() {
        _state.update { it.copy(errorMessage = null) }
    }
}
