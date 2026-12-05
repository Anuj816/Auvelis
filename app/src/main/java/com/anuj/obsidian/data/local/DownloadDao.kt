package com.anuj.obsidian.data.local

import androidx.room.*
import com.anuj.obsidian.data.model.DownloadTask
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadDao {
    @Query("SELECT * FROM download_tasks ORDER BY startedAt DESC")
    fun getAllTasks(): Flow<List<DownloadTask>>

    @Query("SELECT * FROM download_tasks WHERE status NOT IN ('COMPLETED', 'COMPLETED_WITHOUT_TAGS', 'FAILED', 'CANCELLED') ORDER BY startedAt ASC")
    fun getActiveTasks(): Flow<List<DownloadTask>>

    @Query("SELECT * FROM download_tasks WHERE taskId = :id LIMIT 1")
    suspend fun getTaskById(id: Long): DownloadTask?

    @Query("SELECT * FROM download_tasks WHERE status = 'FAILED' ORDER BY startedAt ASC")
    suspend fun getFailedTasks(): List<DownloadTask>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTask(task: DownloadTask): Long

    @Update
    suspend fun updateTask(task: DownloadTask)

    @Delete
    suspend fun deleteTask(task: DownloadTask)

    @Query("DELETE FROM download_tasks WHERE taskId = :id")
    suspend fun deleteTaskById(id: Long)

    @Query("DELETE FROM download_tasks WHERE status IN ('COMPLETED', 'COMPLETED_WITHOUT_TAGS')")
    suspend fun clearCompletedTasks()
}
