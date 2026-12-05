package com.github.damontecres.wholphin.ui.preferences.subtitle

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Environment
import android.os.storage.StorageManager
import androidx.datastore.core.DataStoreFactory
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.text.subrip.SubripParser
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.data.ServerRepository
import com.github.damontecres.wholphin.preferences.AppPreferencesSerializer
import com.github.damontecres.wholphin.services.UserPreferencesService
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class SubtitleFontStorageTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun recognizesTtfOtfCaseChineseNamesAndSpaces() {
        val expected = setOf("lower.ttf", "UPPER.TTF", "font.otf", "CAPITAL.OTF", "中文 字体.TtF", "two words.oTf")
        expected.forEach { temp.newFile(it) }
        temp.newFile("font.ttf.zip")
        temp.newFile("readme.txt")
        val folder = temp.newFolder("Child.ttf")
        val listing = enumerate(temp.root)
        assertEquals(FontDirectoryStatus.AVAILABLE, listing.status)
        assertEquals(folder, listing.entries.first().file)
        assertTrue(listing.entries.first().isDirectory)
        assertEquals(
            expected,
            listing.entries
                .drop(1)
                .map { it.file.name }
                .toSet(),
        )
    }

    @Test
    fun reportsEmptyAndUnsupportedSeparately() {
        assertEquals(FontDirectoryStatus.EMPTY, enumerate(temp.root).status)
        temp.newFile("README.md")
        val subfolder = temp.newFolder("Collections")
        val listing = enumerate(temp.root)
        assertEquals(FontDirectoryStatus.NO_FONTS, listing.status)
        assertEquals(subfolder, listing.entries.single().file)
    }

    @Test
    fun reportsNullAndIoExceptionsAsReadFailures() {
        val parent = temp.root
        val nullListing =
            object : File(parent.path) {
                override fun listFiles(): Array<File>? = null
            }
        val brokenListing =
            object : File(parent.path) {
                override fun listFiles(): Array<File> = throw IOException("unplugged")
            }
        assertEquals(FontDirectoryStatus.LIST_FAILED, enumerate(nullListing).status)
        assertEquals(FontDirectoryStatus.IO_ERROR, enumerate(brokenListing).status)
    }

    @Test
    fun reportsMissingDirectoryAndUnmountedVolumeSeparately() {
        assertEquals(FontDirectoryStatus.NOT_FOUND, enumerate(File(temp.root, "gone")).status)
        assertEquals(
            FontDirectoryStatus.UNMOUNTED,
            listFontDirectory(temp.root, FontStorageAccess.ALL_FILES_GRANTED, false, Environment.MEDIA_UNMOUNTED).status,
        )
    }

    @Test
    fun reportsPermissionFailureAndReadsAppOwnedStorageWithoutTheGrant() {
        val font = temp.newFile("Custom.ttf")
        assertEquals(FontDirectoryStatus.PERMISSION_DENIED, enumerate(temp.root, FontStorageAccess.ALL_FILES_REQUIRED).status)
        val own = listFontDirectory(temp.root, FontStorageAccess.ALL_FILES_REQUIRED, true, Environment.MEDIA_MOUNTED)
        assertEquals(font, own.entries.single().file)
        val denied =
            object : File(temp.root.path) {
                override fun canRead(): Boolean = false
            }
        assertEquals(FontDirectoryStatus.PERMISSION_DENIED, enumerate(denied).status)
        val secured =
            object : File(temp.root.path) {
                override fun listFiles(): Array<File> = throw SecurityException()
            }
        assertEquals(FontDirectoryStatus.PERMISSION_DENIED, enumerate(secured).status)
        assertEquals(FontDirectoryStatus.SCOPED_STORAGE, enumerate(temp.root, FontStorageAccess.SCOPED).status)
    }

    @Test
    fun rescansTheSameFolderAfterPermissionChanges() {
        val file = temp.newFile("font.TTF")
        assertTrue(enumerate(temp.root, FontStorageAccess.ALL_FILES_REQUIRED).entries.isEmpty())
        assertEquals(file, enumerate(temp.root, FontStorageAccess.ALL_FILES_GRANTED).entries.single().file)
        assertEquals(FontDirectoryStatus.PERMISSION_DENIED, enumerate(temp.root, FontStorageAccess.ALL_FILES_REQUIRED).status)
    }

    @Test
    fun permissionChangeOpensAnAccessibleDefaultFolder() {
        val app = FontFolder(temp.newFolder("fonts"), R.string.subtitle_app_font_folder, appOwned = true)
        val shared = FontFolder(temp.newFolder("shared"), R.string.subtitle_shared_storage)
        val roots = listOf(app, shared)
        assertEquals(app, FontBrowserStorage(FontStorageAccess.ALL_FILES_REQUIRED, roots).defaultRoot)
        assertEquals(shared, FontBrowserStorage(FontStorageAccess.ALL_FILES_GRANTED, roots).defaultRoot)
        assertEquals(app, FontBrowserStorage(FontStorageAccess.ALL_FILES_REQUIRED, roots).defaultRoot)
    }

    @Test
    fun privateFontDirectoryIsUsedWhenExternalAppStorageIsUnreadable() =
        runBlocking {
            val unreadable =
                object : File(temp.newFolder("external-fonts").path) {
                    override fun canRead(): Boolean = false
                }
            val privateFiles = temp.newFolder("private-files")
            val context =
                mockk<Context>(relaxed = true) {
                    every { getExternalFilesDir("fonts") } returns unreadable
                    every { getExternalFilesDirs("fonts") } returns arrayOf(unreadable)
                    every { filesDir } returns privateFiles
                    every { getSystemService(StorageManager::class.java) } returns null
                }
            val library = SubtitleFontLibrary(context, mockk())
            val storage = library.storage()
            val root = checkNotNull(storage.defaultRoot)
            assertEquals(File(privateFiles, "Fonts"), root.file)
            assertTrue(root.appOwned)
            val font = File(root.file, "Readable.ttf").apply { writeText("font placeholder") }
            assertEquals(
                font,
                library
                    .list(root.file, root)
                    .entries
                    .single()
                    .file,
            )
        }

    @Test
    fun corruptFontRemainsVisibleWhenPreviewAndImportFail() =
        runBlocking {
            val file = temp.newFile("坏字体 sample.otf").apply { writeText("not an actual font") }
            val library = SubtitleFontLibrary(RuntimeEnvironment.getApplication(), mockk())
            assertEquals(file, enumerate(temp.root).entries.single().file)
            assertNull(library.preview(file))
            assertFalse(library.importFont(file, hdr = false))
            assertEquals(file, enumerate(temp.root).entries.single().file)
        }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun importsAndRendersTheSelectedFontOnMedia3SubRipCues() =
        runBlocking {
            val context: Context = RuntimeEnvironment.getApplication()
            val store = DataStoreFactory.create(AppPreferencesSerializer(), produceFile = { File(temp.root, "style.pb") })
            val server = mockk<ServerRepository> { every { currentUserFlow } returns flowOf(null) }
            val prefs = UserPreferencesService(server, store)
            val library = SubtitleFontLibrary(context, prefs)
            val source = temp.newFile("自定义 Roboto.TTF")
            checkNotNull(
                javaClass.classLoader?.getResourceAsStream("assets/font-roboto/Roboto-Bold.ttf")
                    ?: javaClass.classLoader?.getResourceAsStream("font-roboto/Roboto-Bold.ttf")
                    ?: File("src/main/assets/font-roboto/Roboto-Bold.ttf").takeIf { it.isFile }?.inputStream(),
            ).use { input -> source.outputStream().use { input.copyTo(it) } }
            assertTrue("Valid staged font should be imported", library.importFont(source, hdr = false))
            val settings = prefs.getCurrent().appPreferences.interfacePreferences
            val style =
                settings.subtitlesPreferences
                    .toBuilder()
                    .setFontBold(false)
                    .setFontSize(42)
                    .build()
            assertEquals(source.name, settings.subtitleFontsList.single().name)
            assertTrue(source.delete())
            val custom = library.load(style.fontId)
            assertNotNull("Imported font must remain loadable after its source is removed", custom)
            val srt = "1\n00:00:00,100 --> 00:00:03,000\nFont rendering test 123\n\n".encodeToByteArray()
            val cues =
                buildList {
                    SubripParser().parse(srt, SubtitleParser.OutputOptions.allCues()) { addAll(it.cues) }
                }
            assertEquals("Font rendering test 123", cues.single().text.toString())
            val view = TextSubtitleView(context)
            view.layout(0, 0, 800, 320)

            fun drawPixels(): IntArray {
                val bitmap = Bitmap.createBitmap(800, 320, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(bitmap))
                return IntArray(800 * 320).also { bitmap.getPixels(it, 0, 800, 0, 0, 800, 320) }
            }

            view.update(cues, style, null)
            val defaultPixels = drawPixels()
            view.update(cues, style, custom)
            val importedPixels = drawPixels()
            assertTrue("The imported font must render visible subtitle pixels", importedPixels.any { it != 0 })
            assertFalse("The custom font must affect subtitle output", defaultPixels.contentEquals(importedPixels))
            assertTrue(library.remove(style.fontId))
            val afterDelete = prefs.getCurrent().appPreferences.interfacePreferences
            assertTrue(afterDelete.subtitleFontsList.isEmpty())
            assertTrue(afterDelete.subtitlesPreferences.fontId.isEmpty())
            assertNull(library.load(style.fontId))
        }

    private fun enumerate(
        folder: File,
        access: FontStorageAccess = FontStorageAccess.ALL_FILES_GRANTED,
    ) = listFontDirectory(folder, access, appOwned = false, storageState = Environment.MEDIA_MOUNTED)
}
