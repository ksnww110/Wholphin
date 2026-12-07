package com.github.damontecres.wholphin.ui.preferences.subtitle

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Typeface
import android.view.Gravity
import android.view.KeyEvent
import android.widget.TextView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.preferences.BackgroundStyle
import com.github.damontecres.wholphin.preferences.SubtitleFontRecord
import com.github.damontecres.wholphin.preferences.SubtitlePreferences
import com.github.damontecres.wholphin.preferences.resetSubtitles
import com.github.damontecres.wholphin.ui.components.ListItemWrapper
import com.github.damontecres.wholphin.ui.tryRequestFocus
import kotlinx.coroutines.launch
import java.io.File

@Composable
internal fun PlaybackSubtitlePanel(
    style: SubtitlePreferences,
    hdr: Boolean,
    separateHdr: Boolean,
    fonts: List<SubtitleFontRecord>,
    library: SubtitleFontLibrary,
    hasNativeAss: Boolean,
    edit: (SubtitlePreferences.Builder.() -> Unit) -> Unit,
    close: () -> Unit,
) {
    var screen by remember { mutableStateOf(Screen.STYLE) }
    var folderPath by remember { mutableStateOf(emptyList<File>()) }
    val folder = folderPath.lastOrNull()
    var storageRoot by remember { mutableStateOf<FontFolder?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var lastStorageAccess by remember { mutableStateOf<FontStorageAccess?>(null) }
    var preview by remember { mutableStateOf<File?>(null) }
    var font by remember { mutableStateOf<SubtitleFontRecord?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    val initialFocus = remember { FocusRequester() }
    val back = {
        if (!busy) {
            error = null
            when {
                confirmDelete -> {
                    confirmDelete = false
                }

                font != null -> {
                    font = null
                }

                preview != null -> {
                    preview = null
                    refresh++
                }

                screen == Screen.BROWSE -> {
                    folderPath = emptyList()
                    storageRoot = null
                    lastStorageAccess = null
                    screen = Screen.STYLE
                }

                screen == Screen.FONTS -> {
                    screen = Screen.STYLE
                }

                else -> {
                    close()
                }
            }
        }
    }
    Dialog(
        onDismissRequest = back,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        LaunchedEffect(window) {
            window?.setGravity(Gravity.TOP or Gravity.END)
            window?.setDimAmount(0f)
        }
        if (screen == Screen.BROWSE) FontStorageRefresh { refresh++ }
        val palette = stringArrayResource(R.array.font_colors)
        val backgroundLabels = stringArrayResource(R.array.background_style)
        val selectedFont = fonts.firstOrNull { it.id == style.fontId }
        val previewResult by produceState<FontPreview?>(null, preview, font?.id) {
            value = null
            if (preview != null || font != null) {
                value = FontPreview(preview?.let { library.preview(it) } ?: font?.let { library.load(it.id) })
            }
        }
        val previewFace = previewResult?.face
        val storage by produceState<FontBrowserStorage?>(null, screen, refresh) {
            value = if (screen == Screen.BROWSE) library.storage() else null
        }
        LaunchedEffect(screen, storage) {
            val loaded = storage ?: return@LaunchedEffect
            if (screen == Screen.BROWSE && lastStorageAccess != loaded.access) {
                lastStorageAccess = loaded.access
                storageRoot = loaded.defaultRoot
                folderPath = listOfNotNull(loaded.defaultRoot?.file)
            }
        }
        val files by produceState<FontListing?>(null, folder, storageRoot, refresh) {
            value = null
            val root = storageRoot
            if (folder != null && root != null) value = library.list(folder, root)
        }
        val sampleColor = MaterialTheme.colorScheme.onSurface
        val title =
            when {
                confirmDelete -> stringResource(R.string.subtitle_delete_font)
                preview != null -> preview!!.name
                font != null -> font!!.name
                screen == Screen.BROWSE -> stringResource(R.string.subtitle_import_font)
                screen == Screen.FONTS -> stringResource(R.string.subtitle_font)
                separateHdr -> stringResource(if (hdr) R.string.subtitle_style_hdr else R.string.subtitle_style_sdr)
                else -> stringResource(R.string.subtitle_advanced_style)
            }
        androidx.compose.runtime.key(screen, folder, preview, font?.id, confirmDelete) {
            LazyColumn(
                modifier =
                    Modifier
                        .padding(12.dp)
                        .width(430.dp)
                        .fillMaxHeight(0.87f)
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.94f), RoundedCornerShape(12.dp))
                        .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                item {
                    Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(8.dp))
                }
                item {
                    PanelItem(
                        title = stringResource(if (screen == Screen.STYLE) R.string.subtitle_close_panel else R.string.subtitle_back),
                        onClick = back,
                        modifier = Modifier.focusRequester(initialFocus),
                    )
                }
                error?.let { message ->
                    item { Text(stringResource(message), color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(8.dp)) }
                }
                when {
                    confirmDelete -> {
                        item {
                            PanelItem(title = stringResource(R.string.subtitle_confirm_delete), enabled = !busy, onClick = {
                                val id = font?.id ?: return@PanelItem
                                busy = true
                                scope.launch {
                                    try {
                                        if (library.remove(id)) {
                                            confirmDelete = false
                                            font = null
                                        } else {
                                            error = R.string.subtitle_font_delete_error
                                        }
                                    } finally {
                                        busy = false
                                    }
                                }
                            })
                        }
                    }

                    preview != null || font != null -> {
                        item {
                            val sample = stringResource(R.string.subtitle_font_sample)
                            AndroidView(
                                factory = { TextView(it) },
                                update = {
                                    it.typeface = previewFace ?: Typeface.DEFAULT
                                    it.text = sample
                                    it.textSize = 24f
                                    it.setTextColor(sampleColor.toArgb())
                                },
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                            )
                        }
                        if (previewResult != null && previewFace == null) {
                            item { Text(stringResource(R.string.subtitle_font_preview_unavailable), modifier = Modifier.padding(8.dp)) }
                        }
                        val source = preview
                        if (source != null) {
                            item {
                                PanelItem(
                                    title =
                                        stringResource(
                                            R.string.subtitle_import_use_font,
                                        ),
                                    enabled = !busy && previewFace != null,
                                    onClick = {
                                        busy = true
                                        scope.launch {
                                            try {
                                                if (library.importFont(source, hdr)) {
                                                    preview = null
                                                    folderPath = emptyList()
                                                    screen = Screen.STYLE
                                                } else {
                                                    error = R.string.subtitle_font_import_error
                                                }
                                            } finally {
                                                busy = false
                                            }
                                        }
                                    },
                                )
                            }
                        } else {
                            item {
                                PanelItem(title = stringResource(R.string.subtitle_use_font), enabled = previewFace != null, onClick = {
                                    val id = font?.id.orEmpty()
                                    edit { fontId = id }
                                    font = null
                                    screen = Screen.STYLE
                                })
                            }
                            item {
                                PanelItem(title = stringResource(R.string.subtitle_delete_font), onClick = { confirmDelete = true })
                            }
                        }
                    }

                    screen == Screen.FONTS -> {
                        item {
                            PanelItem(
                                title = stringResource(R.string.subtitle_system_font),
                                selected = selectedFont == null,
                                onClick = {
                                    edit { clearFontId() }
                                    screen = Screen.STYLE
                                },
                            )
                        }
                        items(fonts, key = { it.id }) { record ->
                            PanelItem(title = record.name, selected = record.id == style.fontId, onClick = { font = record })
                        }
                    }

                    screen == Screen.BROWSE -> {
                        val directory = folder
                        item {
                            PanelItem(title = stringResource(R.string.subtitle_refresh_directory), onClick = { refresh++ })
                        }
                        if (directory == null) {
                            val permissionMessage =
                                when (storage?.access) {
                                    FontStorageAccess.ALL_FILES_REQUIRED,
                                    FontStorageAccess.LEGACY_REQUIRED,
                                    -> R.string.subtitle_storage_denied

                                    FontStorageAccess.SCOPED -> R.string.subtitle_storage_scoped

                                    else -> null
                                }
                            if (permissionMessage != null) {
                                item { Text(stringResource(permissionMessage), modifier = Modifier.padding(8.dp)) }
                            }
                            items(storage?.roots.orEmpty(), key = { it.file.absolutePath }) { root ->
                                PanelItem(
                                    title = root.label?.let { stringResource(it) } ?: root.name.orEmpty(),
                                    supporting = root.file.absolutePath,
                                    onClick = {
                                        storageRoot = root
                                        folderPath = listOf(root.file)
                                    },
                                )
                            }
                        } else {
                            item {
                                PanelItem(
                                    title = stringResource(R.string.subtitle_parent_folder),
                                    supporting = directory.absolutePath,
                                    onClick = { folderPath = folderPath.dropLast(1) },
                                )
                            }
                            val listing = files
                            val statusMessage = if (listing == null) R.string.subtitle_fonts_loading else listing.status.message
                            if (statusMessage != null) {
                                item {
                                    Text(
                                        stringResource(statusMessage),
                                        modifier = Modifier.padding(8.dp),
                                    )
                                }
                            }
                            items(listing?.entries.orEmpty(), key = { it.file.absolutePath }) { (entry, isDirectory) ->
                                PanelItem(
                                    title = if (isDirectory) "${entry.name}/" else entry.name,
                                    onClick = {
                                        error = null
                                        if (isDirectory) folderPath = folderPath + entry else preview = entry
                                    },
                                )
                            }
                        }
                    }

                    else -> {
                        item {
                            PanelItem(
                                title = stringResource(R.string.subtitle_font),
                                supporting = selectedFont?.name ?: stringResource(R.string.subtitle_system_font),
                                onClick = { screen = Screen.FONTS },
                            )
                        }
                        item {
                            PanelItem(title = stringResource(R.string.subtitle_import_font), onClick = { screen = Screen.BROWSE })
                        }
                        item { Text(stringResource(R.string.subtitle_adjust_hint), modifier = Modifier.padding(8.dp)) }
                        styleRows(style, edit, palette, backgroundLabels, hasNativeAss)
                    }
                }
            }
            LaunchedEffect(Unit) { initialFocus.tryRequestFocus() }
        }
    }
}

private fun LazyListScope.styleRows(
    style: SubtitlePreferences,
    edit: (SubtitlePreferences.Builder.() -> Unit) -> Unit,
    palette: Array<String>,
    backgroundLabels: Array<String>,
    hasNativeAss: Boolean,
) {
    val default = defaultSubtitleStyle
    number(R.string.subtitle_size_offset, style.fontSizeOffset, edit, suffix = " sp") { fontSizeOffset = it }
    number(R.string.subtitle_vertical_offset, style.verticalOffset, edit, step = 2, suffix = " dp") { verticalOffset = it }
    color(R.string.font_color, style, { fontColor }, edit, palette) { fontColor = it }
    toggle(R.string.bold_font, style.fontBold, edit) { fontBold = it }
    toggle(R.string.italic_font, style.fontItalic, edit) { fontItalic = it }
    number(R.string.font_opacity, style.fontOpacity, edit, default.fontOpacity, limits = 0..100, suffix = "%") { fontOpacity = it }
    toggle(R.string.subtitle_shadow, style.effectiveShadow, edit) { shadowEnabled = it }
    color(R.string.subtitle_shadow_color, style, { effectiveShadowColor }, edit, palette) { shadowColor = it }
    number(R.string.subtitle_shadow_opacity, style.effectiveShadowOpacity, edit, 100, limits = 0..100, suffix = "%") { shadowOpacity = it }
    number(R.string.subtitle_shadow_distance, style.shadowDistance, edit, suffix = " dp") { shadowDistance = it }
    number(R.string.subtitle_shadow_horizontal, style.effectiveShadowX, edit, 2, suffix = " dp") {
        shadowOffsetX = it
    }
    number(R.string.subtitle_shadow_vertical, style.effectiveShadowY, edit, 2, suffix = " dp") { shadowOffsetY = it }
    number(R.string.subtitle_shadow_blur, style.effectiveShadowRadius, edit, 2, limits = 0..Int.MAX_VALUE, suffix = " dp") {
        shadowRadius =
            it
    }
    toggle(R.string.subtitle_outline, style.effectiveOutline, edit) { outlineEnabled = it }
    color(R.string.subtitle_outline_color, style, { edgeColor }, edit, palette) { edgeColor = it }
    number(R.string.subtitle_outline_width, style.edgeThickness, edit, default.edgeThickness, limits = 0..Int.MAX_VALUE) {
        edgeThickness =
            it
    }
    item {
        val current = style.backgroundStyle.takeUnless { it == BackgroundStyle.UNRECOGNIZED }?.number ?: 0
        AdjustableRow(
            title = stringResource(R.string.background_style),
            value = backgroundLabels.getOrNull(current).orEmpty(),
            change = { delta ->
                edit {
                    val index = backgroundStyle.takeUnless { it == BackgroundStyle.UNRECOGNIZED }?.number ?: 0
                    backgroundStyle = BackgroundStyle.forNumber((index + delta).mod(3))
                }
            },
            reset = { edit { backgroundStyle = default.backgroundStyle } },
            accelerate = false,
        )
    }
    color(R.string.background_color, style, { backgroundColor }, edit, palette) { backgroundColor = it }
    number(R.string.background_opacity, style.backgroundOpacity, edit, default.backgroundOpacity, limits = 0..100, suffix = "%") {
        backgroundOpacity = it
    }
    if (!hasNativeAss) toggle(R.string.subtitle_override_ass, style.overrideAssText, edit) { overrideAssText = it }
    item {
        PanelItem(title = stringResource(R.string.subtitle_reset_all), onClick = { edit { resetSubtitles() } })
    }
}

private fun LazyListScope.number(
    label: Int,
    value: Int,
    edit: (SubtitlePreferences.Builder.() -> Unit) -> Unit,
    default: Int = 0,
    step: Int = 1,
    limits: IntRange = Int.MIN_VALUE..Int.MAX_VALUE,
    suffix: String = "",
    assign: SubtitlePreferences.Builder.(Int) -> Unit,
) {
    item {
        AdjustableRow(
            title = stringResource(label),
            value = "$value$suffix",
            change = { delta -> edit { assign(adjustSubtitleNumber(build().numericValue(label), delta, step, limits)) } },
            reset = { edit { assign(default) } },
        )
    }
}

private fun SubtitlePreferences.numericValue(label: Int): Int =
    when (label) {
        R.string.subtitle_size_offset -> fontSizeOffset
        R.string.subtitle_vertical_offset -> verticalOffset
        R.string.font_opacity -> fontOpacity
        R.string.subtitle_shadow_opacity -> effectiveShadowOpacity
        R.string.subtitle_shadow_distance -> shadowDistance
        R.string.subtitle_shadow_horizontal -> effectiveShadowX
        R.string.subtitle_shadow_vertical -> effectiveShadowY
        R.string.subtitle_shadow_blur -> effectiveShadowRadius
        R.string.subtitle_outline_width -> edgeThickness
        R.string.background_opacity -> backgroundOpacity
        else -> error("Unknown subtitle setting")
    }

private fun LazyListScope.color(
    label: Int,
    style: SubtitlePreferences,
    getColor: SubtitlePreferences.() -> Int,
    edit: (SubtitlePreferences.Builder.() -> Unit) -> Unit,
    palette: Array<String>,
    assign: SubtitlePreferences.Builder.(Int) -> Unit,
) {
    item {
        val index = subtitleColors.indexOf(style.getColor() and 0xFFFFFF).coerceAtLeast(0)
        AdjustableRow(
            title = stringResource(label),
            value = palette.getOrNull(index).orEmpty(),
            change = { delta ->
                edit {
                    val current = subtitleColors.indexOf(build().getColor() and 0xFFFFFF).coerceAtLeast(0)
                    assign(subtitleColors[(current + delta).mod(subtitleColors.size)])
                }
            },
            reset = { edit { assign(defaultSubtitleStyle.getColor()) } },
            accelerate = false,
        )
    }
}

private fun LazyListScope.toggle(
    label: Int,
    value: Boolean,
    edit: (SubtitlePreferences.Builder.() -> Unit) -> Unit,
    assign: SubtitlePreferences.Builder.(Boolean) -> Unit,
) {
    item {
        PanelItem(
            title = stringResource(label),
            supporting = stringResource(if (value) R.string.subtitle_setting_on else R.string.subtitle_setting_off),
            selected = value,
            onClick = { edit { assign(!value) } },
        )
    }
}

@Composable
private fun AdjustableRow(
    title: String,
    value: String,
    change: (Int) -> Unit,
    reset: () -> Unit,
    accelerate: Boolean = true,
) {
    val decreaseLabel = stringResource(R.string.subtitle_decrease)
    val increaseLabel = stringResource(R.string.subtitle_increase)
    ListItemWrapper(
        selected = false,
        onClick = reset,
        headlineContent = { Text(title) },
        supportingContent = {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { change(-1) }, modifier = Modifier.focusProperties { canFocus = false }) {
                    Text("‹", modifier = Modifier.semantics { contentDescription = decreaseLabel })
                }
                Text(value)
                IconButton(onClick = { change(1) }, modifier = Modifier.focusProperties { canFocus = false }) {
                    Text("›", modifier = Modifier.semantics { contentDescription = increaseLabel })
                }
            }
        },
        modifier =
            Modifier.onPreviewKeyEvent {
                val event = it.nativeKeyEvent
                val direction =
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> -1
                        KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                        else -> return@onPreviewKeyEvent false
                    }
                if (event.action == KeyEvent.ACTION_DOWN && (accelerate || event.repeatCount == 0)) {
                    val factor =
                        when {
                            event.repeatCount >= 36 -> 10
                            event.repeatCount >= 14 -> 4
                            else -> 1
                        }
                    change(direction * factor)
                }
                true
            },
    )
}

@Composable
private fun PanelItem(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
) {
    ListItemWrapper(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        headlineContent = { Text(title) },
        supportingContent = supporting?.let { { Text(it) } },
    )
}

private val defaultSubtitleStyle = SubtitlePreferences.newBuilder().apply { resetSubtitles() }.build()
private val subtitleColors = SubtitleSettings.colorList.map { it.toArgb() and 0xFFFFFF }

private data class FontPreview(
    val face: Typeface?,
)

@Composable
private fun FontStorageRefresh(refresh: () -> Unit) {
    val context = LocalContext.current
    val onChange by androidx.compose.runtime.rememberUpdatedState(refresh)
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { onChange() }
    DisposableEffect(context) {
        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(
                    context: Context,
                    intent: Intent,
                ) {
                    onChange()
                }
            }
        val filter =
            IntentFilter().apply {
                addAction(Intent.ACTION_MEDIA_MOUNTED)
                addAction(Intent.ACTION_MEDIA_UNMOUNTED)
                addAction(Intent.ACTION_MEDIA_REMOVED)
                addAction(Intent.ACTION_MEDIA_EJECT)
                addDataScheme("file")
            }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }
}

private enum class Screen { STYLE, FONTS, BROWSE }
