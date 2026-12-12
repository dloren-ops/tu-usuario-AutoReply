package com.autoreply.bot.ui.groups

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.autoreply.bot.data.repository.KnownGroupRepository
import com.autoreply.bot.domain.model.GroupCategory
import com.autoreply.bot.domain.model.KnownGroup
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class GroupsViewModel(
    private val knownGroupRepository: KnownGroupRepository
) : ViewModel() {

    val groups: StateFlow<List<KnownGroup>> = knownGroupRepository.groups.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    fun setCategory(group: KnownGroup, category: GroupCategory) {
        viewModelScope.launch { knownGroupRepository.setCategory(group.id, category) }
    }
}
