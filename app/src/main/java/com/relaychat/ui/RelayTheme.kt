package com.relaychat.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val sendBlue = Color(0xFF405EA8)

private val light = lightColorScheme(
    primary = Color(0xFF136861),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD7EEE8),
    onPrimaryContainer = Color(0xFF103C36),
    secondary = sendBlue,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD9E8FF),
    onSecondaryContainer = Color(0xFF143763),
    tertiaryContainer = Color(0xFFE1F1E6),
    onTertiaryContainer = Color(0xFF244C39),
    background = Color(0xFFFAFBFA),
    onBackground = Color(0xFF182522),
    surface = Color(0xFFF0F4F2),
    onSurface = Color(0xFF182522),
    surfaceVariant = Color(0xFFE1E8E5),
    onSurfaceVariant = Color(0xFF485852),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFAFBFA),
    surfaceContainer = Color(0xFFF0F4F2),
    surfaceContainerHigh = Color(0xFFE7EEEB),
    surfaceContainerHighest = Color(0xFFE1E8E5),
    inverseSurface = Color(0xFF262629),
    inverseOnSurface = Color.White,
    inversePrimary = Color(0xFFE6EEEA),
    outline = Color(0xFF6E8078),
    outlineVariant = Color(0xFFCBD6D1),
    error = Color(0xFF9B292F),
    errorContainer = Color(0xFFFBE8E8),
    onErrorContainer = Color(0xFF68181D)
)

private val nearBlack = darkColorScheme(
    primary = Color(0xFF8FD9C8),
    onPrimary = Color(0xFF093831),
    primaryContainer = Color(0xFF1D433D),
    onPrimaryContainer = Color(0xFFCAF3E8),
    secondary = Color(0xFFA5C9FF),
    onSecondary = Color(0xFF112F51),
    secondaryContainer = Color(0xFF253E61),
    onSecondaryContainer = Color(0xFFD5E7FF),
    tertiaryContainer = Color(0xFF243B33),
    onTertiaryContainer = Color(0xFFBAE9CF),
    background = Color(0xFF101716),
    onBackground = Color(0xFFE6EEEA),
    surface = Color(0xFF1C2825),
    onSurface = Color(0xFFE6EEEA),
    surfaceVariant = Color(0xFF2B3935),
    onSurfaceVariant = Color(0xFFB9C9C2),
    surfaceContainerLowest = Color(0xFF101716),
    surfaceContainerLow = Color(0xFF15201D),
    surfaceContainer = Color(0xFF1C2825),
    surfaceContainerHigh = Color(0xFF23302D),
    surfaceContainerHighest = Color(0xFF2B3935),
    inverseSurface = Color(0xFFE6EEEA),
    inverseOnSurface = Color(0xFF141415),
    inversePrimary = Color(0xFF424449),
    outline = Color(0xFF82968D),
    outlineVariant = Color(0xFF394C44),
    error = Color(0xFFFFB9B9),
    onError = Color(0xFF5D0B12),
    errorContainer = Color(0xFF551F24),
    onErrorContainer = Color(0xFFFFDAD9)
)

internal const val DEFAULT_CHAT_TEXT_SIZE_SP = 15

private val pageTitle = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.SemiBold, lineHeight = 27.sp, letterSpacing = (-0.4).sp)
private val primaryText = TextStyle(fontSize = DEFAULT_CHAT_TEXT_SIZE_SP.sp, lineHeight = chatLineHeight(DEFAULT_CHAT_TEXT_SIZE_SP).sp)
private val actionText = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium, lineHeight = 20.sp)
private val supportingText = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)
private val metadataText = TextStyle(fontSize = 12.sp, lineHeight = 16.sp)

internal fun chatLineHeight(sizeSp: Int): Int = sizeSp + 6

internal fun chatContentStyle(sizeSp: Int, font: FontFamily): TextStyle =
    primaryText.copy(fontSize = sizeSp.sp, lineHeight = chatLineHeight(sizeSp).sp, fontFamily = font)

private val typography = Typography(
    headlineLarge = pageTitle,
    headlineMedium = pageTitle,
    headlineSmall = pageTitle,
    titleLarge = pageTitle,
    titleMedium = primaryText.copy(fontWeight = FontWeight.SemiBold),
    titleSmall = actionText,
    bodyLarge = primaryText,
    bodyMedium = primaryText,
    bodySmall = supportingText,
    labelLarge = actionText,
    labelMedium = actionText,
    labelSmall = metadataText
)

@Composable
fun RelayTheme(dark: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dark) nearBlack else light, typography = typography, content = content)
}

enum class GlyphShape(val commands: String) {
    MENU("M4 6H20 M4 12H20 M4 18H20"),
    PLUS("M12 5V19 M5 12H19"),
    DOWN("M6 9L12 15L18 9"),
    UP("M6 15L12 9L18 15"),
    JUMP_DOWN("M6 5L12 11L18 5 M6 12L12 18L18 12"),
    BACK("M19 12H5 M12 19L5 12L12 5"),
    RIGHT("M9 18L15 12L9 6"),
    CLOSE("M6 6L18 18 M18 6L6 18"),
    MORE("M5 12H5.05 M12 12H12.05 M19 12H19.05"),
    CHECK("M5 12L10 17L19 7"),
    CHAT("M20 11.5C20 16 16.3 19 12 19H9L4 21V17C2.8 15.6 2 13.7 2 11.5C2 7 6.1 4 11 4C16 4 20 7 20 11.5Z"),
    PIN("M16 3L21 8L18 9L14 13L13 17L7 11L11 10L15 6L16 3Z M10 14L4 20"),
    BOOKMARK("M6 4H18V21L12 17L6 21Z"),
    STAR("M12 3L14.8 8.7L21 9.6L16.5 14L17.6 20.2L12 17.3L6.4 20.2L7.5 14L3 9.6L9.2 8.7Z"),
    APPEARANCE("M12 3A9 9 0 1 0 12 21A9 9 0 0 0 12 3Z M12 3V21 M12 10L17 5 M12 16L20 8 M13 21L21 13"),
    DECK("M6 7H17A2 2 0 0 1 19 9V16A2 2 0 0 1 17 18H12L8 21V18H6A2 2 0 0 1 4 16V9A2 2 0 0 1 6 7Z M8 3H20A2 2 0 0 1 22 5V11 M8 12H15"),
    KEY("M15.5 14A5.5 5.5 0 1 0 10.2 7L3 14.3V21H7V18H10V15.5L12 13.5C13 13.9 14 14 15.5 14Z M17 8H17.1"),
    COPY("M8 8H20V20H8Z M16 8V4H4V16H8"),
    BRANCH("M6 6V18 M6 13H12C15 13 18 10 18 7 M6 6A2 2 0 1 0 6 2A2 2 0 0 0 6 6 M6 22A2 2 0 1 0 6 18A2 2 0 0 0 6 22 M18 7A2 2 0 1 0 18 3A2 2 0 0 0 18 7"),
    RETRY("M19 9A8 8 0 1 0 20 14 M19 4V9H14"),
    SEARCH("M15 15L21 21 M17 10A7 7 0 1 1 3 10A7 7 0 0 1 17 10"),
    BACKUP("M12 3V15 M7 10L12 15L17 10 M5 20H19"),
    ARCHIVE("M3 4H21V8H3Z M5 8V20H19V8 M10 12H14"),
    EXPORT("M12 15V3 M7 8L12 3L17 8 M4 13V21H20V13"),
    PROMPT("M5 3H19V21H5Z M8 8H16 M8 12H16 M8 16H13"),
    SETTINGS("M4 6H20 M4 12H20 M4 18H20 M8 4V8 M16 10V14 M10 16V20"),
    LOCK("M7 10V7A5 5 0 0 1 17 7V10 M5 10H19V21H5Z M12 14V17"),
    MICROPHONE("M12 3A3 3 0 0 1 15 6V11A3 3 0 0 1 9 11V6A3 3 0 0 1 12 3Z M5 11A7 7 0 0 0 19 11 M12 18V21 M9 21H15"),
    SPEECH("M4 9H8L13 5V19L8 15H4Z M16 9C18 11 18 13 16 15 M19 6C22 9 22 15 19 18"),
    STOP("M7 7H17V17H7Z"),
    ACTIVITY("M3 12H7L10 5L14 19L17 12H21"),
    CLOCK("M12 3A9 9 0 1 0 12 21A9 9 0 0 0 12 3Z M12 7V12L15 14"),
    IMAGE("M3 4H21V20H3Z M3 16L9 10L15 16M13 14L17 10L21 14 M16 7H16.1"),
    CALENDAR("M4 5H20V21H4Z M8 3V7 M16 3V7 M4 10H20 M8 14H10 M14 14H16"),
    LAYERS("M3 8L12 3L21 8L12 13Z M3 12L12 17L21 12 M3 16L12 21L21 16"),
    EDIT("M4 16L15.5 4.5L19.5 8.5L8 20L3 21Z M13 7L17 11"),
    DELETE("M3 6H21 M9 6V3H15V6 M6 6L7 21H17L18 6 M10 10V17 M14 10V17"),
    PLAY("M7 4L20 12L7 20Z"),
    SEND("M12 20V4 M5 11L12 4L19 11"),
    CAMERA("M3 7H7L9 4H15L17 7H21V20H3Z M16 13A4 4 0 1 0 8 13A4 4 0 0 0 16 13"),
    FOLDER("M3 6H9L11 8H21V20H3Z"),
    FILTER("M3 5H21L14 13V19L10 21V13Z"),
    EXTERNAL("M13 4H20V11 M20 4L10 14 M9 5H4V20H19V15")
}

@Composable
fun Glyph(shape: GlyphShape, tint: Color, size: Dp = 20.dp, description: String? = null, filled: Boolean = false) {
    val mirror = LocalLayoutDirection.current == LayoutDirection.Rtl && (shape == GlyphShape.BACK || shape == GlyphShape.RIGHT)
    val modifier = Modifier.size(size).then(if (mirror) Modifier.scale(-1f, 1f) else Modifier).then(
        if (description == null) Modifier else Modifier.semantics { contentDescription = description }
    )
    val path = remember(shape) { PathParser().parsePathString(shape.commands).toPath() }
    Canvas(modifier) {
        scale(this.size.width / 24f, this.size.height / 24f, Offset.Zero) {
            val width = if (shape == GlyphShape.MORE) 3f else 1.65f
            if (filled) drawPath(path, tint)
            else drawPath(path, tint, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}
