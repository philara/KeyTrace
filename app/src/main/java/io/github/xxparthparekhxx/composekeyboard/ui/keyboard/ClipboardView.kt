package io.github.xxparthparekhxx.composekeyboard.ui.keyboard

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.xxparthparekhxx.composekeyboard.R
import io.github.xxparthparekhxx.composekeyboard.data.ClipboardHistoryManager
import io.github.xxparthparekhxx.composekeyboard.data.ClipboardItem
import io.github.xxparthparekhxx.composekeyboard.theme.LocalKeyboardColors
import io.github.xxparthparekhxx.composekeyboard.theme.fadedTextOn
import io.github.xxparthparekhxx.composekeyboard.ui.app.clipboardTimestampPattern
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ClipboardView(
    clipboardManager: ClipboardHistoryManager,
    hapticEnabled: Boolean,
    isSearching: Boolean,
    searchQuery: String,
    onStartSearch: () -> Unit,
    onClearQuery: () -> Unit,
    onEndSearch: () -> Unit,
    onClipSelected: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalKeyboardColors.current
    val view = LocalView.current
    val history by clipboardManager.history.collectAsState()
    var confirmingClear by remember { mutableStateOf(false) }
    val hasUnpinned = remember(history) { history.any { !it.isPinned } }
    var pinLimitNoticeSeq by remember { mutableIntStateOf(0) }
    val pinLimitMessage = pluralStringResource(
        R.plurals.clip_pin_limit,
        ClipboardHistoryManager.MAX_PINNED,
        ClipboardHistoryManager.MAX_PINNED
    )

    LaunchedEffect(isSearching, hasUnpinned) {
        if (isSearching || !hasUnpinned) {
            confirmingClear = false
        }
    }

    LaunchedEffect(clipboardManager) {
        clipboardManager.pinLimitReached.collect {
            pinLimitNoticeSeq++
        }
    }
    LaunchedEffect(pinLimitNoticeSeq) {
        if (pinLimitNoticeSeq > 0) {
            delay(3_000L)
            pinLimitNoticeSeq = 0
        }
    }

    // Prioritize pinned clips first, then newest
    val sortedHistory = remember(history) {
        history.sortedWith(compareByDescending<ClipboardItem> { it.isPinned }.thenByDescending { it.timestamp })
    }

    val displayedItems = remember(sortedHistory, searchQuery) {
        if (searchQuery.isBlank()) sortedHistory
        else sortedHistory.filter { it.text.contains(searchQuery.trim(), ignoreCase = true) }
    }

    fun triggerHaptic() {
        if (hapticEnabled) {
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.background)
    ) {
        // Top Header / Search bar
        if (isSearching) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .background(colors.headerBackground)
                    .padding(start = 8.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = stringResource(R.string.desc_search),
                    tint = colors.indicator,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                // The query is typed on the key rows below the panel: nothing
                // in an IME window takes text input, so this bar only shows it
                // (E1). Keep the tail in view and draw the caret ourselves.
                val scrollState = rememberScrollState()
                LaunchedEffect(scrollState) {
                    snapshotFlow { scrollState.maxValue }.collect { scrollState.scrollTo(it) }
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(scrollState, enabled = false),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (searchQuery.isNotEmpty()) {
                        Text(
                            text = searchQuery,
                            color = colors.keyTextColor,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 1.dp)
                            .width(2.dp)
                            .height(18.dp)
                            .background(colors.indicator)
                    )
                    if (searchQuery.isEmpty()) {
                        Text(
                            text = stringResource(R.string.clipboard_search_hint),
                            color = colors.keyTextColor.copy(alpha = 0.45f),
                            fontSize = 13.sp,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                if (searchQuery.isNotEmpty()) {
                    val clearSearchDesc = stringResource(R.string.desc_clear_search)
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .semantics { contentDescription = clearSearchDesc }
                            .clickable(role = Role.Button, onClick = onClearQuery)
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = null,
                            tint = colors.secondaryOnBoard,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                ClipboardHeaderChip(
                    backgroundColor = colors.accentKeyBackground,
                    onClick = {
                        triggerHaptic()
                        onEndSearch()
                    }
                ) {
                    Text(
                        text = stringResource(R.string.action_cancel),
                        color = colors.accentKeyTextColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        } else if (confirmingClear) {
            // Confirm inline rather than opening a system dialog from the IME window,
            // and rather than holding deleted plaintext in memory for an undo timeout.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .background(colors.headerBackground)
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.clip_confirm_title),
                    color = colors.keyTextColor,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ClipboardHeaderChip(
                        backgroundColor = colors.accentKeyBackground,
                        onClick = {
                            triggerHaptic()
                            confirmingClear = false
                        }
                    ) {
                        Text(
                            text = stringResource(R.string.action_cancel),
                            color = colors.accentKeyTextColor,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    ClipboardHeaderChip(
                        backgroundColor = colors.actionKeyBackground,
                        onClick = {
                            triggerHaptic()
                            clipboardManager.clearAllUnpinned()
                            confirmingClear = false
                        }
                    ) {
                        Text(
                            text = stringResource(R.string.action_clear),
                            color = colors.actionKeyTextColor,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .background(colors.headerBackground)
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentPaste,
                        contentDescription = null,
                        tint = colors.headerIconColor,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.clipboard_title),
                        color = colors.keyTextColor,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (history.isNotEmpty()) {
                        // Search icon button
                        val searchClipboardDesc = stringResource(R.string.desc_search_clipboard)
                        ClipboardHeaderChip(
                            backgroundColor = colors.accentKeyBackground,
                            modifier = Modifier.semantics { contentDescription = searchClipboardDesc },
                            onClick = {
                                triggerHaptic()
                                onStartSearch()
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = null,
                                tint = colors.accentKeyTextColor,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        // Clear unpinned
                        if (hasUnpinned) {
                            ClipboardHeaderChip(
                                backgroundColor = colors.accentKeyBackground,
                                onClick = {
                                    triggerHaptic()
                                    confirmingClear = true
                                }
                            ) {
                                Text(
                                    text = stringResource(R.string.action_clear),
                                    color = colors.accentKeyTextColor,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }

                    // Return to ABC
                    ClipboardHeaderChip(
                        backgroundColor = colors.actionKeyBackground,
                        horizontalPadding = 10.dp,
                        onClick = {
                            triggerHaptic()
                            onClose()
                        }
                    ) {
                        Text(
                            text = stringResource(R.string.key_abc),
                            color = colors.actionKeyTextColor,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                    }
                }
            }
        }

        if (pinLimitNoticeSeq > 0) {
            Text(
                text = pinLimitMessage,
                color = colors.indicator,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.keyBackground)
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }

        if (displayedItems.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = if (isSearching) Icons.Default.Search else Icons.Default.ContentPaste,
                        contentDescription = null,
                        tint = colors.secondaryOnBoard.copy(alpha = 0.4f),
                        modifier = Modifier.size(36.dp)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = if (isSearching) stringResource(R.string.clip_empty_search_title) else stringResource(R.string.clip_empty_title_ime),
                        color = colors.secondaryOnBoard,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = if (isSearching) stringResource(R.string.clip_empty_search_body) else stringResource(R.string.clip_empty_body_ime),
                        color = fadedTextOn(colors.secondaryOnBoard, colors.background, 0.6f),
                        fontSize = 11.sp
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                contentPadding = PaddingValues(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(displayedItems, key = { it.id }) { item ->
                    ClipboardItemCard(
                        item = item,
                        hapticEnabled = hapticEnabled,
                        onPaste = {
                            triggerHaptic()
                            onClipSelected(item.text)
                        },
                        onTogglePin = {
                            triggerHaptic()
                            clipboardManager.togglePin(item.id)
                        },
                        onDelete = {
                            triggerHaptic()
                            clipboardManager.deleteClip(item.id)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ClipboardItemCard(
    item: ClipboardItem,
    hapticEnabled: Boolean,
    onPaste: () -> Unit,
    onTogglePin: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = LocalKeyboardColors.current
    val context = LocalContext.current
    val is24Hour = android.text.format.DateFormat.is24HourFormat(context)
    val locale = LocalLocale.current.platformLocale
    val timestampPattern = remember(is24Hour, locale) {
        clipboardTimestampPattern(is24Hour = is24Hour, locale = locale)
    }
    val formattedTime = remember(item.timestamp, timestampPattern, locale) {
        SimpleDateFormat(timestampPattern, locale).format(Date(item.timestamp))
    }
    val pasteDesc = stringResource(R.string.desc_paste_clip, item.text.take(40))
    val pinDesc = if (item.isPinned) stringResource(R.string.desc_unpin_clip)
        else stringResource(R.string.desc_pin_clip)
    val deleteDesc = stringResource(R.string.desc_delete_clip)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .border(
                width = if (item.isPinned) 1.5.dp else 1.dp,
                color = if (item.isPinned) colors.indicator else colors.accentKeyBackground.copy(alpha = 0.6f),
                shape = RoundedCornerShape(8.dp)
            )
            .background(colors.keyBackground)
            .semantics {
                role = Role.Button
                contentDescription = pasteDesc
            }
            .clickable { onPaste() }
            .padding(start = 10.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 6.dp)
        ) {
            Text(
                text = item.text,
                color = colors.keyTextColor,
                fontSize = 13.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (item.isPinned) {
                    Text(
                        text = stringResource(R.string.clip_pinned_prefix),
                        color = colors.indicator,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = formattedTime,
                    color = fadedTextOn(colors.secondaryOnKey, colors.keyBackground, 0.6f),
                    fontSize = 10.sp
                )
            }
        }

        Spacer(modifier = Modifier.width(4.dp))

        ClipboardItemActionButton(
            description = pinDesc,
            onClick = onTogglePin
        ) {
            Icon(
                imageVector = if (item.isPinned) Icons.Default.PushPin else Icons.Outlined.PushPin,
                contentDescription = null,
                tint = if (item.isPinned) colors.indicator else colors.secondaryOnKey.copy(alpha = 0.6f),
                modifier = Modifier.size(16.dp)
            )
        }

        ClipboardItemActionButton(
            description = deleteDesc,
            onClick = onDelete
        ) {
            Icon(
                imageVector = Icons.Default.Delete,
                contentDescription = null,
                tint = colors.secondaryOnKey.copy(alpha = 0.6f),
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

/** Keeps header chips visually compact while guaranteeing a 48 dp touch target. */
@Composable
private fun ClipboardHeaderChip(
    backgroundColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 8.dp,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(backgroundColor)
                .padding(horizontal = horizontalPadding, vertical = 4.dp),
            contentAlignment = Alignment.Center
        ) {
            content()
        }
    }
}

@Composable
private fun ClipboardItemActionButton(
    description: String,
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .semantics { contentDescription = description }
            .clickable(role = Role.Button, onClick = onClick)
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}
