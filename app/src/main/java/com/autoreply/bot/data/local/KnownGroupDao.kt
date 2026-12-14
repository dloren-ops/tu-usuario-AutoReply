package com.autoreply.bot.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface KnownGroupDao {

    @Upsert
    suspend fun upsert(entity: KnownGroupEntity)

    /** Inserta un grupo nuevo; si ya existe esa conversacion, no hace nada. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfNew(entity: KnownGroupEntity): Long

    /**
     * Actualiza solo lo que viene de la notificacion (nombre, ultima vez visto,
     * comunidad). No toca la categoria ni el ultimo resultado, que se guardan
     * aparte. Devuelve cuantas filas cambio (0 = el grupo aun no existe).
     */
    @Query(
        "UPDATE known_groups SET packageName = :packageName, groupName = :groupName, " +
            "lastSeenAt = :lastSeenAt, communityParent = :communityParent " +
            "WHERE conversationKey = :conversationKey"
    )
    suspend fun updateFromNotification(
        conversationKey: String,
        packageName: String,
        groupName: String,
        lastSeenAt: Long,
        communityParent: String?
    ): Int

    @Query("SELECT * FROM known_groups ORDER BY lastSeenAt DESC")
    fun observeAll(): Flow<List<KnownGroupEntity>>

    @Query("SELECT * FROM known_groups WHERE conversationKey = :key LIMIT 1")
    suspend fun getByConversationKey(key: String): KnownGroupEntity?

    @Query("UPDATE known_groups SET category = :category WHERE id = :id")
    suspend fun setCategory(id: Long, category: String)

    /**
     * Grupos con ese nombre que aun usan la identificacion vieja (numero interno
     * de la notificacion, sin "|chat:"). Sirve para pasarlos a la permanente.
     */
    @Query(
        "SELECT * FROM known_groups WHERE packageName = :packageName AND groupName = :groupName " +
            "AND conversationKey NOT LIKE '%|chat:%' ORDER BY id"
    )
    suspend fun findLegacyByName(packageName: String, groupName: String): List<KnownGroupEntity>

    @Query("UPDATE known_groups SET conversationKey = :key WHERE id = :id")
    suspend fun setConversationKey(id: Long, key: String)

    @Query("UPDATE known_groups SET lastStatus = :status, lastStatusAt = :at WHERE id = :id")
    suspend fun setStatus(id: Long, status: String, at: Long)

    @Query("DELETE FROM known_groups WHERE lastSeenAt < :cutoff")
    suspend fun deleteOlderThan(cutoff: Long)
}
