package com.justconvert.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.justconvert.app.data.DownloadRecord
import com.justconvert.app.data.MediaFormat
import com.justconvert.app.data.MediaParser
import com.justconvert.app.ui.theme.JustConvertColors
import com.justconvert.app.ui.theme.TabularNumeralStyle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DownloadsScreen(
    records: List<DownloadRecord>,
    onOpenRecord: (DownloadRecord) -> Unit,
    onShareRecord: (DownloadRecord) -> Unit,
    onDeleteRecords: (Set<String>) -> Unit,
    onDeleteAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pendingDeleteIds by remember { mutableStateOf<Set<String>?>(null) }
    var pendingDeleteLabel by remember { mutableStateOf("") }
    var confirmDeleteAll by remember { mutableStateOf(false) }
    val dateFormatter = remember { SimpleDateFormat("MMM d", Locale.getDefault()) }

    val inSelectionMode = selectedIds.isNotEmpty()

    // Prune any deleted IDs from selection state automatically
    LaunchedEffect(records) {
        val validIds = records.mapTo(HashSet()) { it.id }
        val filtered = selectedIds.filterTo(HashSet()) { it in validIds }
        if (filtered.size != selectedIds.size) {
            selectedIds = filtered
        }
    }

    // Back button clears multi-select cleanly
    BackHandler(enabled = inSelectionMode) {
        selectedIds = emptySet()
    }

    if (records.isEmpty()) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .padding(32.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = JustConvertColors.Surface,
                    border = BorderStroke(1.dp, JustConvertColors.Border),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DownloadDone,
                        contentDescription = null,
                        tint = JustConvertColors.Teal,
                        modifier = Modifier
                            .padding(18.dp)
                            .size(34.dp),
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "No downloads yet",
                    style = MaterialTheme.typography.titleMedium,
                    color = JustConvertColors.TextPrimary,
                )
                Text(
                    text = "Converted MP4 videos and 320 kbps MP3 tracks will appear here so you can play, share, or delete them anytime.",
                    style = MaterialTheme.typography.bodySmall,
                    color = JustConvertColors.TextSecondary,
                    textAlign = TextAlign.Center,
                )
            }
        }
        return
    }

    // Outer container catches taps outside items to deselect everything
    Box(
        modifier = modifier
            .fillMaxSize()
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = inSelectionMode,
                onClick = { selectedIds = emptySet() },
            ),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (inSelectionMode) {
                val allSelected = selectedIds.size == records.size
                Surface(
                    color = JustConvertColors.SurfaceDark,
                    border = BorderStroke(1.dp, JustConvertColors.Border),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { selectedIds = emptySet() }) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Clear selection",
                                    tint = JustConvertColors.TextSecondary,
                                )
                            }
                            Text(
                                text = "${selectedIds.size} selected",
                                style = MaterialTheme.typography.titleSmall.merge(TabularNumeralStyle),
                                color = JustConvertColors.TextPrimary,
                            )
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    selectedIds = if (allSelected) {
                                        emptySet()
                                    } else {
                                        records.map { it.id }.toSet()
                                    }
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SelectAll,
                                    contentDescription = null,
                                    tint = JustConvertColors.Teal,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.size(4.dp))
                                Text(
                                    text = if (allSelected) "Deselect all" else "Select all",
                                    color = JustConvertColors.Teal,
                                )
                            }

                            TextButton(
                                onClick = {
                                    val count = selectedIds.size
                                    pendingDeleteIds = selectedIds
                                    pendingDeleteLabel = if (count == 1) {
                                        val rec = records.firstOrNull { it.id in selectedIds }
                                        "\"${rec?.fileName ?: "this file"}\""
                                    } else {
                                        "$count selected files"
                                    }
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = null,
                                    tint = JustConvertColors.Error,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.size(4.dp))
                                Text("Delete", color = JustConvertColors.Error)
                            }
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${records.size} saved ${if (records.size == 1) "file" else "files"}  •  Hold to select",
                        style = MaterialTheme.typography.labelMedium.merge(TabularNumeralStyle),
                        color = JustConvertColors.TextSecondary,
                    )
                    TextButton(onClick = { confirmDeleteAll = true }) {
                        Text("Delete all", color = JustConvertColors.Error)
                    }
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(records, key = { it.id }) { item ->
                    val isMp4 = item.format == MediaFormat.MP4
                    val isSelected = item.id in selectedIds
                    val shape = RoundedCornerShape(14.dp)

                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .combinedClickable(
                                onClick = {
                                    if (inSelectionMode) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        selectedIds = if (isSelected) selectedIds - item.id else selectedIds + item.id
                                    } else {
                                        onOpenRecord(item)
                                    }
                                },
                                onLongClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    selectedIds = if (isSelected) selectedIds - item.id else selectedIds + item.id
                                },
                            ),
                        shape = shape,
                        color = if (isSelected) Color(0xFF172B3A) else JustConvertColors.Surface,
                        border = BorderStroke(
                            width = if (isSelected) 1.5.dp else 1.dp,
                            color = if (isSelected) JustConvertColors.Teal else JustConvertColors.Border,
                        ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (inSelectionMode) {
                                Checkbox(
                                    checked = isSelected,
                                    onCheckedChange = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        selectedIds = if (isSelected) selectedIds - item.id else selectedIds + item.id
                                    },
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = JustConvertColors.Teal,
                                        uncheckedColor = JustConvertColors.BorderStrong,
                                        checkmarkColor = Color.White,
                                    ),
                                )
                            } else {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (isMp4) Color(0xFF133346) else Color(0xFF3E2312),
                                ) {
                                    Icon(
                                        imageVector = if (isMp4) Icons.Rounded.VideoFile else Icons.Rounded.AudioFile,
                                        contentDescription = item.format.label,
                                        tint = if (isMp4) JustConvertColors.Teal else JustConvertColors.OrangeBright,
                                        modifier = Modifier
                                            .padding(10.dp)
                                            .size(22.dp),
                                    )
                                }
                            }

                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = item.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = JustConvertColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val meta = buildString {
                                    append(item.format.label)
                                    val sz = MediaParser.formatFileSize(item.fileSizeBytes)
                                    if (sz.isNotBlank()) {
                                        append("  •  ")
                                        append(sz)
                                    }
                                    if (item.timestampMs > 0L) {
                                        append("  •  ")
                                        append(dateFormatter.format(Date(item.timestampMs)))
                                    }
                                }
                                Text(
                                    text = meta,
                                    style = MaterialTheme.typography.bodySmall.merge(TabularNumeralStyle),
                                    color = JustConvertColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            if (!inSelectionMode) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(onClick = { onOpenRecord(item) }) {
                                        Icon(
                                            imageVector = Icons.Rounded.PlayArrow,
                                            contentDescription = "Open ${item.title}",
                                            tint = JustConvertColors.Teal,
                                        )
                                    }
                                    IconButton(onClick = { onShareRecord(item) }) {
                                        Icon(
                                            imageVector = Icons.Rounded.Share,
                                            contentDescription = "Share ${item.title}",
                                            tint = JustConvertColors.TextSecondary,
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            pendingDeleteIds = setOf(item.id)
                                            pendingDeleteLabel = "\"${item.fileName}\""
                                        },
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.DeleteOutline,
                                            contentDescription = "Delete ${item.title}",
                                            tint = JustConvertColors.TextMuted,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Tapping empty space below list items also deselects everything
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp)
                            .combinedClickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                enabled = inSelectionMode,
                                onClick = { selectedIds = emptySet() },
                            ),
                    )
                }
            }
        }
    }

    val toDelete = pendingDeleteIds
    if (toDelete != null) {
        val count = toDelete.size
        AlertDialog(
            onDismissRequest = { pendingDeleteIds = null },
            containerColor = JustConvertColors.SurfaceDark,
            titleContentColor = JustConvertColors.TextPrimary,
            textContentColor = JustConvertColors.TextSecondary,
            title = { Text(if (count == 1) "Delete file?" else "Delete $count files?") },
            text = {
                Text("This will permanently delete $pendingDeleteLabel from your phone storage.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteIds = null
                        selectedIds = selectedIds - toDelete
                        onDeleteRecords(toDelete)
                    },
                ) {
                    Text("Delete", color = JustConvertColors.Error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteIds = null }) {
                    Text("Cancel", color = JustConvertColors.TextSecondary)
                }
            },
        )
    }

    if (confirmDeleteAll) {
        AlertDialog(
            onDismissRequest = { confirmDeleteAll = false },
            containerColor = JustConvertColors.SurfaceDark,
            titleContentColor = JustConvertColors.TextPrimary,
            textContentColor = JustConvertColors.TextSecondary,
            title = { Text("Delete all ${records.size} files?") },
            text = {
                Text("This will permanently delete all ${records.size} downloaded files from your phone storage.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDeleteAll = false
                        selectedIds = emptySet()
                        onDeleteAll()
                    },
                ) {
                    Text("Delete all", color = JustConvertColors.Error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteAll = false }) {
                    Text("Cancel", color = JustConvertColors.TextSecondary)
                }
            },
        )
    }
}
