package com.llama.llamalarm.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.llama.llamalarm.domain.Alarm
import com.llama.llamalarm.domain.Format
import com.llama.llamalarm.domain.OccurrenceCalculator
import java.time.Instant
import java.time.LocalDate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlarmListScreen(
    alarms: List<Alarm>,
    canScheduleExact: Boolean,
    onOpenSettings: () -> Unit,
    onEdit: (String) -> Unit,
    onAdd: () -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onSkipNext: (String) -> Unit,
    onPause: (Alarm) -> Unit,
    onClearPause: (String) -> Unit,
    onDelete: (String) -> Unit,
    recentlyDeleted: Alarm?,
    onUndoDelete: (String) -> Unit,
    onDismissUndo: () -> Unit,
    onRequestExactAlarmSettings: () -> Unit,
) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var pendingDelete by remember { mutableStateOf<Alarm?>(null) }
    val displayPermissions = rememberDisplayPermissions()
    // Clock order only, from midnight onward — the date/repeat schedule is not part of the sort.
    val sortedAlarms = remember(alarms) {
        alarms.sortedWith(compareBy<Alarm> { it.hour }.thenBy { it.minute })
    }
    // Pause windows that have already ended should disappear instead of lingering on the alarm.
    val expiredPauseIds = remember(alarms) {
        val today = LocalDate.now()
        alarms.filter { it.pauseEnd?.isBefore(today) == true }.map { it.id }
    }
    LaunchedEffect(expiredPauseIds) {
        expiredPauseIds.forEach(onClearPause)
    }

    val deleted = recentlyDeleted
    LaunchedEffect(deleted?.id) {
        if (deleted == null) return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = "Alarm deleted",
            actionLabel = "Undo",
            withDismissAction = true,
            duration = SnackbarDuration.Long,
        )
        if (result == SnackbarResult.ActionPerformed) {
            onUndoDelete(deleted.id)
        } else {
            onDismissUndo()
        }
    }

    val notificationsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }

    LaunchedEffect(Unit) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("Llamalarm") },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = onAdd) {
                Icon(Icons.Default.Add, contentDescription = "New alarm")
            }
        },
    ) { padding ->
        Column(modifier = Modifier.padding(padding)) {
            if (!canScheduleExact) {
                PermissionBanner(onClick = onRequestExactAlarmSettings)
            }
            if (!displayPermissions.overlay || !displayPermissions.fullScreenIntent) {
                DisplayPermissionBanner(
                    overlayAllowed = displayPermissions.overlay,
                    fullScreenIntentAllowed = displayPermissions.fullScreenIntent,
                    onOpenOverlaySettings = {
                        runCatching { context.startActivity(overlaySettingsIntent(context)) }
                    },
                    onOpenFullScreenIntentSettings = {
                        runCatching { context.startActivity(fullScreenIntentSettingsIntent(context)) }
                    },
                )
            }
            if (alarms.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.height(48.dp))
                    Text("No alarms yet", style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Tap + to create your first alarm.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(sortedAlarms, key = { it.id }) { alarm ->
                        val dismissState = rememberSwipeToDismissBoxState(
                            // A deliberate, long drag is needed, and even then the swipe only
                            // asks for confirmation instead of deleting immediately.
                            positionalThreshold = { distance -> distance * 0.72f },
                            confirmValueChange = { value ->
                                if (value == SwipeToDismissBoxValue.Settled) {
                                    true
                                } else {
                                    pendingDelete = alarm
                                    false
                                }
                            },
                        )
                        SwipeToDismissBox(
                            state = dismissState,
                            // Either direction asks to delete; the icon follows the swipe side.
                            backgroundContent = {
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        // Match the card's shape so no red peeks around its corners.
                                        .clip(CardDefaults.shape)
                                        .background(MaterialTheme.colorScheme.errorContainer)
                                        .padding(horizontal = 20.dp),
                                    horizontalArrangement = when (dismissState.targetValue) {
                                        SwipeToDismissBoxValue.StartToEnd -> Arrangement.Start
                                        else -> Arrangement.End
                                    },
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = "Delete alarm",
                                        tint = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                }
                            },
                        ) {
                            AlarmCard(
                                alarm = alarm,
                                onClick = { onEdit(alarm.id) },
                                onToggle = { onToggle(alarm.id, it) },
                                onSkipNext = { onSkipNext(alarm.id) },
                                onPause = { onPause(alarm) },
                                onClearPause = { onClearPause(alarm.id) },
                                onDelete = { pendingDelete = alarm },
                            )
                        }
                    }
                }
            }
        }
    }

    val toDelete = pendingDelete
    if (toDelete != null) {
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete alarm?") },
            text = {
                Text(
                    listOfNotNull(
                        Format.timeOfDay(toDelete.hour, toDelete.minute),
                        toDelete.label.takeIf { it.isNotBlank() },
                    ).joinToString(" · "),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    onDelete(toDelete.id)
                }) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun DisplayPermissionBanner(
    overlayAllowed: Boolean,
    fullScreenIntentAllowed: Boolean,
    onOpenOverlaySettings: () -> Unit,
    onOpenFullScreenIntentSettings: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("Let the alarm take over the screen", fontWeight = FontWeight.SemiBold)
            Text(
                "Without these, a ringing alarm may only appear as a notification.",
                style = MaterialTheme.typography.bodySmall,
            )
            if (!overlayAllowed) {
                TextButton(onClick = onOpenOverlaySettings) {
                    Text("Allow display over other apps")
                }
            }
            if (!fullScreenIntentAllowed) {
                TextButton(onClick = onOpenFullScreenIntentSettings) {
                    Text("Allow full-screen notifications")
                }
            }
        }
    }
}

@Composable
private fun PermissionBanner(onClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("Exact alarms are disabled", fontWeight = FontWeight.SemiBold)
            Text(
                "Allow alarms & reminders so llamalarm can ring on time.",
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(onClick = onClick) { Text("Open settings") }
        }
    }
}

@Composable
private fun AlarmCard(
    alarm: Alarm,
    onClick: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onSkipNext: () -> Unit,
    onPause: () -> Unit,
    onClearPause: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val today = LocalDate.now()
    // A pause is "set" as soon as a future/active window is configured; it is only "active" once
    // today actually falls inside that window. The list must not claim an alarm is paused for a
    // window that has not started yet.
    val pauseSet = alarm.pauseEnd?.let { !it.isBefore(today) } == true
    val pauseActive = alarm.isPausedOn(today)

    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (alarm.enabled) {
                MaterialTheme.colorScheme.surfaceContainerHigh
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            },
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = Format.timeOfDay(alarm.hour, alarm.minute),
                    fontSize = 34.sp,
                    fontWeight = FontWeight.Light,
                    color = if (alarm.enabled) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Text(
                    text = listOfNotNull(
                        alarm.scheduleSummary(),
                        alarm.label.takeIf { it.isNotBlank() },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val nextLine = run {
                    val now = Instant.now()
                    val next = OccurrenceCalculator.nextOccurrence(alarm, now)
                    val nextIgnoringSkip = alarm.skipNextAt?.let {
                        OccurrenceCalculator.nextOccurrenceIgnoringSkip(alarm, now)
                    }
                    val skipApplies = next != null && nextIgnoringSkip != null && next != nextIgnoringSkip
                    when {
                        !alarm.enabled -> "Off"
                        pauseActive -> "Paused until " + alarm.pauseEnd?.format(Format.dateMedium)
                        skipApplies -> "Skipped next · rings " + Format.relativeToNow(next!!)
                        next != null -> "Next " + Format.relativeToNow(next)
                        else -> "No upcoming occurrence"
                    }
                }
                Text(
                    text = nextLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (pauseActive) MaterialTheme.colorScheme.tertiary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Switch(checked = alarm.enabled, onCheckedChange = onToggle)

            IconButton(onClick = { menuOpen = true }) {
                Icon(Icons.Default.MoreVert, contentDescription = "More")
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text("Edit") },
                    onClick = {
                        menuOpen = false
                        onClick()
                    },
                )
                if (alarm.enabled && !pauseSet) {
                    DropdownMenuItem(
                        text = { Text("Skip next occurrence") },
                        onClick = {
                            menuOpen = false
                            onSkipNext()
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text(if (pauseSet) "Change pause" else "Pause…") },
                    onClick = {
                        menuOpen = false
                        onPause()
                    },
                )
                if (pauseSet) {
                    DropdownMenuItem(
                        text = { Text("Resume (clear pause)") },
                        onClick = {
                            menuOpen = false
                            onClearPause()
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text("Delete") },
                    onClick = {
                        menuOpen = false
                        onDelete()
                    },
                )
            }
        }
    }
}

@Composable
fun rememberExactAlarmPermission(): Boolean {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var allowed by remember {
        mutableStateOf(
            context.getSystemService(android.app.AlarmManager::class.java).canScheduleExactAlarms(),
        )
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                allowed = context.getSystemService(android.app.AlarmManager::class.java)
                    .canScheduleExactAlarms()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return allowed
}

data class DisplayPermissions(
    val overlay: Boolean,
    val fullScreenIntent: Boolean,
)

fun currentDisplayPermissions(context: Context): DisplayPermissions {
    val notificationManager = context.getSystemService(NotificationManager::class.java)
    return DisplayPermissions(
        overlay = Settings.canDrawOverlays(context),
        fullScreenIntent = notificationManager?.canUseFullScreenIntent() ?: true,
    )
}

@Composable
fun rememberDisplayPermissions(): DisplayPermissions {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var permissions by remember { mutableStateOf(currentDisplayPermissions(context)) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permissions = currentDisplayPermissions(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return permissions
}

fun exactAlarmSettingsIntent(context: Context): Intent =
    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}"))

fun overlaySettingsIntent(context: Context): Intent =
    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))

fun fullScreenIntentSettingsIntent(context: Context): Intent =
    Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${context.packageName}"))
