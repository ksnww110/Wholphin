package com.github.damontecres.wholphin.ui.preferences.subtitle

import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.util.LruCache
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.preferences.InterfacePreferences
import com.github.damontecres.wholphin.preferences.SubtitleFontRecord
import com.github.damontecres.wholphin.preferences.SubtitlePreferences
import com.github.damontecres.wholphin.preferences.updateInterfacePreferences
import com.github.damontecres.wholphin.services.UserPreferencesService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.UUID

internal class SubtitleFontLibrary(
    private val context: Context,
    private val preferences: UserPreferencesService,
) {
    private val importDirectory by lazy { File(context.filesDir, "subtitle-fonts") }

    suspend fun editStyle(
        hdr: Boolean,
        change: SubtitlePreferences.Builder.() -> Unit,
    ) {
        preferences.updateAppPreferences {
            it.updateInterfacePreferences { editSubtitleProfile(hdr, change) }
        }
    }

    suspend fun load(id: String): Typeface? =
        withContext(Dispatchers.IO) {
            if (!FONT_ID.matches(id) ||
                preferences.appPreferences
                    .first()
                    .interfacePreferences.subtitleFontsList
                    .none { it.id == id }
            ) {
                return@withContext null
            }
            val file = fontFile(id)
            if (!file.isFile || !file.canRead()) return@withContext null
            val key = CacheKey(file, file.length(), file.lastModified())
            cache.get(key) ?: readTypeface(file)?.also { cache.put(key, it) }
        }

    suspend fun preview(file: File): Typeface? = withContext(Dispatchers.IO) { readTypeface(file) }

    suspend fun importFont(
        file: File,
        hdr: Boolean,
    ): Boolean =
        withContext(Dispatchers.IO) {
            libraryLock.withLock {
                val id = UUID.randomUUID().toString()
                val destination = fontFile(id)
                val temporary = File(importDirectory, "$id.tmp")
                try {
                    if (!isSubtitleFont(file)) return@withLock false
                    if (!importDirectory.isDirectory && !importDirectory.mkdirs()) {
                        Timber.d("Font import failed: cannot create private font directory")
                        return@withLock false
                    }
                    file.inputStream().use { input ->
                        temporary.outputStream().use { output ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            var copied = 0L
                            while (true) {
                                val count = input.read(buffer)
                                if (count == -1) break
                                copied += count
                                if (copied > MAX_FONT_BYTES) throw IOException("Font exceeds import limit")
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                    // Move the complete private copy before Android maps it into memory.
                    if (!temporary.renameTo(destination)) {
                        Timber.d("Font import failed: private file rename failed")
                        return@withLock false
                    }
                    val face = readTypeface(destination)
                    if (face == null) {
                        destination.delete()
                        return@withLock false
                    }
                    // Complete the metadata update after the rename even if the browser closes.
                    withContext(NonCancellable) {
                        try {
                            val record =
                                SubtitleFontRecord
                                    .newBuilder()
                                    .setId(id)
                                    .setName(file.name)
                                    .build()
                            preferences.updateAppPreferences {
                                it.updateInterfacePreferences {
                                    addSubtitleFonts(record)
                                    editSubtitleProfile(hdr) { fontId = id }
                                }
                            }
                            cache.put(CacheKey(destination, destination.length(), destination.lastModified()), face)
                        } catch (failure: Exception) {
                            destination.delete()
                            throw failure
                        }
                    }
                    true
                } catch (failure: IOException) {
                    logFontFailure("import", failure)
                    false
                } catch (failure: SecurityException) {
                    logFontFailure("import", failure)
                    false
                } finally {
                    temporary.delete()
                }
            }
        }

    suspend fun remove(id: String): Boolean =
        withContext(Dispatchers.IO) {
            if (!FONT_ID.matches(id)) return@withContext false
            libraryLock.withLock {
                try {
                    withContext(NonCancellable) {
                        preferences.updateAppPreferences {
                            it.updateInterfacePreferences {
                                val remaining = subtitleFontsList.filterNot { record -> record.id == id }
                                clearSubtitleFonts()
                                addAllSubtitleFonts(remaining)
                                editSubtitleProfile(false) { if (fontId == id) clearFontId() }
                                if (hdrSubtitlesPreferences.fontId == id) {
                                    hdrSubtitlesPreferences = hdrSubtitlesPreferences.toBuilder().clearFontId().build()
                                }
                            }
                        }
                        val file = fontFile(id)
                        cache
                            .snapshot()
                            .keys
                            .filter { it.file == file }
                            .forEach { cache.remove(it) }
                        // Typeface may hold an OS mapping (Windows Robolectric cannot unlink it yet).
                        if (file.exists() && !file.delete()) Timber.d("Removed font record; font file could not be unlinked")
                        true
                    }
                } catch (_: IOException) {
                    false
                } catch (_: SecurityException) {
                    false
                }
            }
        }

    @Suppress("DEPRECATION")
    suspend fun storage(): FontBrowserStorage =
        withContext(Dispatchers.IO) {
            val access = fontStorageAccess(context)
            val primaryAppFolder = context.getExternalFilesDir("fonts")
            val appFolders = listOfNotNull(primaryAppFolder) + context.getExternalFilesDirs("fonts").filterNotNull()
            val roots =
                buildList {
                    val legacyFolder = primaryAppFolder?.parentFile?.let { File(it, "Fonts") }?.takeIf { it.isDirectory }
                    (appFolders + listOfNotNull(legacyFolder) + File(context.filesDir, "Fonts")).forEach { folder ->
                        val readable = runCatching { (folder.isDirectory || folder.mkdirs()) && folder.canRead() }.getOrDefault(false)
                        if (readable) add(FontFolder(folder, R.string.subtitle_app_font_folder, appOwned = true))
                    }
                    add(
                        FontFolder(
                            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                            R.string.subtitle_download_folder,
                        ),
                    )
                    val primary = Environment.getExternalStorageDirectory()
                    add(FontFolder(File(primary, "Fonts"), R.string.subtitle_shared_font_folder))
                    add(FontFolder(primary, R.string.subtitle_shared_storage))
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        context
                            .getSystemService(StorageManager::class.java)
                            ?.storageVolumes
                            .orEmpty()
                            .filter { !it.isPrimary }
                            .mapNotNull { volume -> volume.directory?.let { FontFolder(it, name = volume.getDescription(context)) } }
                            .forEach(::add)
                    } else {
                        // Each mounted app-specific external directory identifies a volume even on older TVs.
                        appFolders
                            .drop(1)
                            .mapNotNull { folder ->
                                folder.path
                                    .substringBefore("/Android/", missingDelimiterValue = "")
                                    .takeIf(String::isNotEmpty)
                                    ?.let(::File)
                            }.forEach { add(FontFolder(it, name = it.name)) }
                    }
                }.distinctBy { it.file.absolutePath }
            Timber.d("Font browser package=%s API=%s sharedAccess=%s", context.packageName, Build.VERSION.SDK_INT, access)
            FontBrowserStorage(access, roots)
        }

    suspend fun list(
        directory: File,
        root: FontFolder,
    ): FontListing =
        withContext(Dispatchers.IO) {
            val mount =
                if (root.file.path.startsWith(context.filesDir.path + File.separator)) {
                    null
                } else {
                    Environment.getExternalStorageState(root.file)
                }
            val access = fontStorageAccess(context, root.file)
            Timber.d("Font directory request package=%s api=%s access=%s", context.packageName, Build.VERSION.SDK_INT, access)
            listFontDirectory(directory, access, root.appOwned, mount)
        }

    private fun fontFile(id: String) = File(importDirectory, "$id.font")

    private fun readTypeface(file: File): Typeface? =
        try {
            val supported =
                file.inputStream().buffered().use {
                    val tag = ByteArray(4)
                    it.read(tag) == tag.size &&
                        (tag.contentEquals(byteArrayOf(0, 1, 0, 0)) || tag.decodeToString() in setOf("OTTO", "true"))
                }
            if (!supported) {
                Timber.d("Font decode failed: invalid TTF/OTF signature")
                null
            } else if (file.length() > MAX_FONT_BYTES) {
                Timber.d("Font decode failed: file exceeds the import limit")
                null
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Typeface.Builder(file).build().also {
                    if (it == null) Timber.d("Font decode failed: Android rejected font data")
                }
            } else {
                Typeface.createFromFile(file)
            }
        } catch (failure: IOException) {
            logFontFailure("read", failure)
            null
        } catch (failure: RuntimeException) {
            logFontFailure("decode", failure)
            null
        }

    private fun logFontFailure(
        operation: String,
        failure: Exception,
    ) {
        // Paths and font names may be embedded in exception messages.
        Timber.d("Font %s failed: %s", operation, failure.javaClass.simpleName)
    }

    private data class CacheKey(
        val file: File,
        val length: Long,
        val timestamp: Long,
    )

    private companion object {
        const val MAX_FONT_BYTES = 64L * 1024 * 1024
        val FONT_ID = Regex("[0-9a-f-]{36}")
        val libraryLock = Mutex()
        val cache =
            object : LruCache<CacheKey, Typeface>((MAX_FONT_BYTES / 1024).toInt()) {
                override fun sizeOf(
                    key: CacheKey,
                    value: Typeface,
                ): Int = (key.length / 1024).toInt().coerceAtLeast(512)
            }
    }
}

internal data class FontEntry(
    val file: File,
    val isDirectory: Boolean,
)

internal data class FontBrowserStorage(
    val access: FontStorageAccess,
    val roots: List<FontFolder>,
) {
    val defaultRoot: FontFolder?
        get() =
            if (access == FontStorageAccess.ALL_FILES_GRANTED || access == FontStorageAccess.LEGACY_GRANTED) {
                roots.firstOrNull { it.label == R.string.subtitle_shared_storage } ?: roots.firstOrNull { it.appOwned }
            } else {
                roots.firstOrNull { it.appOwned }
            }
}

internal data class FontFolder(
    val file: File,
    val label: Int? = null,
    val name: String? = null,
    val appOwned: Boolean = false,
)

private fun InterfacePreferences.Builder.editSubtitleProfile(
    hdr: Boolean,
    change: SubtitlePreferences.Builder.() -> Unit,
) {
    if (hdr && subtitlesPreferences.useSeparateHdr) {
        hdrSubtitlesPreferences = hdrSubtitlesPreferences.toBuilder().apply(change).build()
    } else {
        subtitlesPreferences = subtitlesPreferences.toBuilder().apply(change).build()
    }
}
