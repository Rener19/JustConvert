package com.justconvert.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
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

@Composable
fun DownloadsScreen(
    records: List<DownloadRecord>,
    onOpenRecord: (DownloadRecord) -> Unit,
    onShareRecord: (DownloadRecord) -> Unit,
    onRemoveRecord: (String) -> Unit,
    onClearAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmClear by remember { mutableStateOf(false) }
    val dateFormatter = remember { SimpleDateFormat("MMM d", Locale.getDefault()) }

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
                    text = "Converted MP4 videos and 320 kbps MP3 tracks will appear here so you can play or share them anytime.",
                    style = MaterialTheme.typography.bodySmall,
                    color = JustConvertColors.TextSecondary,
                    textAlign = TextAlign.Center,
                )
            }
        }
        return
    }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${records.size} saved ${if (records.size == 1) "file" else "files"}",
                style = MaterialTheme.typography.labelMedium.merge(TabularNumeralStyle),
                color = JustConvertColors.TextSecondary,
            )
            TextButton(onClick = { confirmClear = true }) {
                Text("Clear list", color = JustConvertColors.TextSecondary)
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(records, key = { it.id }) { item ->
                val isMp4 = item.format == MediaFormat.MP4
                val shape = RoundedCornerShape(14.dp)
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .clickable { onOpenRecord(item) },
                    shape = shape,
                    color = JustConvertColors.Surface,
                    border = BorderStroke(1.dp, JustConvertColors.Border),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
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
                            IconButton(onClick = { onRemoveRecord(item.id) }) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "Remove from history",
                                    tint = JustConvertColors.TextMuted,
                                )
                            }
                        }
                    }
                }
            }
            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = JustConvertColors.SurfaceDark,
            titleContentColor = JustConvertColors.TextPrimary,
            textContentColor = JustConvertColors.TextSecondary,
            title = { Text("Clear download history?") },
            text = { Text("This only clears the list inside JustConvert. Your saved MP4 and MP3 files remain on your device.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClear = false
                        onClearAll()
                    },
                ) {
                    Text("Clear", color = JustConvertColors.Error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text("Cancel", color = JustConvertColors.TextSecondary)
                }
            },
        )
    }
}
