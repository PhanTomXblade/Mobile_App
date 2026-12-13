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
    transferring = Color(0xFF0B57D0),
    transferringContainer = Color(0xFFD3E3FD),
    onTransferringContainer = Color(0xFF041E49),
    verified = Color(0xFF146C2E),
    verifiedContainer = Color(0xFFC4EED0),
    onVerifiedContainer = Color(0xFF072711),
    failed = Color(0xFFB3261E),
    failedContainer = Color(0xFFF9DEDC),
    onFailedContainer = Color(0xFF410E0B),
)

private val DarkSemanticColors = BackupSemanticColors(
    waiting = Color(0xFFF2C97D),
    waitingContainer = Color(0xFF4D3800),
    onWaitingContainer = Color(0xFFFFE7B3),
    transferring = Color(0xFFA8C7FA),
    transferringContainer = Color(0xFF0842A0),
    onTransferringContainer = Color(0xFFD3E3FD),
    verified = Color(0xFF6DD58C),
    verifiedContainer = Color(0xFF0F5223),
    onVerifiedContainer = Color(0xFFC4EED0),
    failed = Color(0xFFF2B8B5),
    failedContainer = Color(0xFF8C1D18),
    onFailedContainer = Color(0xFFF9DEDC),
)

val LocalBackupColors = staticCompositionLocalOf { LightSemanticColors }

private val LightPalette = lightColorScheme(
    primary = Color(0xFF0B57D0),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD3E3FD),
    onPrimaryContainer = Color(0xFF041E49),
    secondary = Color(0xFF00639B),
    secondaryContainer = Color(0xFFC2E7FF),
    surface = Color(0xFFFDFCFB),
    surfaceVariant = Color(0xFFEEF1F6),
    background = Color(0xFFF8F9FA),
)

private val DarkPalette = darkColorScheme(
    primary = Color(0xFFA8C7FA),
    onPrimary = Color(0xFF062E6F),
    primaryContainer = Color(0xFF0842A0),
    onPrimaryContainer = Color(0xFFD3E3FD),
    secondary = Color(0xFF7FCFFF),
    secondaryContainer = Color(0xFF004A77),
    surface = Color(0xFF111318),
    surfaceVariant = Color(0xFF1E222A),
    background = Color(0xFF0E1014),
)

@Composable
fun BackupTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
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
