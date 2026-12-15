package com.example.data

import androidx.room.Database
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import android.content.Context
import com.example.models.TaskStatus
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "download_tasks")
data class DownloadTaskEntity(
    @PrimaryKey val taskId: String,
    val name: String,
    val url: String,
    val resolvedUrl: String,
    val packId: String,
    val status: String,
    val createdAt: Long,
    val completedAt: Long = 0L,
    val localPath: String,
    val publicUri: String = "",
    val fileSize: Long = -1L,
    val downloadedBytes: Long = 0L,
    val category: String,
    val supportsRange: Boolean = false,
    val subworkerCount: Int = 8,
    val headersJson: String = "{}",
    val filesJson: String = "[]",
    val chunksJson: String = "[]",
    val fallbackUrlsJson: String = "[]",
    val badgeNote: String? = null,
    val isM3u8Live: Boolean = false,
    val checksumType: String = "",
    val checksumExpected: String = "",
    val checksumActual: String = "",
    val errorMessage: String? = null
) {
    val taskStatus: TaskStatus
        get() = runCatching { TaskStatus.valueOf(status) }.getOrDefault(TaskStatus.PAUSED)

    val progressFraction: Float
        get() = when {
            taskStatus == TaskStatus.COMPLETED -> 1f
            fileSize > 0L -> (downloadedBytes.toFloat() / fileSize.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
}

@Dao
interface TaskDao {
    @Query("SELECT * FROM download_tasks ORDER BY createdAt DESC")
    fun observeAllTasks(): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM download_tasks WHERE taskId = :taskId LIMIT 1")
    suspend fun getById(taskId: String): DownloadTaskEntity?

    @Query("SELECT * FROM download_tasks WHERE status = :status ORDER BY createdAt ASC")
    suspend fun getByStatus(status: String): List<DownloadTaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(task: DownloadTaskEntity)

    @Update
    suspend fun update(task: DownloadTaskEntity)

    @Query("UPDATE download_tasks SET status = :status, errorMessage = :errorMessage WHERE taskId = :taskId")
    suspend fun updateStatus(taskId: String, status: String, errorMessage: String? = null)

    @Query("UPDATE download_tasks SET downloadedBytes = :downloaded, fileSize = :fileSize, chunksJson = :chunksJson WHERE taskId = :taskId")
    suspend fun updateProgress(taskId: String, downloaded: Long, fileSize: Long, chunksJson: String)

    @Query("UPDATE download_tasks SET filesJson = :filesJson, downloadedBytes = :downloaded WHERE taskId = :taskId")
    suspend fun updateFilesProgress(taskId: String, filesJson: String, downloaded: Long)

    @Query("UPDATE download_tasks SET status = :status, completedAt = :completedAt, downloadedBytes = :downloaded, fileSize = :fileSize, publicUri = :publicUri, localPath = :localPath, errorMessage = NULL WHERE taskId = :taskId")
    suspend fun markCompleted(
        taskId: String,
        status: String,
        completedAt: Long,
        downloaded: Long,
        fileSize: Long,
        publicUri: String,
        localPath: String
    )

    @Query("UPDATE download_tasks SET checksumType = :type, checksumExpected = :expected, checksumActual = :actual WHERE taskId = :taskId")
    suspend fun updateChecksum(taskId: String, type: String, expected: String, actual: String)

    @Query("UPDATE download_tasks SET url = :newUrl, resolvedUrl = :newUrl, headersJson = :headersJson, errorMessage = NULL WHERE taskId = :taskId")
    suspend fun relinkTask(taskId: String, newUrl: String, headersJson: String)

    @Query("DELETE FROM download_tasks WHERE taskId = :taskId")
    suspend fun deleteById(taskId: String)

    @Query("DELETE FROM download_tasks WHERE status = 'COMPLETED'")
    suspend fun deleteCompleted()
}

@Database(entities = [DownloadTaskEntity::class], version = 1, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun taskDao(): TaskDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "ghost_downloader.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}

class TaskRepository(private val dao: TaskDao) {
    val tasks: Flow<List<DownloadTaskEntity>> = dao.observeAllTasks()

    suspend fun getTask(taskId: String): DownloadTaskEntity? = dao.getById(taskId)
    suspend fun getWaitingTasks(): List<DownloadTaskEntity> = dao.getByStatus(TaskStatus.WAITING.name)
    suspend fun getRunningTasks(): List<DownloadTaskEntity> = dao.getByStatus(TaskStatus.RUNNING.name)
    suspend fun saveTask(task: DownloadTaskEntity) = dao.upsert(task)
    suspend fun updateStatus(taskId: String, status: TaskStatus, error: String? = null) =
        dao.updateStatus(taskId, status.name, error)

    suspend fun updateProgress(taskId: String, downloaded: Long, fileSize: Long, chunksJson: String) =
        dao.updateProgress(taskId, downloaded, fileSize, chunksJson)

    suspend fun updateFilesProgress(taskId: String, filesJson: String, downloaded: Long) =
        dao.updateFilesProgress(taskId, filesJson, downloaded)

    suspend fun markCompleted(
        taskId: String,
        downloaded: Long,
        fileSize: Long,
        publicUri: String,
        localPath: String
    ) = dao.markCompleted(
        taskId = taskId,
        status = TaskStatus.COMPLETED.name,
        completedAt = System.currentTimeMillis(),
        downloaded = downloaded,
        fileSize = fileSize,
        publicUri = publicUri,
        localPath = localPath
    )

    suspend fun updateChecksum(taskId: String, type: String, expected: String, actual: String) =
        dao.updateChecksum(taskId, type, expected, actual)

    suspend fun relinkTask(taskId: String, newUrl: String, headersJson: String) =
        dao.relinkTask(taskId, newUrl, headersJson)

    suspend fun deleteTask(taskId: String) = dao.deleteById(taskId)
    suspend fun clearCompleted() = dao.deleteCompleted()
}
