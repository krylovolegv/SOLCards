package com.lightnotes.app.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface FolderDao {

    @Query("SELECT * FROM folders WHERE deleted_at_utc IS NULL ORDER BY name ASC")
    fun getAllFolders(): Flow<List<FolderEntity>>

    @Query("SELECT * FROM folders WHERE deleted_at_utc IS NULL ORDER BY name ASC")
    suspend fun getAllFoldersSync(): List<FolderEntity>

    @Query("SELECT * FROM folders WHERE global_id = :globalId AND deleted_at_utc IS NULL LIMIT 1")
    suspend fun getFolderByGlobalId(globalId: String): FolderEntity?

    @Query("SELECT * FROM folders WHERE id = :id AND deleted_at_utc IS NULL LIMIT 1")
    suspend fun getFolderById(id: Long): FolderEntity?

    @Query("SELECT * FROM folders WHERE LOWER(name) = LOWER(:name) AND deleted_at_utc IS NULL LIMIT 1")
    suspend fun getFolderByName(name: String): FolderEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(folder: FolderEntity): Long

    @Update
    suspend fun update(folder: FolderEntity): Int

    @Delete
    suspend fun delete(folder: FolderEntity): Int
}
