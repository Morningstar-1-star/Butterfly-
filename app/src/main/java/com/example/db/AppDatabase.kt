package com.example.db

import android.content.Context
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
data class OfflineDownloadEntity(
    val videoId: String,
    val title: String,
    val channelName: String,
    val thumbnailUrl: String? = null,
    val localFilePath: String = "",
    val qualityLabel: String = "Auto",
    val totalBytes: Long = 0L,
    val downloadedBytes: Long = 0L,
    val status: String = "COMPLETED",
    val timestamp: Long = System.currentTimeMillis(),
)

/** Lightweight JSON-backed DAO replacing Room/KSP for offline downloads persistence. */
class UserDataDao(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val serializer = ListSerializer(OfflineDownloadEntity.serializer())
    private val lock = Any()
    private val _downloads = MutableStateFlow(loadFromDisk())

    fun getOfflineDownloadsFlow(): Flow<List<OfflineDownloadEntity>> = _downloads.asStateFlow()

    suspend fun getDownloadById(videoId: String): OfflineDownloadEntity? =
        synchronized(lock) { _downloads.value.firstOrNull { it.videoId == videoId } }

    suspend fun insertOrUpdateDownload(entity: OfflineDownloadEntity) {
        synchronized(lock) {
            val next = _downloads.value.filterNot { it.videoId == entity.videoId } + entity
            val sorted = next.sortedByDescending { it.timestamp }
            _downloads.value = sorted
            saveToDisk(sorted)
        }
    }

    suspend fun deleteDownload(videoId: String) {
        synchronized(lock) {
            val next = _downloads.value.filterNot { it.videoId == videoId }
            _downloads.value = next
            saveToDisk(next)
        }
    }

    private fun loadFromDisk(): List<OfflineDownloadEntity> = runCatching {
        if (!file.isFile) return emptyList()
        json.decodeFromString(serializer, file.readText())
    }.getOrDefault(emptyList())

    private fun saveToDisk(list: List<OfflineDownloadEntity>) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.encodeToString(serializer, list))
            tmp.renameTo(file)
        }
    }
}

class AppDatabase private constructor(context: Context) {
    private val dao = UserDataDao(File(context.filesDir, "offline_downloads.json"))

    fun userDataDao(): UserDataDao = dao

    companion object {
        @Volatile private var instance: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: AppDatabase(context.applicationContext).also { instance = it }
            }
    }
}
