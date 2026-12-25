package com.sahruday.dhruv.ui.theme

import android.content.Context
import android.provider.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

private val Scheme = darkColorScheme(
    primary = DhruvColors.Gold,
    onPrimary = DhruvColors.OnGold,
    primaryContainer = DhruvColors.SurfaceRaised,
    onPrimaryContainer = DhruvColors.TextPrimary,
    secondary = DhruvColors.Blue,
    onSecondary = DhruvColors.Background,
    tertiary = DhruvColors.Green,
    background = DhruvColors.Background,
    onBackground = DhruvColors.TextPrimary,
    surface = DhruvColors.Background,
    onSurface = DhruvColors.TextPrimary,
    surfaceVariant = DhruvColors.Surface,
    onSurfaceVariant = DhruvColors.TextSecondary,
    surfaceContainerLowest = DhruvColors.BackgroundDeep,
    surfaceContainerLow = DhruvColors.Surface,
    surfaceContainer = DhruvColors.Surface,
    surfaceContainerHigh = DhruvColors.SurfaceRaised,
    surfaceContainerHighest = DhruvColors.SurfaceRaised,
    outline = DhruvColors.TextSoft.copy(alpha = 0.30f),
    outlineVariant = DhruvColors.Divider,
    error = DhruvColors.Red,
    onError = DhruvColors.OnGold,
    errorContainer = DhruvColors.Red.copy(alpha = 0.14f),
    onErrorContainer = DhruvColors.TextPrimary,
)

/** Dhruv is always dark: a night sky with a gold pole star. */
@Composable
fun DhruvTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, typography = DhruvTypography, content = content)
}

/** True when the system "Remove animations" setting is on (animator duration scale 0). */
fun reducedMotion(context: Context): Boolean =
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember { reducedMotion(context) }
}
