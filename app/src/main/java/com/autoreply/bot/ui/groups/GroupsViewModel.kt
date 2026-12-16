package com.autoreply.bot.ui.groups

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.autoreply.bot.data.repository.KnownGroupRepository
import com.autoreply.bot.data.settings.SettingsRepository
import com.autoreply.bot.domain.model.GroupCategory
import com.autoreply.bot.domain.model.KnownGroup
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class GroupsViewModel(
    private val knownGroupRepository: KnownGroupRepository,
    private val settingsRepository: SettingsRepository
) : ViewModel() {

    /** Interruptor general "Responder en grupos" (el mismo que esta en Ajustes). */
    val replyToGroups: StateFlow<Boolean> = settingsRepository.settings
        .map { it.replyToGroups }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initialValue = false)

    fun setReplyToGroups(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setReplyToGroups(enabled) }
    }

    val groups: StateFlow<List<KnownGroup>> = knownGroupRepository.groups.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    fun setCategory(group: KnownGroup, category: GroupCategory) {
        viewModelScope.launch { knownGroupRepository.setCategory(group.id, category) }
    }
}
