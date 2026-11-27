package dev.droidpilot.app.files

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.FileNotFoundException

/**
 * `play` flavor storage implementation strictly using Scoped Storage / SAF DocumentFile.
 */
class FlavorStorageImpl : StorageBridge {

    companion object {
        private const val PREFS_NAME = "droidpilot_saf_prefs"
        private const val KEY_TREE_URI = "saf_tree_uri"
    }

    private fun getSavedTreeUri(context: Context): Uri? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_TREE_URI, null) ?: return null
        val uri = Uri.parse(raw)
        val hasPerm = context.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission && it.isWritePermission
        }
        return if (hasPerm) uri else null
    }

    override fun getStatus(context: Context): StorageStatus {
        val uri = getSavedTreeUri(context)
        return if (uri != null) {
            val doc = DocumentFile.fromTreeUri(context, uri)
            StorageStatus(granted = true, summary = "SAF: ${doc?.name ?: "Selected folder"}")
        } else {
            StorageStatus(granted = false, summary = "Select SAF folder")
        }
    }

    override fun createPermissionIntent(context: Context): Intent {
        return Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
            )
        }
    }

    override fun onTreeUriGranted(context: Context, intent: Intent?): Boolean {
        val uri = intent?.data ?: return false
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val persisted = runCatching {
            context.contentResolver.takePersistableUriPermission(uri, flags)
        }.isSuccess
        if (!persisted) return false
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TREE_URI, uri.toString())
            .apply()
        return true
    }

    private fun getRootDoc(context: Context): DocumentFile {
        val uri = getSavedTreeUri(context)
            ?: throw StoragePermissionException("No SAF folder granted. Tap Manage File Access in DroidPilot.")
        return DocumentFile.fromTreeUri(context, uri)
            ?: throw StoragePermissionException("Persisted SAF folder is unavailable.")
    }

    private fun parseSegments(relativePath: String): List<String> {
        require('\u0000' !in relativePath) { "Path must not contain NUL byte." }
        val normalized = relativePath.replace('\\', '/')
        val segments = normalized.split('/').filter { it.isNotBlank() && it != "." }
        if (segments.any { it == ".." }) {
            throw SecurityException("Parent directory traversal (..) is forbidden: $relativePath")
        }
        return segments
    }

    private fun traverse(root: DocumentFile, segments: List<String>, createDirs: Boolean): DocumentFile? {
        var current: DocumentFile = root
        for (segment in segments) {
            if (!current.isDirectory) return null
            val child = current.findFile(segment)
            if (child != null) {
                current = child
            } else if (createDirs) {
                current = current.createDirectory(segment) ?: return null
            } else {
                return null
            }
        }
        return current
    }

    override fun list(context: Context, relativePath: String): List<FileEntryDto> {
        val root = getRootDoc(context)
        val segments = parseSegments(relativePath)
        val target = traverse(root, segments, createDirs = false)
            ?: throw FileNotFoundException("Directory not found in SAF root: $relativePath")
        if (!target.isDirectory) {
            throw FileNotFoundException("Path is not a directory: $relativePath")
        }
        return target.listFiles()
            .sortedWith(compareBy<DocumentFile>({ !it.isDirectory }, { (it.name ?: "").lowercase() }))
            .map {
                FileEntryDto(
                    name = it.name ?: "unknown",
                    size = if (it.isDirectory) 0L else it.length(),
                    isDir = it.isDirectory,
                    modifiedAt = it.lastModified(),
                )
            }
    }

    override fun read(context: Context, relativePath: String): ByteArray {
        val root = getRootDoc(context)
        val segments = parseSegments(relativePath)
        val file = traverse(root, segments, createDirs = false)
            ?: throw FileNotFoundException("File not found in SAF root: $relativePath")
        if (!file.isFile) {
            throw FileNotFoundException("Not a file: $relativePath")
        }
        return context.contentResolver.openInputStream(file.uri)?.use { it.readBytes() }
            ?: throw FileNotFoundException("Unable to read SAF file: $relativePath")
    }

    override fun write(context: Context, relativePath: String, bytes: ByteArray): Long {
        val root = getRootDoc(context)
        val segments = parseSegments(relativePath)
        require(segments.isNotEmpty()) { "Target file path cannot be empty." }
        val parent = traverse(root, segments.dropLast(1), createDirs = true)
            ?: throw FileNotFoundException("Unable to create parent directories in SAF root.")
        val fileName = segments.last()
        val existing = parent.findFile(fileName)
        if (existing != null && existing.isDirectory) {
            throw FileNotFoundException("Target path is a directory: $relativePath")
        }
        val target = existing ?: parent.createFile("application/octet-stream", fileName)
            ?: throw FileNotFoundException("Unable to create SAF file: $fileName")

        val stream = runCatching { context.contentResolver.openOutputStream(target.uri, "wt") }.getOrNull()
            ?: context.contentResolver.openOutputStream(target.uri, "w")
            ?: throw FileNotFoundException("Unable to open SAF output stream for: $fileName")
        stream.use { out ->
            out.write(bytes)
            out.flush()
        }
        return bytes.size.toLong()
    }

    override fun mkdir(context: Context, relativePath: String): Boolean {
        val root = getRootDoc(context)
        val segments = parseSegments(relativePath)
        return traverse(root, segments, createDirs = true) != null
    }
}
