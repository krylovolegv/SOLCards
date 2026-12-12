package com.lightnotes.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface SyncOutboxDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(event: SyncOutboxEntity)

    @Query("SELECT COUNT(*) FROM sync_outbox")
    suspend fun getOutboxCount(): Int

    @Query("SELECT * FROM sync_outbox WHERE entityId = :entityId ORDER BY localRevision DESC")
    suspend fun getEventsForEntity(entityId: String): List<SyncOutboxEntity>

    @Query("SELECT * FROM sync_outbox WHERE entityId = :entityId AND syncStatus = 'PENDING' AND operationType = 'CREATE' LIMIT 1")
    suspend fun getPendingCreateEvent(entityId: String): SyncOutboxEntity?

    @Query(
        "DELETE FROM sync_outbox WHERE entityId = :entityId AND syncStatus = 'PENDING' AND operationType != 'CREATE' AND eventId != :keepEventId"
    )
    suspend fun coalescePendingEvents(entityId: String, keepEventId: String)

    @Query("DELETE FROM sync_outbox WHERE entityId = :entityId AND syncStatus = 'PENDING'")
    suspend fun clearPendingEventsForEntity(entityId: String)

    @Query("DELETE FROM sync_outbox WHERE eventId IN (SELECT eventId FROM sync_outbox ORDER BY createdAtUtc ASC LIMIT :count)")
    suspend fun deleteOldestEvents(count: Int): Int
}
