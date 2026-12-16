package com.autoreply.bot.data.repository

import com.autoreply.bot.data.local.KnownGroupDao
import com.autoreply.bot.data.local.KnownGroupEntity
import com.autoreply.bot.data.local.toDomain
import com.autoreply.bot.data.local.toEntity
import com.autoreply.bot.domain.ConversationParser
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

    /**
     * Registra el grupo de una notificacion y lo devuelve (con su id).
     *
     * [KnownGroup.conversationKey] es la identificacion PERMANENTE del chat; si
     * el grupo estaba guardado con la vieja ([legacyKey], el numero interno de
     * la notificacion, que puede cambiar) se le cambia la clave CONSERVANDO su
     * id, su categoria y su lugar en las reglas. Si no se encuentra por la clave
     * vieja (porque cambio) se busca por nombre entre los que aun usan la vieja.
     */
    suspend fun register(group: KnownGroup, legacyKey: String): KnownGroup? {
        val stableKey = group.conversationKey
        if (stableKey != legacyKey && dao.getByConversationKey(stableKey) == null) {
            val old = dao.getByConversationKey(legacyKey)
                ?.takeIf { !it.conversationKey.contains(STABLE_MARK) }
                ?: findLegacyByName(group.packageName, group.groupName)
            if (old != null) dao.setConversationKey(old.id, stableKey)
        }
        upsert(group)
        return getByConversationKey(stableKey)
    }

    /**
     * Grupo guardado con la identificacion vieja cuyo nombre, ya limpio, es el
     * mismo. Las versiones viejas guardaban nombres como
     * "Grupo (28 mensajes): ~ Persona"; se comparan sin contador ni remitente.
     */
    private suspend fun findLegacyByName(packageName: String, groupName: String): KnownGroupEntity? {
        val wanted = ConversationParser.comparableGroupName(groupName)
        if (wanted.isEmpty()) return null
        return dao.findLegacy(packageName).firstOrNull { ConversationParser.comparableGroupName(it.groupName) == wanted }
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

    companion object {
        /** Marca de las claves permanentes: "<app>|chat:<id del chat>". */
        const val STABLE_MARK = "|chat:"

        fun stableKey(packageName: String, chatId: String): String = packageName + STABLE_MARK + chatId
    }

    suspend fun pruneOld(maxAgeMillis: Long) {
        val cutoff = System.currentTimeMillis() - maxAgeMillis
        dao.deleteOlderThan(cutoff)
    }
}
