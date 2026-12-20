package ru.igranative.client

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.roundToInt

internal data class CustomPalette(val accent: Int, val background: Int, val card: Int) {
    companion object {
        fun from(scheme: ColorScheme) = CustomPalette(scheme.primary.rgb(), scheme.surface.rgb(), scheme.surfaceContainer.rgb())
        fun decode(raw: String): CustomPalette? {
            val p = raw.split(",").map { it.toIntOrNull()?.takeIf { n -> n in 0..0xFFFFFF } ?: return null }
            return if (p.size == 3) CustomPalette(p[0], p[1], p[2]) else null
        }
    }
    fun encode() = "$accent,$background,$card"
}

internal data class AppearanceSettings(
    val dark: CustomPalette? = null,
    val light: CustomPalette? = null,
    val opacity: Int = 37,
    val blur: Int = 17
) {
    fun palette(isDark: Boolean) = if (isDark) dark else light
    fun withPalette(isDark: Boolean, palette: CustomPalette?) =
        if (isDark) copy(dark = palette) else copy(light = palette)
    fun encode() = "${dark?.encode().orEmpty()}|${light?.encode().orEmpty()}|$opacity|$blur"
    companion object {
        fun decode(raw: String?): AppearanceSettings {
            val p = raw?.split("|") ?: return AppearanceSettings()
            if (p.size != 4) return AppearanceSettings()
            return AppearanceSettings(CustomPalette.decode(p[0]), CustomPalette.decode(p[1]),
                p[2].toIntOrNull()?.coerceIn(25, 85) ?: 37, p[3].toIntOrNull()?.coerceIn(4, 32) ?: 17)
        }
    }
}

internal val LocalAppearance = compositionLocalOf { AppearanceSettings() }
internal val LocalDarkAppearance = compositionLocalOf { true }
internal val LocalDefaultColorScheme = compositionLocalOf { darkColorScheme() }

private fun Int.color() = Color(0xFF000000L or toLong())
private fun Color.rgb() = toArgb() and 0xFFFFFF
internal fun parseHexColor(raw: String): Int? =
    raw.trim().removePrefix("#").takeIf { it.matches(Regex("[0-9a-fA-F]{6}")) }?.toInt(16)
private fun hex(n: Int) = "#%06X".format(java.util.Locale.ROOT, n)
private fun contrast(a: Color, b: Color): Float {
    val x = a.luminance(); val y = b.luminance()
    return (maxOf(x, y) + .05f) / (minOf(x, y) + .05f)
}
private fun foreground(background: Color) =
    if (contrast(Color.White, background) >= contrast(Color.Black, background)) Color.White else Color.Black

/** Keep text legible when users select arbitrary RGB colors. */
private fun readable(color: Color, background: Color): Color {
    if (contrast(color, background) >= 4.5f) return color
    val target = foreground(background)
    for (i in 1..20) {
        val candidate = lerp(color, target, i / 20f)
        if (contrast(candidate, background) >= 4.5f) return candidate
    }
    return target
}

internal fun applyPalette(base: ColorScheme, palette: CustomPalette?): ColorScheme {
    palette ?: return base
    val bg = palette.background.color()
    val card = palette.card.color()
    val primary = readable(palette.accent.color(), bg)
    val bgText = foreground(bg)
    // Keep containers on the same side of the light/dark contrast boundary as the background.
    // Compose shares onSurface between background and cards; adjust overly divergent card colors.
    val safeCard = if (contrast(bgText, card) >= 4.5f) card else readable(card, bgText)
    val containerText = foreground(safeCard)
    val variant = lerp(safeCard, containerText, .12f)
    val muted = readable(lerp(bgText, bg, .20f), bg)
    val accentContainer = lerp(safeCard, primary, .22f)
    val secondary = readable(lerp(primary, bgText, .25f), bg)
    val error = readable(base.error, bg)
    return base.copy(
        primary = primary, onPrimary = foreground(primary),
        primaryContainer = accentContainer, onPrimaryContainer = foreground(accentContainer),
        inversePrimary = readable(primary, bgText),
        secondary = secondary, onSecondary = foreground(secondary),
        secondaryContainer = lerp(safeCard, primary, .15f),
        onSecondaryContainer = foreground(lerp(safeCard, primary, .15f)),
        tertiary = secondary, onTertiary = foreground(secondary),
        tertiaryContainer = accentContainer, onTertiaryContainer = foreground(accentContainer),
        background = bg, onBackground = bgText, surface = bg, onSurface = bgText,
        surfaceVariant = variant, onSurfaceVariant = readable(muted, safeCard),
        surfaceTint = primary, surfaceDim = bg, surfaceBright = safeCard,
        surfaceContainerLowest = bg, surfaceContainerLow = safeCard, surfaceContainer = safeCard,
        surfaceContainerHigh = safeCard, surfaceContainerHighest = safeCard,
        outline = readable(lerp(bgText, bg, .45f), bg),
        outlineVariant = lerp(bgText, bg, .7f),
        inverseSurface = bgText, inverseOnSurface = bg,
        error = error, onError = foreground(error)
    )
}

private enum class PaletteField(val title: String) { ACCENT("Акцент"), BACKGROUND("Фон"), CARD("Карточки") }
private fun CustomPalette.value(field: PaletteField) = when (field) {
    PaletteField.ACCENT -> accent; PaletteField.BACKGROUND -> background; PaletteField.CARD -> card
}
private fun CustomPalette.update(field: PaletteField, value: Int) = when (field) {
    PaletteField.ACCENT -> copy(accent = value)
    PaletteField.BACKGROUND -> copy(background = value)
    PaletteField.CARD -> copy(card = value)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppearanceEditor(settings: AppearanceSettings, isDark: Boolean, base: ColorScheme,
                              onSave: (AppearanceSettings) -> Unit, onDismiss: () -> Unit) {
    val defaultPalette = remember(base) { CustomPalette.from(base) }
    var draft by remember(settings, isDark) { mutableStateOf(settings.palette(isDark)) }
    var field by remember { mutableStateOf(PaletteField.ACCENT) }
    var opacity by remember(settings) { mutableIntStateOf(settings.opacity) }
    var blur by remember(settings) { mutableIntStateOf(settings.blur) }
    val palette = draft ?: defaultPalette
    var raw by remember { mutableStateOf(hex(palette.value(field))) }
    val selectedColor = palette.value(field)
    val valid = parseHexColor(raw) != null
    val preview = applyPalette(base, draft)
    val presets = listOf("Изумруд" to 0x69BE90, "Океан" to 0x62A9FF, "Сирень" to 0xA78BFA,
        "Коралл" to 0xF18D83, "Янтарь" to 0xF4B657, "Графит" to 0xA4ADB9)

    fun setColor(value: Int) {
        draft = palette.update(field, value)
        raw = hex(value)
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(16.dp).widthIn(max = 640.dp).fillMaxWidth().fillMaxHeight(.93f),
            shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Редактор оформления", style = MaterialTheme.typography.headlineSmall)
                        Text(if (isDark) "Тёмная тема" else "Светлая тема", style = MaterialTheme.typography.bodySmall)
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Закрыть") }
                }
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    MaterialTheme(colorScheme = preview) {
                        AppearancePreview(opacity, blur)
                    }
                    Text("Готовые акценты", style = MaterialTheme.typography.titleMedium)
                    presets.chunked(3).forEach { group ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            group.forEach { (name, value) ->
                                FilterChip(selected = palette.accent == value, onClick = {
                                    draft = palette.copy(accent = value); field = PaletteField.ACCENT; raw = hex(value)
                                }, label = { Text(name, maxLines = 1) },
                                    leadingIcon = { Box(Modifier.size(14.dp).clip(CircleShape).background(value.color())) },
                                    modifier = Modifier.weight(1f))
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PaletteField.entries.forEach { option ->
                            FilterChip(selected = field == option, onClick = { field = option; raw = hex(palette.value(option)) },
                                label = { Text(option.title, maxLines = 1) }, modifier = Modifier.weight(1f))
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(52.dp).clip(RoundedCornerShape(12.dp)).background(selectedColor.color())
                            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
                            .semantics { contentDescription = "Выбранный цвет ${hex(selectedColor)}" })
                        OutlinedTextField(raw, { input ->
                            if (input.length <= 7) {
                                raw = input
                                parseHexColor(input)?.let { draft = palette.update(field, it) }
                            }
                        }, Modifier.weight(1f), label = { Text("HEX") }, singleLine = true, isError = !valid)
                    }
                    listOf("R" to 16, "G" to 8, "B" to 0).forEach { (label, shift) ->
                        val channel = (selectedColor shr shift) and 255
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(label, Modifier.width(20.dp))
                            Slider(value = channel.toFloat(), onValueChange = { level ->
                                setColor((selectedColor and (255 shl shift).inv()) or (level.roundToInt() shl shift))
                            }, valueRange = 0f..255f, modifier = Modifier.weight(1f))
                            Text(channel.toString(), Modifier.width(32.dp))
                        }
                    }
                    HorizontalDivider()
                    Text("Нижняя панель", style = MaterialTheme.typography.titleMedium)
                    Text("Плотность стекла · $opacity%")
                    Slider(opacity.toFloat(), { opacity = it.roundToInt() }, valueRange = 25f..85f)
                    Text("Размытие")
                    Slider(blur.toFloat(), { blur = it.roundToInt() }, valueRange = 4f..32f)
                    TextButton(onClick = {
                        draft = null; field = PaletteField.ACCENT; raw = hex(defaultPalette.accent)
                        opacity = 37; blur = 17
                    }) { Text("Сбросить оформление") }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("Отмена") }
                    Button(onClick = { onSave(settings.withPalette(isDark, draft).copy(opacity = opacity, blur = blur)) },
                        enabled = valid, modifier = Modifier.weight(1f)) { Text("Применить") }
                }
            }
        }
    }
}

@Composable
private fun AppearancePreview(opacity: Int, blur: Int) {
    val c = MaterialTheme.colorScheme
    Surface(color = c.background, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Предпросмотр", color = c.onBackground, style = MaterialTheme.typography.titleMedium)
            Surface(color = c.primaryContainer, contentColor = c.onPrimaryContainer, shape = RoundedCornerShape(18.dp)) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Баланс", style = MaterialTheme.typography.labelMedium)
                        Text("1 250 ₽", style = MaterialTheme.typography.headlineSmall)
                    }
                    Surface(color = c.primary, contentColor = c.onPrimary, shape = CircleShape) {
                        Text("Пополнить", Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                    }
                }
            }
            Surface(color = c.surfaceContainerHighest, contentColor = c.onSurface, shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Wifi, null, tint = c.primary); Text("Интернет")
                }
            }
            Box(Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(24.dp))) {
                Row(Modifier.matchParentSize().blur(blur.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.weight(1f).fillMaxHeight().background(c.primaryContainer))
                    Box(Modifier.weight(1f).fillMaxHeight().background(c.primary.copy(alpha = .65f)))
                    Box(Modifier.weight(1f).fillMaxHeight().background(c.surfaceContainerHighest))
                }
                Row(Modifier.matchParentSize().background(c.surfaceContainerHigh.copy(alpha = opacity / 100f))
                    .border(1.dp, c.outline.copy(alpha = .4f), RoundedCornerShape(24.dp)).padding(8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Home, null, tint = c.primary); Icon(Icons.Rounded.Tv, null, tint = c.onSurface)
                    Icon(Icons.Rounded.Person, null, tint = c.onSurface)
                }
            }
        }
    }
}
