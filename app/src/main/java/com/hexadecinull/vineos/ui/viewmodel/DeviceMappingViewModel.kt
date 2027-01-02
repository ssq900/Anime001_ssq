package com.hexadecinull.vineos.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hexadecinull.vineos.data.models.DeviceKind
import com.hexadecinull.vineos.data.models.DeviceMappingMode
import com.hexadecinull.vineos.data.models.VMInstance
import com.hexadecinull.vineos.data.repository.InstanceFeatureRepository
import com.hexadecinull.vineos.data.repository.InstanceRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class DeviceMappingUiState(val instance: VMInstance? = null, val mappings: Map<DeviceKind, DeviceMappingMode> = emptyMap())

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class DeviceMappingViewModel @Inject constructor(
    private val instanceRepo: InstanceRepository,
    private val featureRepo: InstanceFeatureRepository,
) : ViewModel() {
    private val instanceIdFlow = MutableStateFlow("")

    val uiState: StateFlow<DeviceMappingUiState> = instanceIdFlow.flatMapLatest { id ->
        if (id.isBlank()) {
            flowOf(DeviceMappingUiState())
        } else {
            combine(instanceRepo.observeAll(), featureRepo.deviceMappings(id)) { all, mappings ->
                DeviceMappingUiState(instance = all.find { it.id == id }, mappings = mappings)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DeviceMappingUiState())

    fun load(id: String) {
        instanceIdFlow.value = id
    }

    fun setMode(kind: DeviceKind, mode: DeviceMappingMode) {
        val id = instanceIdFlow.value
        if (id.isBlank()) return
        viewModelScope.launch { featureRepo.setDeviceMapping(id, kind, mode) }
    }
}
