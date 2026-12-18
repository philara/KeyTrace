package io.github.xxparthparekhxx.composekeyboard.ui.app

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.xxparthparekhxx.composekeyboard.R
import io.github.xxparthparekhxx.composekeyboard.data.ClipboardHistoryManager
import io.github.xxparthparekhxx.composekeyboard.data.ClipboardItem
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ClipboardScreen(
    clipboardItems: List<ClipboardItem>,
    onTogglePinClip: (String) -> Unit,
    onDeleteClip: (String) -> Unit,
    onClearAllClips: () -> Unit,
    onCopyClip: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showClearDialog by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val pinLimitMessage = pluralStringResource(
        R.plurals.clip_pin_limit,
        ClipboardHistoryManager.MAX_PINNED,
        ClipboardHistoryManager.MAX_PINNED
    )

    val sortedItems = remember(clipboardItems) {
        clipboardItems.sortedWith(
            compareByDescending<ClipboardItem> { it.isPinned }
                .thenByDescending { it.timestamp }
        )
    }
    val displayedItems = remember(sortedItems, searchQuery) {
        val query = searchQuery.trim()
        if (query.isEmpty()) sortedItems
        else sortedItems.filter { it.text.contains(query, ignoreCase = true) }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text(stringResource(R.string.clip_confirm_title)) },
            text = { Text(stringResource(R.string.clip_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onClearAllClips()
                        showClearDialog = false
                    }
                ) {
                    Text(stringResource(R.string.action_clear))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
        if (clipboardItems.isNotEmpty()) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(stringResource(R.string.clip_search_hint)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null
                        )
                    },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            TextButton(onClick = { searchQuery = "" }) {
                                Text(stringResource(R.string.action_clear))
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(28.dp)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = pluralStringResource(R.plurals.clips_saved, clipboardItems.size, clipboardItems.size),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton(
                        onClick = { showClearDialog = true },
                        enabled = clipboardItems.any { !it.isPinned }
                    ) {
                        Text(stringResource(R.string.clip_clear_unpinned))
                    }
                }
            }
        }

        when {
            clipboardItems.isEmpty() -> {
                EmptyClipboardState(
                    title = stringResource(R.string.clip_empty_title),
                    body = stringResource(R.string.clip_empty_body)
                )
            }
            displayedItems.isEmpty() -> {
                EmptyClipboardState(
                    title = stringResource(R.string.clip_no_matches_title),
                    body = stringResource(R.string.clip_no_matches_body, searchQuery)
                )
            }
            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val (pinned, recent) = displayedItems.partition { it.isPinned }
                    listOf(
                        R.string.clip_section_pinned to pinned,
                        R.string.clip_section_recent to recent
                    ).forEach { (titleRes, section) ->
                        if (section.isEmpty()) return@forEach
                        item(key = "header-$titleRes") {
                            SectionHeader(
                                title = stringResource(titleRes),
                                modifier = Modifier.padding(top = 8.dp)
                            )
                        }
                        items(section, key = { it.id }) { clip ->
                            ClipboardHistoryRow(
                                clip = clip,
                                onCopy = { onCopyClip(clip.text) },
                                onTogglePin = {
                                    if (!clip.isPinned &&
                                        clipboardItems.count { it.isPinned } >= ClipboardHistoryManager.MAX_PINNED
                                    ) {
                                        scope.launch {
                                            snackbarHostState.currentSnackbarData?.dismiss()
                                            snackbarHostState.showSnackbar(pinLimitMessage)
                                        }
                                    } else {
                                        onTogglePinClip(clip.id)
                                    }
                                },
                                onDelete = { onDeleteClip(clip.id) },
                                modifier = Modifier.animateItem()
                            )
                        }
                    }
                }
            }
        }
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}

/**
 * The timestamp pattern for a clip: a locale-aware date + time skeleton whose
 * hour style follows the user's system 12/24-hour selection, instead of the
 * hard-coded "MMM d, HH:mm" that read wrong for 12-hour locales like US
 * English. `j` cannot be used directly because it follows the locale default
 * rather than the user's selection.
 */
internal fun clipboardTimestampPattern(is24Hour: Boolean, locale: Locale = Locale.getDefault()): String {
    return android.text.format.DateFormat.getBestDateTimePattern(
        locale,
        if (is24Hour) "MMMd Hm" else "MMMd hm"
    )
}

@Composable
private fun ClipboardHistoryRow(
    clip: ClipboardItem,
    onCopy: () -> Unit,
    onTogglePin: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val timestampPattern = remember {
        clipboardTimestampPattern(
            is24Hour = android.text.format.DateFormat.is24HourFormat(context),
            locale = Locale.getDefault()
        )
    }
    val formattedTime = remember(clip.timestamp, timestampPattern) {
        SimpleDateFormat(timestampPattern, Locale.getDefault()).format(Date(clip.timestamp))
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onCopy)
            .padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = clip.text,
                fontSize = 14.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 18.sp
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = formattedTime,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        IconButton(onClick = onTogglePin) {
            Icon(
                imageVector = if (clip.isPinned) Icons.Default.PushPin else Icons.Outlined.PushPin,
                contentDescription = if (clip.isPinned) stringResource(R.string.action_unpin) else stringResource(R.string.action_pin),
                tint = if (clip.isPinned) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
        IconButton(onClick = onDelete) {
            Icon(
                imageVector = Icons.Default.Delete,
                contentDescription = stringResource(R.string.desc_delete),
                tint = MaterialTheme.colorScheme.error.copy(alpha = 0.85f)
            )
        }
    }
}

@Composable
private fun EmptyClipboardState(
    title: String,
    body: String
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 32.dp)
        ) {
            Icon(
                imageVector = Icons.Default.ContentPaste,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                    .padding(14.dp)
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = title,
                fontWeight = FontWeight.SemiBold,
                fontSize = 18.sp,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = body,
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 20.sp,
                textAlign = TextAlign.Center
            )
        }
    }
}
