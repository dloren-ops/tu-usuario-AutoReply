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
        // Se actualiza solo lo que trae la notificacion, en una sola orden: la
        // categoria (la elige el usuario) y el ultimo resultado nunca se pisan,
        // aunque se esten guardando al mismo tiempo.
        val updated = dao.updateFromNotification(
            conversationKey = group.conversationKey,
            packageName = group.packageName,
            groupName = group.groupName,
            lastSeenAt = group.lastSeenAt,
            communityParent = group.communityParent
        )
        if (updated == 0) {
            dao.insertIfNew(group.copy(id = 0).toEntity())
        }
    }

    suspend fun setCategory(groupId: Long, category: GroupCategory) {
        dao.setCategory(groupId, category.name)
    }

    /** Guarda que paso con el ultimo mensaje del grupo (ver KnownGroup.lastStatus). */
    suspend fun setStatus(groupId: Long, status: String, at: Long) {
        dao.setStatus(groupId, status, at)
    }

    suspend fun getByConversationKey(key: String): KnownGroup? {
        return dao.getByConversationKey(key)?.toDomain()
    }

    suspend fun pruneOld(maxAgeMillis: Long) {
        val cutoff = System.currentTimeMillis() - maxAgeMillis
        dao.deleteOlderThan(cutoff)
    }
}
