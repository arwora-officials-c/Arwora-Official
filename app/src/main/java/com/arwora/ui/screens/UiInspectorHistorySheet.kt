package com.arwora.ui.screens

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.arwora.ui.components.ArworaDesignTokens
import com.arwora.ui.components.ArworaPillBadge
import com.arwora.utils.SoundEffectManager
import com.arwora.utils.UiInspectionEventKind
import com.arwora.utils.UiInspectionSnapshot
import com.arwora.utils.UiInspectorManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class InspectorHistoryFilter {
    ALL,
    ACTIVITIES,
    ELEMENTS
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UiInspectorHistorySheet(
    visible: Boolean,
    history: List<UiInspectionSnapshot>,
    onDismiss: () -> Unit
) {
    if (!visible) return

    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var activeFilter by rememberSaveable { mutableStateOf(InspectorHistoryFilter.ALL) }
    var launchStatusFeedback by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    val jsonExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            coroutineScope.launch {
                val payload = UiInspectorManager.exportSessionLogAsJson(history)
                val saved = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(payload.toByteArray(Charsets.UTF_8))
                        }
                        true
                    }.getOrDefault(false)
                }
                showMainToast(
                    context,
                    if (saved) "Exported JSON inspection log" else "Failed to export JSON log"
                )
            }
        }
    }

    val txtExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) {
            coroutineScope.launch {
                val payload = UiInspectorManager.exportSessionLogAsText(history)
                val saved = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(payload.toByteArray(Charsets.UTF_8))
                        }
                        true
                    }.getOrDefault(false)
                }
                showMainToast(
                    context,
                    if (saved) "Exported TXT inspection log" else "Failed to export TXT log"
                )
            }
        }
    }

    val filteredHistory = remember(history, searchQuery, activeFilter) {
        val q = searchQuery.trim().lowercase()
        history.filter { item ->
            val filterMatch = when (activeFilter) {
                InspectorHistoryFilter.ALL -> true
                InspectorHistoryFilter.ACTIVITIES -> item.kind == UiInspectionEventKind.ACTIVITY
                InspectorHistoryFilter.ELEMENTS -> item.kind != UiInspectionEventKind.ACTIVITY
            }
            if (!filterMatch) return@filter false
            if (q.isEmpty()) return@filter true
            item.packageName.lowercase().contains(q) ||
                item.activityName.lowercase().contains(q) ||
                (item.viewId?.lowercase()?.contains(q) == true) ||
                (item.viewClass?.lowercase()?.contains(q) == true) ||
                (item.text?.lowercase()?.contains(q) == true) ||
                item.elementSummary.lowercase().contains(q)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier.testTag("ui_inspector_history_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.History,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column {
                        Text(
                            text = "Inspector Session Log",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${history.size} recorded events • Tap Launch to start Activity via ADB/Shizuku",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("inspector_history_close_btn")
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Close session log")
                }
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search package, activity, view ID or text") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Default.Close, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
                shape = ArworaDesignTokens.InnerTileShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("inspector_history_search_input")
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = activeFilter == InspectorHistoryFilter.ALL,
                    onClick = { activeFilter = InspectorHistoryFilter.ALL },
                    label = { Text("All (${history.size})") },
                    modifier = Modifier.testTag("inspector_filter_all")
                )
                FilterChip(
                    selected = activeFilter == InspectorHistoryFilter.ACTIVITIES,
                    onClick = { activeFilter = InspectorHistoryFilter.ACTIVITIES },
                    label = {
                        Text("Activities (${history.count { it.kind == UiInspectionEventKind.ACTIVITY }})")
                    },
                    modifier = Modifier.testTag("inspector_filter_activities")
                )
                FilterChip(
                    selected = activeFilter == InspectorHistoryFilter.ELEMENTS,
                    onClick = { activeFilter = InspectorHistoryFilter.ELEMENTS },
                    label = {
                        Text("Elements (${history.count { it.kind != UiInspectionEventKind.ACTIVITY }})")
                    },
                    modifier = Modifier.testTag("inspector_filter_elements")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        SoundEffectManager.playClick()
                        jsonExportLauncher.launch("arwora_ui_inspector_log.json")
                    },
                    enabled = history.isNotEmpty(),
                    shape = ArworaDesignTokens.PillShape,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .testTag("inspector_export_json_btn")
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Export JSON", fontWeight = FontWeight.Bold, maxLines = 1)
                }

                OutlinedButton(
                    onClick = {
                        SoundEffectManager.playClick()
                        txtExportLauncher.launch("arwora_ui_inspector_log.txt")
                    },
                    enabled = history.isNotEmpty(),
                    shape = ArworaDesignTokens.PillShape,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .testTag("inspector_export_txt_btn")
                ) {
                    Icon(Icons.Default.Description, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Export TXT", fontWeight = FontWeight.Bold, maxLines = 1)
                }

                IconButton(
                    onClick = {
                        SoundEffectManager.playClick()
                        UiInspectorManager.clearInspections()
                        launchStatusFeedback = null
                    },
                    enabled = history.isNotEmpty(),
                    modifier = Modifier.testTag("inspector_clear_history_btn")
                ) {
                    Icon(
                        Icons.Default.DeleteSweep,
                        contentDescription = "Clear session history",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }

            launchStatusFeedback?.let { (ok, msg) ->
                val accent = if (ok) Color(0xFF10B981) else Color(0xFFF59E0B)
                Surface(
                    shape = ArworaDesignTokens.InnerTileShape,
                    color = accent.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.4f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("inspector_launch_feedback_banner")
                ) {
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }

            if (filteredHistory.isEmpty()) {
                Surface(
                    shape = ArworaDesignTokens.InnerTileShape,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                    border = ArworaDesignTokens.innerTileBorder(),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.History,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(32.dp)
                        )
                        Text(
                            text = if (history.isEmpty()) "No Inspection Events Yet" else "No Matching Entries",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (history.isEmpty()) {
                                "Turn on UI & Activity Inspector and browse or tap views to build a live timeline."
                            } else {
                                "Try clearing your search filter."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                        .testTag("inspector_history_list"),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filteredHistory, key = { it.id }) { entry ->
                        val kindColor = when (entry.kind) {
                            UiInspectionEventKind.ACTIVITY -> Color(0xFF60A5FA)
                            UiInspectionEventKind.CLICK -> Color(0xFF10B981)
                            UiInspectionEventKind.CROSSHAIR -> Color(0xFF00E5FF)
                        }
                        val canLaunchActivity = UiInspectorManager.buildLaunchActivityCommand(
                            entry.packageName,
                            entry.activityName
                        ) != null

                        Surface(
                            shape = ArworaDesignTokens.InnerTileShape,
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f),
                            border = ArworaDesignTokens.innerTileBorder(),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    ArworaPillBadge(
                                        text = entry.kind.name,
                                        tint = kindColor,
                                        showDot = true
                                    )
                                    Text(
                                        text = timeFormatter.format(Date(entry.timestampMillis)),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }

                                if (entry.packageName.isNotBlank()) {
                                    Text(
                                        text = entry.packageName,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = Color(0xFFA78BFA),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                Text(
                                    text = entry.activityName,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )

                                if (entry.kind != UiInspectionEventKind.ACTIVITY) {
                                    Text(
                                        text = entry.elementSummary,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                val metaParts = buildList {
                                    if (!entry.viewId.isNullOrBlank()) add("ID: ${entry.viewId}")
                                    if (entry.tapX != null && entry.tapY != null) add("(${entry.tapX}, ${entry.tapY})")
                                    if (!entry.dimensionsLabel.isNullOrBlank()) add(entry.dimensionsLabel)
                                    if (!entry.stateFlagsLabel.isNullOrBlank()) add(entry.stateFlagsLabel)
                                }
                                if (metaParts.isNotEmpty()) {
                                    Text(
                                        text = metaParts.joinToString(" • "),
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    TextButton(
                                        onClick = {
                                            SoundEffectManager.playClick()
                                            val clip = buildString {
                                                append("Package: ${entry.packageName}\n")
                                                append("Activity: ${entry.activityName}")
                                                if (!entry.viewId.isNullOrBlank()) append("\nID: ${entry.viewId}")
                                                if (entry.tapX != null && entry.tapY != null) {
                                                    append("\nCoords: ${entry.tapX}, ${entry.tapY}")
                                                }
                                            }
                                            if (UiInspectorManager.copyToClipboard(context, "Inspector Entry", clip)) {
                                                Toast.makeText(context, "Copied entry details", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    ) {
                                        Icon(
                                            Icons.Default.ContentCopy,
                                            contentDescription = null,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Copy", fontWeight = FontWeight.Bold)
                                    }

                                    if (canLaunchActivity) {
                                        Spacer(modifier = Modifier.width(4.dp))
                                        OutlinedButton(
                                            onClick = {
                                                SoundEffectManager.playClick()
                                                coroutineScope.launch {
                                                    val res = UiInspectorManager.launchActivityViaPrivilegedShell(
                                                        context = context,
                                                        packageName = entry.packageName,
                                                        activityName = entry.activityName
                                                    )
                                                    launchStatusFeedback = res.success to res.message
                                                    showMainToast(context, res.message)
                                                }
                                            },
                                            shape = ArworaDesignTokens.PillShape,
                                            modifier = Modifier.testTag("inspector_launch_activity_${entry.id}")
                                        ) {
                                            Icon(
                                                Icons.Default.PlayArrow,
                                                contentDescription = null,
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Launch", fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

private fun showMainToast(context: Context, message: String) {
    if (Looper.myLooper() == Looper.getMainLooper()) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    } else {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }
}
