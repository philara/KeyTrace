package org.philara.keytrace.ui.keyboard

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Height
import androidx.compose.material.icons.filled.SentimentSatisfiedAlt
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Gesture
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.philara.keytrace.R
import org.philara.keytrace.data.KeyboardSettings
import org.philara.keytrace.theme.KeyboardColors
import org.philara.keytrace.theme.LocalKeyboardColors
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun QuickSettingsView(
    settings: KeyboardSettings,
    hapticEnabled: Boolean,
    onHapticToggled: (Boolean) -> Unit,
    onSoundToggled: (Boolean) -> Unit,
    onNumberRowToggled: (Boolean) -> Unit,
    onAutoCapsToggled: (Boolean) -> Unit,
    onSwipeTypingToggled: (Boolean) -> Unit,
    onAutoCorrectToggled: (Boolean) -> Unit,
    onHeightMultiplierChanged: (Float) -> Unit,
    onOpenFullSettings: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onFontScaleChanged: (Float) -> Unit = {},
    onEmojiScaleChanged: (Float) -> Unit = {}
) {
    val colors = LocalKeyboardColors.current
    val view = LocalView.current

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
        // Top Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .background(colors.headerBackground)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Settings,
                    contentDescription = null,
                    tint = colors.headerIconColor,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.quick_settings),
                    color = colors.keyTextColor,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
            }

            // Return to ABC
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(colors.actionKeyBackground)
                    .clickable {
                        triggerHaptic()
                        onClose()
                    }
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(R.string.action_done),
                    color = colors.actionKeyTextColor,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Keyboard Height adjustment
            QuickSettingScaleRow(
                icon = Icons.Default.Height,
                title = stringResource(R.string.qs_height),
                currentValue = settings.heightMultiplier,
                presets = listOf(0.75f, 0.85f, 1.00f, 1.15f, 1.30f),
                hapticEnabled = hapticEnabled,
                onValueChanged = onHeightMultiplierChanged
            )

            // Key Font Size adjustment
            QuickSettingScaleRow(
                icon = Icons.Default.TextFields,
                title = stringResource(R.string.qs_font_size),
                currentValue = settings.fontScale,
                presets = listOf(0.85f, 1.00f, 1.15f, 1.30f, 1.40f),
                hapticEnabled = hapticEnabled,
                onValueChanged = onFontScaleChanged
            )

            // Emoji Display Size adjustment
            QuickSettingScaleRow(
                icon = Icons.Default.SentimentSatisfiedAlt,
                title = stringResource(R.string.qs_emoji_size),
                currentValue = settings.emojiScale,
                presets = listOf(0.85f, 1.00f, 1.15f, 1.30f, 1.40f),
                hapticEnabled = hapticEnabled,
                onValueChanged = onEmojiScaleChanged
            )

            // Glide (swipe) typing toggle
            QuickSettingToggleRow(
                icon = Icons.Default.Gesture,
                title = stringResource(R.string.qs_glide),
                description = stringResource(R.string.qs_glide_desc),
                checked = settings.swipeTypingEnabled,
                onCheckedChange = {
                    triggerHaptic()
                    onSwipeTypingToggled(it)
                }
            )

            // Autocorrect toggle: replace an unknown word with the closest
            // dictionary match on space; backspace restores what was typed.
            QuickSettingToggleRow(
                icon = Icons.Default.AutoFixHigh,
                title = stringResource(R.string.qs_autocorrect),
                description = stringResource(R.string.qs_autocorrect_desc),
                checked = settings.autoCorrect,
                onCheckedChange = {
                    triggerHaptic()
                    onAutoCorrectToggled(it)
                }
            )

            // Number Row Toggle
            QuickSettingToggleRow(
                icon = Icons.Default.Keyboard,
                title = stringResource(R.string.qs_number_row),
                description = stringResource(R.string.qs_number_row_desc),
                checked = settings.showNumberRow,
                onCheckedChange = {
                    triggerHaptic()
                    onNumberRowToggled(it)
                }
            )

            // Haptic Feedback Toggle
            QuickSettingToggleRow(
                icon = Icons.Default.Vibration,
                title = stringResource(R.string.qs_haptic),
                description = stringResource(R.string.qs_haptic_desc),
                checked = settings.hapticFeedback,
                onCheckedChange = {
                    triggerHaptic()
                    onHapticToggled(it)
                }
            )

            // Sound Toggle
            QuickSettingToggleRow(
                icon = Icons.AutoMirrored.Filled.VolumeUp,
                title = stringResource(R.string.qs_sounds),
                description = stringResource(R.string.qs_sounds_desc),
                checked = settings.soundFeedback,
                onCheckedChange = {
                    triggerHaptic()
                    onSoundToggled(it)
                }
            )

            // Auto-Caps Toggle
            QuickSettingToggleRow(
                icon = Icons.Default.TextFields,
                title = stringResource(R.string.qs_autocaps),
                description = stringResource(R.string.qs_autocaps_desc),
                checked = settings.autoCapitalization,
                onCheckedChange = {
                    triggerHaptic()
                    onAutoCapsToggled(it)
                }
            )

            // Open Full App Button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .sizeIn(minHeight = 48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.keyBackground)
                    .clickable {
                        triggerHaptic()
                        onOpenFullSettings()
                    }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        tint = colors.indicator,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = stringResource(R.string.qs_open_full),
                        color = colors.indicator,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickSettingScaleRow(
    icon: ImageVector,
    title: String,
    currentValue: Float,
    presets: List<Float>,
    hapticEnabled: Boolean,
    onValueChanged: (Float) -> Unit
) {
    val colors = LocalKeyboardColors.current
    val view = LocalView.current

    fun triggerHaptic() {
        if (hapticEnabled) {
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
    }

    val percent = (currentValue * 100).roundToInt()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(colors.keyBackground)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = colors.secondaryOnKey,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = title,
                    color = colors.keyTextColor,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            Text(
                text = stringResource(R.string.percent, percent),
                color = colors.indicator,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        // Preset Chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            presets.forEach { value ->
                val isSelected = abs(currentValue - value) < 0.035f
                val label = stringResource(R.string.percent, (value * 100).roundToInt())
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .sizeIn(minHeight = 48.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(
                            if (isSelected) colors.indicator else colors.accentKeyBackground
                        )
                        .selectable(
                            selected = isSelected,
                            role = Role.RadioButton,
                            onClick = {
                                triggerHaptic()
                                onValueChanged(value)
                            }
                        )
                        .padding(vertical = 5.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        // The indicator is guaranteed to contrast with the board,
                        // so board-coloured text reads on it.
                        color = if (isSelected) colors.background else colors.accentKeyTextColor,
                        fontSize = 11.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickSettingToggleRow(
    icon: ImageVector,
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val colors = LocalKeyboardColors.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .sizeIn(minHeight = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(colors.keyBackground)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.secondaryOnKey,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column {
                Text(
                    text = title,
                    color = colors.keyTextColor,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = description,
                    color = colors.secondaryOnKey,
                    fontSize = 11.sp
                )
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        val switchPalette = quickSettingsSwitchPalette(colors)
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = switchPalette.checkedThumb,
                checkedTrackColor = switchPalette.checkedTrack,
                uncheckedThumbColor = switchPalette.uncheckedThumb,
                uncheckedTrackColor = switchPalette.uncheckedTrack
            )
        )
    }
}

internal data class QuickSettingsSwitchPalette(
    val checkedThumb: Color,
    val checkedTrack: Color,
    val uncheckedThumb: Color,
    val uncheckedTrack: Color
)

internal fun quickSettingsSwitchPalette(colors: KeyboardColors): QuickSettingsSwitchPalette =
    QuickSettingsSwitchPalette(
        // Indicator contrasts >= 4.5:1 with both keyBackground and background,
        // keeping checked and unchecked tracks distinct in Dark Slate (U8).
        checkedThumb = colors.background,
        checkedTrack = colors.indicator,
        uncheckedThumb = colors.accentKeyTextColor,
        uncheckedTrack = colors.accentKeyBackground
    )
