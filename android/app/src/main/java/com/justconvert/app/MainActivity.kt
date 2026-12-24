package com.justconvert.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.justconvert.app.data.DownloadRecord
import com.justconvert.app.ui.MainViewModel
import com.justconvert.app.ui.PendingSystemDelete
import com.justconvert.app.ui.screens.ConvertScreen
import com.justconvert.app.ui.screens.DownloadsScreen
import com.justconvert.app.ui.theme.JustConvertColors
import com.justconvert.app.ui.theme.JustConvertTheme

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        handleIncomingShareIntent(intent)

        setContent {
            val windowSizeClass = calculateWindowSizeClass(this)
            val isExpanded = windowSizeClass.widthSizeClass != WindowWidthSizeClass.Compact
            JustConvertTheme {
                JustConvertRoot(
                    viewModel = viewModel,
                    isExpandedWidth = isExpanded,
                    onOpenRecord = ::openSavedRecord,
                    onShareRecord = ::shareSavedRecord,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingShareIntent(intent)
    }

    private fun handleIncomingShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val shared = intent.getStringExtra(Intent.EXTRA_TEXT)
            if (!shared.isNullOrBlank()) {
                viewModel.onSharedTextReceived(shared)
            }
        }
    }

    private fun openSavedRecord(record: DownloadRecord) {
        val uri = runCatching { Uri.parse(record.contentUri) }.getOrNull() ?: return
        val openIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, record.mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(Intent.createChooser(openIntent, "Open with")) }
    }

    private fun shareSavedRecord(record: DownloadRecord) {
        val uri = runCatching { Uri.parse(record.contentUri) }.getOrNull() ?: return
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = record.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(Intent.createChooser(shareIntent, "Share ${record.fileName}")) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun JustConvertRoot(
    viewModel: MainViewModel,
    isExpandedWidth: Boolean,
    onOpenRecord: (DownloadRecord) -> Unit,
    onShareRecord: (DownloadRecord) -> Unit,
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val downloadState by viewModel.downloadState.collectAsStateWithLifecycle()
    val history by viewModel.historyRecords.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var awaitingNotifPermission by remember { mutableStateOf(false) }
    var activeSystemDelete by remember { mutableStateOf<PendingSystemDelete?>(null) }

    val systemDeleteLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val pending = activeSystemDelete
        activeSystemDelete = null
        if (pending != null) {
            viewModel.onSystemDeleteCompleted(pending, approved = result.resultCode == Activity.RESULT_OK)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.snackbarMessages.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.toastMessages.collect { message ->
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(Unit) {
        viewModel.systemDeleteRequests.collect { pending ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                activeSystemDelete = pending
                runCatching {
                    val pi = MediaStore.createDeleteRequest(context.contentResolver, pending.uris)
                    systemDeleteLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                }.onFailure {
                    activeSystemDelete = null
                    viewModel.onSystemDeleteCompleted(pending, approved = false)
                }
            } else {
                viewModel.onSystemDeleteCompleted(pending, approved = false)
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.switchToConvertEvents.collect {
            selectedTab = 0
        }
    }

    // Request POST_NOTIFICATIONS on Android 13+ before starting background download service
    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ ->
        awaitingNotifPermission = false
        viewModel.startDownload(context)
    }

    val triggerDownload: () -> Unit = {
        if (awaitingNotifPermission) {
            // Ignore duplicate taps while permission prompt is open
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            awaitingNotifPermission = true
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            viewModel.startDownload(context)
        }
    }

    val navContent: @Composable (Modifier) -> Unit = { innerMod ->
        when (selectedTab) {
            0 -> ConvertScreen(
                uiState = uiState,
                downloadState = downloadState,
                isExpandedWidth = isExpandedWidth,
                onUrlChange = viewModel::onUrlChanged,
                onFormatChange = viewModel::onFormatSelected,
                onVideoStreamSelect = viewModel::onVideoStreamSelected,
                onAudioStreamSelect = viewModel::onAudioStreamSelected,
                onTogglePlaylistEntry = viewModel::togglePlaylistEntry,
                onSetAllPlaylistSelected = viewModel::setAllPlaylistEntriesSelected,
                onFetchClick = viewModel::fetchMedia,
                onDownloadClick = triggerDownload,
                onCancelDownload = { viewModel.cancelDownload(context) },
                onResetClick = { viewModel.reset(clearUrl = true) },
                onOpenRecord = onOpenRecord,
                onGoToDownloads = { selectedTab = 1 },
                modifier = innerMod,
            )

            else -> DownloadsScreen(
                records = history,
                onOpenRecord = onOpenRecord,
                onShareRecord = onShareRecord,
                onDeleteRecords = { ids -> viewModel.deleteRecordsFromDevice(context, ids) },
                onDeleteAll = { viewModel.deleteAllHistoryFromDevice(context) },
                modifier = innerMod,
            )
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = JustConvertColors.Bg,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = JustConvertColors.Bg,
                    titleContentColor = JustConvertColors.TextPrimary,
                ),
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.ic_justconvert_logo),
                            contentDescription = "JustConvert logo",
                            modifier = Modifier.size(30.dp),
                        )
                        Text(
                            text = "JustConvert",
                            style = MaterialTheme.typography.titleLarge,
                            color = JustConvertColors.TextPrimary,
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = viewModel::updateYtDlpEngine,
                        enabled = !uiState.isUpdatingEngine,
                    ) {
                        if (uiState.isUpdatingEngine) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = JustConvertColors.Teal,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.SystemUpdateAlt,
                                contentDescription = "Update YouTube extractor engine",
                                tint = JustConvertColors.TextSecondary,
                            )
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (!isExpandedWidth) {
                HorizontalDivider(color = JustConvertColors.Border)
                NavigationBar(
                    containerColor = JustConvertColors.SurfaceDark,
                    contentColor = JustConvertColors.TextPrimary,
                ) {
                    val itemColors = NavigationBarItemDefaults.colors(
                        selectedIconColor = JustConvertColors.Teal,
                        selectedTextColor = JustConvertColors.TextPrimary,
                        indicatorColor = Color(0xFF162C3B),
                        unselectedIconColor = JustConvertColors.TextSecondary,
                        unselectedTextColor = JustConvertColors.TextSecondary,
                    )
                    NavigationBarItem(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        icon = { Icon(Icons.Rounded.SwapHoriz, contentDescription = null) },
                        label = { Text("Convert") },
                        colors = itemColors,
                    )
                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        icon = {
                            BadgedBox(
                                badge = {
                                    if (history.isNotEmpty()) {
                                        Badge(containerColor = JustConvertColors.Orange) {
                                            Text(history.size.coerceAtMost(99).toString())
                                        }
                                    }
                                },
                            ) {
                                Icon(Icons.Rounded.DownloadDone, contentDescription = null)
                            }
                        },
                        label = { Text("Downloads") },
                        colors = itemColors,
                    )
                }
            }
        },
    ) { innerPadding ->
        if (isExpandedWidth) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                NavigationRail(
                    containerColor = JustConvertColors.SurfaceDark,
                    contentColor = JustConvertColors.TextPrimary,
                ) {
                    val railColors = NavigationRailItemDefaults.colors(
                        selectedIconColor = JustConvertColors.Teal,
                        selectedTextColor = JustConvertColors.TextPrimary,
                        indicatorColor = Color(0xFF162C3B),
                        unselectedIconColor = JustConvertColors.TextSecondary,
                        unselectedTextColor = JustConvertColors.TextSecondary,
                    )
                    NavigationRailItem(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        icon = { Icon(Icons.Rounded.SwapHoriz, contentDescription = null) },
                        label = { Text("Convert") },
                        colors = railColors,
                    )
                    NavigationRailItem(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        icon = {
                            BadgedBox(
                                badge = {
                                    if (history.isNotEmpty()) {
                                        Badge(containerColor = JustConvertColors.Orange) {
                                            Text(history.size.coerceAtMost(99).toString())
                                        }
                                    }
                                },
                            ) {
                                Icon(Icons.Rounded.DownloadDone, contentDescription = null)
                            }
                        },
                        label = { Text("Downloads") },
                        colors = railColors,
                    )
                }
                navContent(Modifier.weight(1f))
            }
        } else {
            navContent(Modifier.padding(innerPadding))
        }
    }
}
