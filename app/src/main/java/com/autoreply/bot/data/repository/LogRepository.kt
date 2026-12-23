package com.autoreply.bot.data.repository

import androidx.sqlite.db.SimpleSQLiteQuery
import com.autoreply.bot.data.local.LogDao
import com.autoreply.bot.data.local.toDomain
import com.autoreply.bot.data.local.toEntity
import com.autoreply.bot.domain.model.ReplyLog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class LogRepository(private val dao: LogDao) {

    val recentLogs: Flow<List<ReplyLog>> =
        dao.observeRecent().map { list -> list.map { it.toDomain() } }

    /**
     * Total de respuestas enviadas desde que se instalo la app.
     *
     * No se cuentan las filas: el registro solo guarda las mas recientes. Se lee
     * el contador interno del id autoincremental, que SQLite sube con cada
     * respuesta y no baja al borrar filas. Va como consulta directa porque Room
     * no admite la tabla sqlite_sequence en @Query.
     */
    val totalSent: Flow<Long> = dao.observeNumber(SimpleSQLiteQuery(TOTAL_SENT_SQL))

    suspend fun add(log: ReplyLog) {
        dao.insert(log.toEntity())
        dao.trim()
    }

    suspend fun clear() = dao.clear()

    private companion object {
        const val TOTAL_SENT_SQL =
            "SELECT COALESCE((SELECT seq FROM sqlite_sequence WHERE name = 'reply_logs'), 0)"
    }
}
