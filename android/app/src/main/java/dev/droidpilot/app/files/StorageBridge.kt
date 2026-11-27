package dev.droidpilot.app.files

import android.content.Context
import android.content.Intent
import kotlinx.serialization.Serializable

@Serializable
data class FileEntryDto(
    val name: String,
    val size: Long,
    val isDir: Boolean,
    val modifiedAt: Long,
)

data class StorageStatus(
    val granted: Boolean,
    val summary: String,
)

interface StorageBridge {
    fun getStatus(context: Context): StorageStatus
    fun createPermissionIntent(context: Context): Intent
    fun onTreeUriGranted(context: Context, intent: Intent?): Boolean
    fun list(context: Context, relativePath: String): List<FileEntryDto>
    fun read(context: Context, relativePath: String): ByteArray
    fun write(context: Context, relativePath: String, bytes: ByteArray): Long
    fun mkdir(context: Context, relativePath: String): Boolean
}

class StoragePermissionException(message: String) : SecurityException(message)
