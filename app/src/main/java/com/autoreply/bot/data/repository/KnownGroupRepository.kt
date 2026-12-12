package com.autoreply.bot.data.repository

import com.autoreply.bot.data.local.KnownGroupDao
import com.autoreply.bot.data.local.toDomain
import com.autoreply.bot.data.local.toEntity
import com.autoreply.bot.domain.model.GroupCategory
import com.autoreply.bot.domain.model.KnownGroup
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class KnownGroupRepository(private val dao: KnownGroupDao) {

    val groups: Flow<List<KnownGroup>> = dao.observeAll().map { list -> list.map { it.toDomain() } }

    /**
     * Guarda el grupo o, si ya existe (misma conversacion), actualiza su nombre y
     * la ultima vez visto CONSERVANDO su id (las reglas guardan ese id).
     *
     * Antes se insertaba siempre con id=0: si el grupo ya existia, la
     * actualizacion no encontraba la fila y el nombre quedaba viejo para siempre.
     */
    suspend fun upsert(group: KnownGroup) {
        val existing = dao.getByConversationKey(group.conversationKey)
        // La categoria la elige el usuario: nunca la pisa una notificacion nueva.
        val toSave = if (existing != null) {
            group.copy(id = existing.id, category = GroupCategory.fromStored(existing.category))
        } else {
            group.copy(id = 0)
        }
        dao.upsert(toSave.toEntity())
    }

    suspend fun setCategory(groupId: Long, category: GroupCategory) {
        dao.setCategory(groupId, category.name)
    }

    suspend fun getByConversationKey(key: String): KnownGroup? {
        return dao.getByConversationKey(key)?.toDomain()
    }

    suspend fun pruneOld(maxAgeMillis: Long) {
        val cutoff = System.currentTimeMillis() - maxAgeMillis
        dao.deleteOlderThan(cutoff)
    }
}
