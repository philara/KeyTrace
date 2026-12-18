package io.github.xxparthparekhxx.composekeyboard.ui.theme

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ColorLens
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.SentimentSatisfiedAlt
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.xxparthparekhxx.composekeyboard.R
import io.github.xxparthparekhxx.composekeyboard.data.CustomThemeColors
import io.github.xxparthparekhxx.composekeyboard.data.KeyboardThemeType
import io.github.xxparthparekhxx.composekeyboard.theme.KeyboardColors
import io.github.xxparthparekhxx.composekeyboard.theme.buildKeyboardColors
import io.github.xxparthparekhxx.composekeyboard.theme.contrastRatio
import io.github.xxparthparekhxx.composekeyboard.theme.contrastingText

enum class ColorSlot(val titleRes: Int, val descriptionRes: Int) {
    BACKGROUND(R.string.slot_background, R.string.slot_background_desc),
    KEY_BG(R.string.slot_key_bg, R.string.slot_key_bg_desc),
    KEY_TEXT(R.string.slot_key_text, R.string.slot_key_text_desc),
    ACCENT_BG(R.string.slot_accent_bg, R.string.slot_accent_bg_desc),
    ACTION_BG(R.string.slot_action_bg, R.string.slot_action_bg_desc)
}

@Composable
fun CustomThemeEditorCard(
    initialColors: CustomThemeColors,
    onSaveAndApply: (CustomThemeColors) -> Unit,
    modifier: Modifier = Modifier
) {
    // Colours are saved as ARGB longs so they survive rotation (G3).
    var bgArgb by rememberSaveable { mutableStateOf(initialColors.background) }
    var keyBgArgb by rememberSaveable { mutableStateOf(initialColors.keyBackground) }
    var keyTextArgb by rememberSaveable { mutableStateOf(initialColors.keyTextColor) }
    var accentBgArgb by rememberSaveable { mutableStateOf(initialColors.accentKeyBackground) }
    var actionBgArgb by rememberSaveable { mutableStateOf(initialColors.actionKeyBackground) }

    val bg = Color(bgArgb)
    val keyBg = Color(keyBgArgb)
    val keyText = Color(keyTextArgb)
    val accentBg = Color(accentBgArgb)
    val actionBg = Color(actionBgArgb)

    var activeColorSlot by remember { mutableStateOf<ColorSlot?>(null) }

    // Confirmation shown when the user presses Back with unsaved changes (G3).
    var showDiscardConfirm by remember { mutableStateOf(false) }

    val currentCustomColors = CustomThemeColors(
        background = bg.toArgb().toLong(),
        keyBackground = keyBg.toArgb().toLong(),
        keyTextColor = keyText.toArgb().toLong(),
        accentKeyBackground = accentBg.toArgb().toLong(),
        accentKeyTextColor = contrastingText(accentBg).toArgb().toLong(),
        actionKeyBackground = actionBg.toArgb().toLong(),
        actionKeyTextColor = contrastingText(actionBg).toArgb().toLong()
    )

    // Back with unsaved changes asks for confirmation instead of leaving straight
    // away. Only the five slots the user edits count: the text colours are
    // derived, so they can differ from the saved ones without any edit.
    val unsaved = hasUnsavedEdits(currentCustomColors, initialColors)
    // Set once the user chose to discard: the handler steps aside and the
    // effect below forwards the Back press to the screen that owns navigation.
    var leaving by remember { mutableStateOf(false) }
    val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    BackHandler(enabled = unsaved && !leaving) {
        showDiscardConfirm = true
    }
    LaunchedEffect(leaving) {
        if (leaving) backDispatcher?.onBackPressed()
    }

    // The colours the keyboard will actually draw, derived the same way as on save.
    val derived = buildKeyboardColors(KeyboardThemeType.CUSTOM, currentCustomColors)
    // Inline contrast warning; saving is not blocked.
    val showContrastWarning = showsContrastWarning(derived)

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Palette,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.custom_theme_title),
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                }

                // Reset button. Restores the defaults from KeyboardPreferences and
                // keeps at least a 48 dp touch target (F8, I3).
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .height(48.dp)
                        .clickable {
                            val defaults = CustomThemeColors()
                            bgArgb = defaults.background
                            keyBgArgb = defaults.keyBackground
                            keyTextArgb = defaults.keyTextColor
                            accentBgArgb = defaults.accentKeyBackground
                            actionBgArgb = defaults.actionKeyBackground
                        }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.RestartAlt,
                        contentDescription = stringResource(R.string.desc_reset),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.action_reset),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Realtime Interactive Mini-Keyboard Preview
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(117.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(bg)
                    .padding(8.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    // Header strip: its icons sit on the board, not on a key.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(18.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        listOf(
                            Icons.Default.Dialpad,
                            Icons.Default.SentimentSatisfiedAlt,
                            Icons.Default.Mic,
                            Icons.Default.ContentPaste,
                            Icons.Default.Palette,
                            Icons.Default.Settings
                        ).forEach { icon ->
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = derived.headerIconColor,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }

                    // Row 1 preview
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        listOf("Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P").forEach { char ->
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(24.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(keyBg),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = char,
                                    color = keyText,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    // Row 2 preview
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1.3f)
                                .height(24.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(accentBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(text = "⇧", color = derived.accentKeyTextColor, fontSize = 11.sp)
                        }
                        listOf("A", "S", "D", "F", "G", "H", "J", "K", "L").forEach { char ->
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(24.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(keyBg),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = char,
                                    color = keyText,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .weight(1.3f)
                                .height(24.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(accentBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(text = "⌫", color = derived.accentKeyTextColor, fontSize = 11.sp)
                        }
                    }

                    // Bottom Row preview
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1.2f)
                                .height(24.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(accentBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(text = "?123", color = derived.accentKeyTextColor, fontSize = 9.sp)
                        }
                        Box(
                            modifier = Modifier
                                .weight(4f)
                                .height(24.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(keyBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(text = stringResource(R.string.key_space), color = derived.spaceBarText, fontSize = 9.sp)
                        }
                        Box(
                            modifier = Modifier
                                .weight(1.5f)
                                .height(24.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(actionBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(text = "↵", color = derived.actionKeyTextColor, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Color Slots Configuration
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ColorSlotItem(
                    slot = ColorSlot.BACKGROUND,
                    color = bg,
                    onClick = { activeColorSlot = ColorSlot.BACKGROUND }
                )
                ColorSlotItem(
                    slot = ColorSlot.KEY_BG,
                    color = keyBg,
                    onClick = { activeColorSlot = ColorSlot.KEY_BG }
                )
                ColorSlotItem(
                    slot = ColorSlot.KEY_TEXT,
                    color = keyText,
                    onClick = { activeColorSlot = ColorSlot.KEY_TEXT }
                )
                ColorSlotItem(
                    slot = ColorSlot.ACCENT_BG,
                    color = accentBg,
                    onClick = { activeColorSlot = ColorSlot.ACCENT_BG }
                )
                ColorSlotItem(
                    slot = ColorSlot.ACTION_BG,
                    color = actionBg,
                    onClick = { activeColorSlot = ColorSlot.ACTION_BG }
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Contrast warning (shown inline, never blocks saving).
            if (showContrastWarning) {
                Text(
                    text = stringResource(R.string.custom_theme_contrast_warning),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
                Spacer(modifier = Modifier.height(8.dp))
            }

            // Save & Apply Button
            Button(
                onClick = { onSaveAndApply(currentCustomColors) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(text = stringResource(R.string.custom_theme_save), fontWeight = FontWeight.Bold)
            }
        }
    }

    // Color Picker Dialog when active
    activeColorSlot?.let { slot ->
        val currentSlotColor = when (slot) {
            ColorSlot.BACKGROUND -> bg
            ColorSlot.KEY_BG -> keyBg
            ColorSlot.KEY_TEXT -> keyText
            ColorSlot.ACCENT_BG -> accentBg
            ColorSlot.ACTION_BG -> actionBg
        }

        ColorPickerDialog(
            title = stringResource(R.string.slot_title, stringResource(slot.titleRes)),
            initialColor = currentSlotColor,
            onColorSelected = { selected ->
                when (slot) {
                    ColorSlot.BACKGROUND -> bgArgb = selected.toArgb().toLong()
                    ColorSlot.KEY_BG -> keyBgArgb = selected.toArgb().toLong()
                    ColorSlot.KEY_TEXT -> keyTextArgb = selected.toArgb().toLong()
                    ColorSlot.ACCENT_BG -> accentBgArgb = selected.toArgb().toLong()
                    ColorSlot.ACTION_BG -> actionBgArgb = selected.toArgb().toLong()
                }
                activeColorSlot = null
            },
            onDismiss = { activeColorSlot = null }
        )
    }

    // Discard-confirmation dialog shown when the user presses Back with unsaved changes.
    if (showDiscardConfirm) {
        AlertDialog(
            onDismissRequest = { showDiscardConfirm = false },
            title = { Text(stringResource(R.string.custom_theme_discard_title)) },
            text = { Text(stringResource(R.string.custom_theme_discard_body)) },
            confirmButton = {
                TextButton(onClick = {
                    showDiscardConfirm = false
                    leaving = true
                }) {
                    Text(stringResource(R.string.custom_theme_discard_discard))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardConfirm = false }) {
                    Text(stringResource(R.string.custom_theme_discard_keep))
                }
            }
        )
    }
}

/** Whether [edited] differs from [saved] in one of the five slots the user edits. */
internal fun hasUnsavedEdits(edited: CustomThemeColors, saved: CustomThemeColors): Boolean =
    !sameArgb(edited.background, saved.background) ||
        !sameArgb(edited.keyBackground, saved.keyBackground) ||
        !sameArgb(edited.keyTextColor, saved.keyTextColor) ||
        !sameArgb(edited.accentKeyBackground, saved.accentKeyBackground) ||
        !sameArgb(edited.actionKeyBackground, saved.actionKeyBackground)

/**
 * The defaults are positive longs (0xFF181824), while a picked colour is stored
 * as `toArgb().toLong()`, which sign-extends; saved preferences hold either
 * form. Only the low 32 bits are the colour (U6).
 */
private fun sameArgb(a: Long, b: Long): Boolean = (a and 0xFFFFFFFFL) == (b and 0xFFFFFFFFL)

/**
 * Whether the editor warns about low contrast: key text on key background,
 * Enter text/icon on action background, header icons on the board or the Space
 * label on the keys, below the WCAG minimum. The header colour also draws text
 * in the voice panel, so it is held to the text level.
 */
internal fun showsContrastWarning(colors: KeyboardColors): Boolean =
    contrastRatio(colors.keyTextColor, colors.keyBackground) < 4.5f ||
        contrastRatio(colors.actionKeyTextColor, colors.actionKeyBackground) < 3.0f ||
        contrastRatio(colors.headerIconColor, colors.headerBackground) < 4.5f ||
        contrastRatio(colors.spaceBarText, colors.keyBackground) < 4.5f

@Composable
private fun ColorSlotItem(
    slot: ColorSlot,
    color: Color,
    onClick: () -> Unit
) {
    val hex = String.format("#%06X", 0xFFFFFF and color.toArgb())

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surface)
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(slot.titleRes),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(slot.descriptionRes),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(modifier = Modifier.width(8.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = hex,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(color)
                    .border(1.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f), CircleShape)
            )
        }
    }
}
