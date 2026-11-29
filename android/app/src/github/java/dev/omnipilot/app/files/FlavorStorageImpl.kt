package dev.omnipilot.app.files

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileNotFoundException

/**
 * `github` flavor storage implementation supporting All Files access (`/sdcard/`).
 */
class FlavorStorageImpl : StorageBridge {

    private fun rootDir(): File = Environment.getExternalStorageDirectory()

    override fun getStatus(context: Context): StorageStatus {
        val granted = hasAccess(context)
        return StorageStatus(
            granted = granted,
            summary = if (granted) "All Files (/sdcard)" else "Grant All Files access",
        )
    }

    private fun hasAccess(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    override fun createPermissionIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    override fun onTreeUriGranted(context: Context, intent: Intent?): Boolean = hasAccess(context)

    private fun resolveSafe(context: Context, relativePath: String): File {
        if (!hasAccess(context)) {
            throw StoragePermissionException("All Files access is not granted for OmniPilot (github flavor).")
        }
        if (relativePath.contains('\u0000')) {
            throw SecurityException("Invalid NUL byte in path: $relativePath")
        }
        val root = rootDir().canonicalFile
        val clean = relativePath.replace('\\', '/').trim().trimStart('/')
        val target = if (clean.isEmpty()) root else File(root, clean).canonicalFile
        if (target != root && !target.path.startsWith(root.path + File.separator)) {
            throw SecurityException("Path escapes external storage root: $relativePath")
        }
        return target
    }

    override fun list(context: Context, relativePath: String): List<FileEntryDto> {
        val dir = resolveSafe(context, relativePath)
        if (!dir.exists() || !dir.isDirectory) {
            throw FileNotFoundException("Directory not found: $relativePath")
        }
        return (dir.listFiles() ?: emptyArray())
            .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
            .map {
                FileEntryDto(
                    name = it.name,
                    size = if (it.isDirectory) 0L else it.length(),
                    isDir = it.isDirectory,
                    modifiedAt = it.lastModified(),
                )
            }
    }

    override fun read(context: Context, relativePath: String): ByteArray {
        require(relativePath.replace('\\', '/').trim().trimStart('/').isNotEmpty()) { "Target file path cannot be empty." }
        val file = resolveSafe(context, relativePath)
        if (!file.exists() || !file.isFile) {
            throw FileNotFoundException("File not found: $relativePath")
        }
        return file.readBytes()
    }

    override fun write(context: Context, relativePath: String, bytes: ByteArray): Long {
        require(relativePath.replace('\\', '/').trim().trimStart('/').isNotEmpty()) { "Target file path cannot be empty." }
        val file = resolveSafe(context, relativePath)
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
        return bytes.size.toLong()
    }

    override fun mkdir(context: Context, relativePath: String): Boolean {
        require(relativePath.replace('\\', '/').trim().trimStart('/').isNotEmpty()) { "Target directory path cannot be empty." }
        val dir = resolveSafe(context, relativePath)
        return dir.exists() || dir.mkdirs()
    }
}
