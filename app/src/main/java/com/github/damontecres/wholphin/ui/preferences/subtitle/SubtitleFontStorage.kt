package com.github.damontecres.wholphin.ui.preferences.subtitle

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat
import com.github.damontecres.wholphin.R
import timber.log.Timber
import java.io.File
import java.io.IOException

internal enum class FontStorageAccess {
    ALL_FILES_GRANTED,
    ALL_FILES_REQUIRED,
    LEGACY_GRANTED,
    LEGACY_REQUIRED,
    SCOPED,
}

internal fun fontStorageAccess(
    context: Context,
    volume: File? = null,
): FontStorageAccess =
    when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
            val granted =
                runCatching { Environment.isExternalStorageManager() }.getOrDefault(false) ||
                    (volume != null && runCatching { Environment.isExternalStorageManager(volume) }.getOrDefault(false))
            if (granted) FontStorageAccess.ALL_FILES_GRANTED else FontStorageAccess.ALL_FILES_REQUIRED
        }

        Build.VERSION.SDK_INT == Build.VERSION_CODES.Q && !Environment.isExternalStorageLegacy() -> {
            FontStorageAccess.SCOPED
        }

        else -> {
            val granted =
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) ==
                    PackageManager.PERMISSION_GRANTED
            if (granted) FontStorageAccess.LEGACY_GRANTED else FontStorageAccess.LEGACY_REQUIRED
        }
    }

internal enum class FontDirectoryStatus(
    val message: Int?,
) {
    AVAILABLE(null),
    EMPTY(R.string.subtitle_empty_directory),
    NO_FONTS(R.string.subtitle_no_fonts),
    PERMISSION_DENIED(R.string.subtitle_storage_denied),
    SCOPED_STORAGE(R.string.subtitle_storage_scoped),
    NOT_FOUND(R.string.subtitle_directory_missing),
    UNMOUNTED(R.string.subtitle_storage_unmounted),
    LIST_FAILED(R.string.subtitle_directory_unavailable),
    IO_ERROR(R.string.subtitle_directory_unavailable),
}

internal data class FontListing(
    val status: FontDirectoryStatus,
    val entries: List<FontEntry> = emptyList(),
)

internal fun isSubtitleFont(file: File): Boolean =
    file.extension.equals("ttf", ignoreCase = true) || file.extension.equals("otf", ignoreCase = true)

/** Scoped storage can leave public directories visible while omitting every non-media file. */
internal fun listFontDirectory(
    directory: File,
    access: FontStorageAccess,
    appOwned: Boolean,
    storageState: String?,
): FontListing {
    var exists: Boolean? = null
    var readable: Boolean? = null
    var listed: Array<File>? = null
    var didList = false
    var directoryCount = 0
    var fontCount = 0
    var filteredExtensions = 0
    var skippedAndroidData = 0
    var failure: String? = null
    val restricted =
        when (access) {
            FontStorageAccess.ALL_FILES_REQUIRED, FontStorageAccess.LEGACY_REQUIRED -> FontDirectoryStatus.PERMISSION_DENIED
            FontStorageAccess.SCOPED -> FontDirectoryStatus.SCOPED_STORAGE
            else -> null
        }.takeUnless { appOwned }
    val result =
        try {
            exists = directory.exists()
            readable = directory.canRead()
            when {
                storageState != null && storageState != Environment.MEDIA_UNKNOWN &&
                    storageState != Environment.MEDIA_MOUNTED && storageState != Environment.MEDIA_MOUNTED_READ_ONLY -> {
                    FontListing(FontDirectoryStatus.UNMOUNTED)
                }

                restricted != null -> {
                    FontListing(restricted)
                }

                exists == false -> {
                    FontListing(FontDirectoryStatus.NOT_FOUND)
                }

                !directory.isDirectory -> {
                    FontListing(FontDirectoryStatus.LIST_FAILED)
                }

                readable == false -> {
                    FontListing(FontDirectoryStatus.PERMISSION_DENIED)
                }

                else -> {
                    didList = true
                    listed = directory.listFiles()
                    if (listed == null) {
                        FontListing(FontDirectoryStatus.LIST_FAILED)
                    } else {
                        val entries =
                            listed
                                .mapNotNull { file ->
                                    // Android excludes other apps' private directories even with All files access.
                                    if (file.parentFile?.name == "Android" && file.name in setOf("data", "obb") && !appOwned) {
                                        skippedAndroidData++
                                        return@mapNotNull null
                                    }
                                    val isDirectory =
                                        try {
                                            file.isDirectory
                                        } catch (_: SecurityException) {
                                            false
                                        }
                                    when {
                                        isDirectory -> {
                                            directoryCount++
                                            FontEntry(file, true)
                                        }

                                        isSubtitleFont(file) -> {
                                            // Keep candidates even when the device cannot stat or preview the file.
                                            fontCount++
                                            FontEntry(file, false)
                                        }

                                        else -> {
                                            filteredExtensions++
                                            null
                                        }
                                    }
                                }.sortedWith(
                                    compareBy<FontEntry> { !it.isDirectory }
                                        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.file.name }
                                        .thenBy { it.file.name },
                                )
                        val status =
                            when {
                                listed.isEmpty() -> FontDirectoryStatus.EMPTY
                                fontCount == 0 -> FontDirectoryStatus.NO_FONTS
                                else -> FontDirectoryStatus.AVAILABLE
                            }
                        FontListing(status, entries)
                    }
                }
            }
        } catch (exception: SecurityException) {
            failure = exception.javaClass.simpleName
            FontListing(FontDirectoryStatus.PERMISSION_DENIED)
        } catch (exception: IOException) {
            failure = exception.javaClass.simpleName
            FontListing(FontDirectoryStatus.IO_ERROR)
        }

    Timber.d(
        "Font directory API=%s access=%s appOwned=%s path=%s mount=%s exists=%s readable=%s listNull=%s total=%s " +
            "folders=%s fonts=%s unsupportedExtension=%s protectedAndroidFolders=%s status=%s failure=%s",
        Build.VERSION.SDK_INT,
        access,
        appOwned,
        directory.path,
        storageState,
        exists,
        readable,
        didList && listed == null,
        listed?.size,
        directoryCount,
        fontCount,
        filteredExtensions,
        skippedAndroidData,
        result.status,
        failure,
    )
    return result
}
