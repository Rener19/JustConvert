package com.justconvert.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.justconvert.app.data.DownloadRecord
import com.justconvert.app.data.DownloadState
import com.justconvert.app.data.MediaFormat
import com.justconvert.app.data.MediaParser
import com.justconvert.app.ui.ConvertUiState
import com.justconvert.app.ui.components.BrandGradientButton
import com.justconvert.app.ui.components.BrandGradientProgressBar
import com.justconvert.app.ui.components.MediaPreviewCard
import com.justconvert.app.ui.components.PickerRowItem
import com.justconvert.app.ui.components.StreamPickerSheet
import com.justconvert.app.ui.components.StreamSelectorTile
import com.justconvert.app.ui.components.UrlInputField
import com.justconvert.app.ui.components.rememberReducedMotion
import com.justconvert.app.ui.theme.JustConvertColors
import com.justconvert.app.ui.theme.TabularNumeralStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConvertScreen(
    uiState: ConvertUiState,
    downloadState: DownloadState,
    isExpandedWidth: Boolean,
    onUrlChange: (String) -> Unit,
    onFormatChange: (MediaFormat) -> Unit,
    onVideoStreamSelect: (String) -> Unit,
    onAudioStreamSelect: (String) -> Unit,
    onTogglePlaylistEntry: (String) -> Unit,
    onSetAllPlaylistSelected: (Boolean) -> Unit,
    onFetchClick: () -> Unit,
    onDownloadClick: () -> Unit,
    onCancelDownload: () -> Unit,
    onResetClick: () -> Unit,
    onOpenRecord: (DownloadRecord) -> Unit,
    onGoToDownloads: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val clipboard = LocalClipboardManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val haptics = LocalHapticFeedback.current
    val reducedMotion = rememberReducedMotion()
    val isDownloading = downloadState is DownloadState.Active
    val isCompleted = downloadState is DownloadState.Completed
    val isControlsLocked = isDownloading || isCompleted
    val isInputEditable = !uiState.isFetching && !isControlsLocked && uiState.mediaInfo == null

    var showVideoSheet by remember { mutableStateOf(false) }
    var showAudioSheet by remember { mutableStateOf(false) }

    val inputAndFormatSection: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            UrlInputField(
                url = uiState.urlInput,
                onUrlChange = onUrlChange,
                onPasteClick = {
                    val clip = clipboard.getText()?.text?.trim().orEmpty()
                    val url = MediaParser.extractUrl(clip) ?: clip
                    if (url.isNotBlank()) onUrlChange(url)
                },
                onClearClick = { onUrlChange("") },
                onSubmit = {
                    keyboard?.hide()
                    onFetchClick()
                },
                enabled = isInputEditable,
            )

            // Format segmented toggle (MP4 / MP3)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Format",
                    style = MaterialTheme.typography.titleSmall,
                    color = JustConvertColors.TextSecondary,
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.weight(1f)) {
                    MediaFormat.entries.forEachIndexed { index, fmt ->
                        SegmentedButton(
                            selected = uiState.selectedFormat == fmt,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onFormatChange(fmt)
                            },
                            enabled = !isControlsLocked,
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = MediaFormat.entries.size),
                            colors = SegmentedButtonDefaults.colors(
                                activeContainerColor = JustConvertColors.SurfaceActive,
                                activeContentColor = JustConvertColors.TextPrimary,
                                activeBorderColor = JustConvertColors.Teal,
                                inactiveContainerColor = JustConvertColors.Surface,
                                inactiveContentColor = JustConvertColors.TextSecondary,
                                inactiveBorderColor = JustConvertColors.BorderStrong,
                                disabledActiveContainerColor = JustConvertColors.SurfaceDark,
                                disabledActiveContentColor = JustConvertColors.TextMuted,
                                disabledActiveBorderColor = JustConvertColors.Teal.copy(alpha = 0.45f),
                                disabledInactiveContainerColor = JustConvertColors.SurfaceDark,
                                disabledInactiveContentColor = JustConvertColors.TextMuted,
                                disabledInactiveBorderColor = JustConvertColors.Border,
                            ),
                            icon = {
                                Icon(
                                    imageVector = if (fmt == MediaFormat.MP4) Icons.Rounded.VideoFile else Icons.Rounded.AudioFile,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                            label = { Text(fmt.label) },
                        )
                    }
                }
            }

            // Primary action row: Fetch (when idle) or Download + Reset (when loaded)
            if (uiState.mediaInfo == null) {
                BrandGradientButton(
                    text = if (uiState.isFetching) "Fetching streams..." else "Fetch Streams",
                    onClick = {
                        keyboard?.hide()
                        onFetchClick()
                    },
                    enabled = !uiState.isFetching && !isDownloading,
                    loading = uiState.isFetching,
                    leadingIcon = Icons.Rounded.Search,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = onResetClick,
                        enabled = !isDownloading,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, if (isDownloading) JustConvertColors.Border else JustConvertColors.BorderStrong),
                        modifier = Modifier.height(52.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            tint = if (isDownloading) JustConvertColors.TextMuted else JustConvertColors.TextSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text(
                            "Reset",
                            color = if (isDownloading) JustConvertColors.TextMuted else JustConvertColors.TextPrimary,
                        )
                    }

                    val downloadLabel = when {
                        isDownloading -> "Converting..."
                        isCompleted -> "Downloaded"
                        uiState.mediaInfo.isPlaylist -> {
                            val n = uiState.selectedPlaylistCount
                            if (n == 0) "Select videos"
                            else "Download $n ${uiState.selectedFormat.label}${if (n == 1) "" else "s"}"
                        }
                        else -> "Download ${uiState.selectedFormat.label}"
                    }

                    BrandGradientButton(
                        text = downloadLabel,
                        onClick = onDownloadClick,
                        enabled = uiState.canDownload && !isControlsLocked,
                        loading = isDownloading,
                        leadingIcon = if (isCompleted) Icons.Rounded.CheckCircle else Icons.Rounded.Download,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // Fetch error banner
            if (!uiState.fetchError.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFF33161B),
                    border = BorderStroke(1.dp, JustConvertColors.Error.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = JustConvertColors.Error,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = uiState.fetchError,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFFFDAD9),
                        )
                    }
                }
            }
        }
    }

    val mediaAndProgressSection: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            val enterTransition = if (reducedMotion) {
                fadeIn(tween(0))
            } else {
                fadeIn(tween(240)) + expandVertically(tween(260, easing = FastOutSlowInEasing))
            }
            val exitTransition = if (reducedMotion) {
                fadeOut(tween(0))
            } else {
                fadeOut(tween(160)) + shrinkVertically(tween(180))
            }

            AnimatedVisibility(
                visible = uiState.mediaInfo != null,
                enter = enterTransition,
                exit = exitTransition,
            ) {
                val info = uiState.mediaInfo
                if (info != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        MediaPreviewCard(mediaInfo = info)

                        if (info.isPlaylist) {
                            val totalCount = info.playlistEntries.size
                            val selectedCount = uiState.selectedPlaylistCount
                            val allSelected = selectedCount == totalCount && totalCount > 0
                            val listState = rememberLazyListState()
                            val rowHeightDp = 66.dp
                            val visibleRows = totalCount.coerceAtMost(5)
                            val containerHeightDp = rowHeightDp * visibleRows

                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = JustConvertColors.Surface,
                                border = BorderStroke(1.dp, JustConvertColors.Border),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "$selectedCount of $totalCount selected (${uiState.selectedFormat.label})",
                                            style = MaterialTheme.typography.labelLarge.merge(TabularNumeralStyle),
                                            color = if (isControlsLocked) JustConvertColors.TextMuted else JustConvertColors.TextPrimary,
                                        )
                                        TextButton(
                                            onClick = {
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                onSetAllPlaylistSelected(!allSelected)
                                            },
                                            enabled = !isControlsLocked,
                                        ) {
                                            Text(
                                                text = if (allSelected) "Deselect all" else "Select all",
                                                color = if (isControlsLocked) JustConvertColors.TextMuted else JustConvertColors.Teal,
                                            )
                                        }
                                    }

                                    HorizontalDivider(color = JustConvertColors.Border)

                                    LazyColumn(
                                        state = listState,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(containerHeightDp)
                                            .drawWithContent {
                                                drawContent()
                                                if (totalCount > 5) {
                                                    val layoutInfo = listState.layoutInfo
                                                    val visibleCount = layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)
                                                    val trackPad = 6.dp.toPx()
                                                    val barWidth = 3.5.dp.toPx()
                                                    val trackHeight = (size.height - trackPad * 2).coerceAtLeast(1f)
                                                    val thumbHeight = (trackHeight * (visibleCount.toFloat() / totalCount))
                                                        .coerceAtLeast(24.dp.toPx())
                                                        .coerceAtMost(trackHeight)
                                                    val maxIndex = (totalCount - visibleCount).coerceAtLeast(1)
                                                    val scrollFrac = (listState.firstVisibleItemIndex.toFloat() / maxIndex).coerceIn(0f, 1f)
                                                    val thumbTop = trackPad + (trackHeight - thumbHeight) * scrollFrac
                                                    val barX = size.width - barWidth - 3.dp.toPx()
                                                    drawRoundRect(
                                                        color = Color(0x552A3442),
                                                        topLeft = Offset(barX, trackPad),
                                                        size = Size(barWidth, trackHeight),
                                                        cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
                                                    )
                                                    drawRoundRect(
                                                        color = JustConvertColors.Teal.copy(alpha = 0.85f),
                                                        topLeft = Offset(barX, thumbTop),
                                                        size = Size(barWidth, thumbHeight),
                                                        cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
                                                    )
                                                }
                                            },
                                    ) {
                                        itemsIndexed(
                                            items = info.playlistEntries,
                                            key = { idx, item -> "${item.id}_$idx" },
                                        ) { idx, entry ->
                                            val isChecked = entry.id in uiState.selectedPlaylistIds
                                            Column {
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .height(rowHeightDp - 1.dp)
                                                        .clickable(enabled = !isControlsLocked) {
                                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                            onTogglePlaylistEntry(entry.id)
                                                        }
                                                        .padding(start = 6.dp, end = if (totalCount > 5) 14.dp else 8.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                ) {
                                                    Checkbox(
                                                        checked = isChecked,
                                                        onCheckedChange = if (isControlsLocked) null else { _ ->
                                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                            onTogglePlaylistEntry(entry.id)
                                                        },
                                                        enabled = !isControlsLocked,
                                                        colors = CheckboxDefaults.colors(
                                                            checkedColor = JustConvertColors.Teal,
                                                            uncheckedColor = JustConvertColors.BorderStrong,
                                                            checkmarkColor = Color.White,
                                                            disabledCheckedColor = JustConvertColors.Teal.copy(alpha = 0.4f),
                                                            disabledUncheckedColor = JustConvertColors.Border,
                                                        ),
                                                    )

                                                    if (!entry.thumbnailUrl.isNullOrBlank()) {
                                                        Box(
                                                            modifier = Modifier
                                                                .width(58.dp)
                                                                .height(33.dp)
                                                                .clip(RoundedCornerShape(6.dp))
                                                                .background(JustConvertColors.SurfaceActive),
                                                        ) {
                                                            AsyncImage(
                                                                model = entry.thumbnailUrl,
                                                                contentDescription = null,
                                                                contentScale = ContentScale.Crop,
                                                                alpha = if (isChecked && !isControlsLocked) 1f else 0.45f,
                                                                modifier = Modifier.fillMaxSize(),
                                                            )
                                                        }
                                                    }

                                                    Column(
                                                        modifier = Modifier.weight(1f),
                                                        verticalArrangement = Arrangement.spacedBy(1.dp),
                                                    ) {
                                                        Text(
                                                            text = entry.title,
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = if (isChecked && !isControlsLocked) JustConvertColors.TextPrimary else JustConvertColors.TextMuted,
                                                            maxLines = 2,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                        val dur = MediaParser.formatDuration(entry.durationSeconds)
                                                        Text(
                                                            text = if (dur.isNotBlank()) "#${idx + 1}  •  $dur" else "#${idx + 1}",
                                                            style = MaterialTheme.typography.labelMedium.merge(TabularNumeralStyle),
                                                            color = JustConvertColors.TextMuted,
                                                        )
                                                    }
                                                }
                                                if (idx < totalCount - 1) {
                                                    HorizontalDivider(
                                                        color = JustConvertColors.Border.copy(alpha = 0.6f),
                                                        modifier = Modifier.padding(horizontal = 12.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            if (uiState.selectedFormat == MediaFormat.MP4) {
                                val vid = uiState.selectedVideoStream
                                StreamSelectorTile(
                                    label = "Video Stream",
                                    value = vid?.displayTitle ?: "Unavailable",
                                    subtitle = vid?.displaySubtitle.orEmpty(),
                                    enabled = !isControlsLocked && info.videoStreams.isNotEmpty(),
                                    onClick = { showVideoSheet = true },
                                )
                            }
                            val aud = uiState.selectedAudioStream
                            StreamSelectorTile(
                                label = if (uiState.selectedFormat == MediaFormat.MP3) {
                                    "Audio Stream (converted to 320 kbps MP3)"
                                } else {
                                    "Audio Stream"
                                },
                                value = aud?.displayTitle ?: "Unavailable",
                                subtitle = aud?.displaySubtitle.orEmpty(),
                                enabled = !isControlsLocked && info.audioStreams.isNotEmpty(),
                                onClick = { showAudioSheet = true },
                            )
                        }
                    }
                }
            }

            // Progress / Completion / Error Status Card
            when (downloadState) {
                is DownloadState.Idle -> {
                    if (uiState.mediaInfo == null && !uiState.isFetching) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = JustConvertColors.SurfaceDark,
                            border = BorderStroke(1.dp, JustConvertColors.Border),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "Ready to convert",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = JustConvertColors.TextPrimary,
                                )
                                Text(
                                    text = "Paste a link above or tap Share → JustConvert directly from the YouTube app. MP4 saves to Movies/JustConvert and MP3 (320 kbps) saves to Music/JustConvert.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = JustConvertColors.TextSecondary,
                                )
                            }
                        }
                    }
                }

                is DownloadState.Active -> {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = JustConvertColors.Surface,
                        border = BorderStroke(1.dp, JustConvertColors.BorderStrong),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = downloadState.phaseLabel,
                                    style = MaterialTheme.typography.titleSmall.merge(TabularNumeralStyle),
                                    color = JustConvertColors.TextPrimary,
                                    modifier = Modifier.weight(1f),
                                )
                                if (downloadState.totalItems > 1) {
                                    Text(
                                        text = "${downloadState.currentItem} / ${downloadState.totalItems}",
                                        style = MaterialTheme.typography.labelMedium.merge(TabularNumeralStyle),
                                        color = JustConvertColors.OrangeBright,
                                    )
                                }
                            }
                            BrandGradientProgressBar(
                                progressPercent = downloadState.progressPercent,
                                completed = false,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = downloadState.title,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = JustConvertColors.TextSecondary,
                                    maxLines = 1,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = onCancelDownload) {
                                    Icon(
                                        imageVector = Icons.Rounded.Cancel,
                                        contentDescription = null,
                                        tint = JustConvertColors.Error,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.size(4.dp))
                                    Text("Cancel", color = JustConvertColors.Error)
                                }
                            }
                        }
                    }
                }

                is DownloadState.Completed -> {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = JustConvertColors.Surface,
                        border = BorderStroke(1.dp, JustConvertColors.BorderStrong),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "Conversion completed  •  100%",
                                style = MaterialTheme.typography.titleSmall.merge(TabularNumeralStyle),
                                color = JustConvertColors.TextPrimary,
                            )
                            BrandGradientProgressBar(progressPercent = 100f, completed = true)
                            Text(
                                text = downloadState.summary,
                                style = MaterialTheme.typography.bodySmall.merge(TabularNumeralStyle),
                                color = JustConvertColors.TextSecondary,
                            )
                            if (downloadState.skippedNotes.isNotEmpty()) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = Color(0xFF332312),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(10.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.WarningAmber,
                                            contentDescription = null,
                                            tint = JustConvertColors.OrangeBright,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Text(
                                            text = "Skipped (${downloadState.skippedNotes.size}):\n" +
                                                downloadState.skippedNotes.take(4).joinToString("\n"),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color(0xFFFFDCC4),
                                        )
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                downloadState.lastRecord?.let { rec ->
                                    OutlinedButton(
                                        onClick = { onOpenRecord(rec) },
                                        shape = RoundedCornerShape(12.dp),
                                        border = BorderStroke(1.dp, JustConvertColors.Teal),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.PlayArrow,
                                            contentDescription = null,
                                            tint = JustConvertColors.Teal,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(modifier = Modifier.size(4.dp))
                                        Text("Open File", color = JustConvertColors.TextPrimary)
                                    }
                                }
                                OutlinedButton(
                                    onClick = onGoToDownloads,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, JustConvertColors.BorderStrong),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.FolderOpen,
                                        contentDescription = null,
                                        tint = JustConvertColors.TextSecondary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.size(4.dp))
                                    Text("Downloads", color = JustConvertColors.TextPrimary)
                                }
                            }
                        }
                    }
                }

                is DownloadState.Failed -> {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Color(0xFF33161B),
                        border = BorderStroke(1.dp, JustConvertColors.Error.copy(alpha = 0.55f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = JustConvertColors.Error,
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "Download failed",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = JustConvertColors.Error,
                                )
                                Text(
                                    text = downloadState.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFFFFDAD9),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Adaptive layout: two-pane on expanded/landscape screens, single column on portrait phones
    if (isExpandedWidth) {
        Row(
            modifier = modifier
                .fillMaxSize()
                .imePadding()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Column(
                modifier = Modifier
                    .weight(0.46f)
                    .verticalScroll(rememberScrollState()),
            ) {
                inputAndFormatSection()
            }
            Column(
                modifier = Modifier
                    .weight(0.54f)
                    .verticalScroll(rememberScrollState()),
            ) {
                mediaAndProgressSection()
            }
        }
    } else {
        Column(
            modifier = modifier
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            inputAndFormatSection()
            mediaAndProgressSection()
            Spacer(modifier = Modifier.height(12.dp))
        }
    }

    // Native Material 3 Bottom Sheets for Video & Audio Stream Selection
    val info = uiState.mediaInfo
    if (showVideoSheet && info != null) {
        StreamPickerSheet(
            title = "Select Video Stream",
            items = info.videoStreams.map { v ->
                PickerRowItem(
                    id = v.formatId,
                    title = v.displayTitle,
                    subtitle = v.displaySubtitle,
                    badge = v.codecLabel,
                )
            },
            selectedId = uiState.selectedVideoStream?.formatId,
            onSelect = { id ->
                onVideoStreamSelect(id)
                showVideoSheet = false
            },
            onDismiss = { showVideoSheet = false },
        )
    }

    if (showAudioSheet && info != null) {
        StreamPickerSheet(
            title = "Select Audio Stream",
            items = info.audioStreams.map { a ->
                PickerRowItem(
                    id = a.formatId,
                    title = a.displayTitle,
                    subtitle = a.displaySubtitle,
                    badge = a.codecLabel,
                )
            },
            selectedId = uiState.selectedAudioStream?.formatId,
            onSelect = { id ->
                onAudioStreamSelect(id)
                showAudioSheet = false
            },
            onDismiss = { showAudioSheet = false },
        )
    }
}
