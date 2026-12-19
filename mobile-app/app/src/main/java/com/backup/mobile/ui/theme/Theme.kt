package com.backup.mobile.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/** Shared semantic colors for waiting, transferring, verified and failed states. */
@Immutable
data class BackupSemanticColors(
    val waiting: Color,
    val waitingContainer: Color,
    val onWaitingContainer: Color,
    val transferring: Color,
    val transferringContainer: Color,
    val onTransferringContainer: Color,
    val verified: Color,
    val verifiedContainer: Color,
    val onVerifiedContainer: Color,
    val failed: Color,
    val failedContainer: Color,
    val onFailedContainer: Color,
)

private val LightSemanticColors = BackupSemanticColors(
    waiting = Color(0xFF9A6700),
    waitingContainer = Color(0xFFFFF1D0),
    onWaitingContainer = Color(0xFF4D3200),
    transferring = Color(0xFF0284C7),
    transferringContainer = Color(0xFFE0F2FE),
    onTransferringContainer = Color(0xFF082F49),
    verified = Color(0xFF047857),
    verifiedContainer = Color(0xFFA7F3D0),
    onVerifiedContainer = Color(0xFF022C22),
    failed = Color(0xFFB3261E),
    failedContainer = Color(0xFFF9DEDC),
    onFailedContainer = Color(0xFF410E0B),
)

private val DarkSemanticColors = BackupSemanticColors(
    waiting = Color(0xFFF2C97D),
    waitingContainer = Color(0xFF4D3800),
    onWaitingContainer = Color(0xFFFFE7B3),
    transferring = Color(0xFF38BDF8),
    transferringContainer = Color(0xFF075985),
    onTransferringContainer = Color(0xFFE0F2FE),
    verified = Color(0xFF34D399),
    verifiedContainer = Color(0xFF065F46),
    onVerifiedContainer = Color(0xFFD1FAE5),
    failed = Color(0xFFF2B8B5),
    failedContainer = Color(0xFF8C1D18),
    onFailedContainer = Color(0xFFF9DEDC),
)

val LocalBackupColors = staticCompositionLocalOf { LightSemanticColors }

private val LightPalette = lightColorScheme(
    primary = Color(0xFF047857),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFA7F3D0),
    onPrimaryContainer = Color(0xFF022C22),
    secondary = Color(0xFF0F766E),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCCFBF1),
    onSecondaryContainer = Color(0xFF042F2E),
    tertiary = Color(0xFF15803D),
    surface = Color(0xFFF3FBF7),
    onSurface = Color(0xFF0B2219),
    surfaceVariant = Color(0xFFDCEFE5),
    onSurfaceVariant = Color(0xFF2D4D3F),
    background = Color(0xFFEAF9F0),
    onBackground = Color(0xFF0B2219),
    outline = Color(0xFF7FA895),
)

private val DarkPalette = darkColorScheme(
    primary = Color(0xFF34D399),
    onPrimary = Color(0xFF022C22),
    primaryContainer = Color(0xFF065F46),
    onPrimaryContainer = Color(0xFFD1FAE5),
    secondary = Color(0xFF2DD4BF),
    onSecondary = Color(0xFF042F2E),
    secondaryContainer = Color(0xFF115E59),
    onSecondaryContainer = Color(0xFFCCFBF1),
    tertiary = Color(0xFF4ADE80),
    surface = Color(0xFF0A1F18),
    onSurface = Color(0xFFE2F5EC),
    surfaceVariant = Color(0xFF133328),
    onSurfaceVariant = Color(0xFFA3C9B8),
    background = Color(0xFF061610),
    onBackground = Color(0xFFE2F5EC),
    outline = Color(0xFF396655),
)

@Composable
fun BackupTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkPalette
        else -> LightPalette
    }
    val semantic = if (darkTheme) DarkSemanticColors else LightSemanticColors

    CompositionLocalProvider(LocalBackupColors provides semantic) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content,
        )
    }
}
