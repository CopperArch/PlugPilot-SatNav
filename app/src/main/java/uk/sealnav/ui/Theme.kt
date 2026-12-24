package uk.sealnav.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import uk.sealnav.core.*
import uk.sealnav.data.*
import uk.sealnav.map.*
import uk.sealnav.nav.*

val Teal = Color(0xFF00A88F)

val Blue = Color(0xFF1A6DFF)

val Red = Color(0xFFE5484D)

val Amber = Color(0xFFF0A000)

val Guide = Color(0xFF0B5D54)

internal val Day =
    lightColorScheme(
        primary = Color(0xFF00796B),
        onPrimary = Color.White,
        secondary = Blue,
        background = Color(0xFFF2F4F7),
        surface = Color.White,
        onSurface = Color(0xFF16202C),
        surfaceVariant = Color(0xFFEDF1F5),
        onSurfaceVariant = Color(0xFF566273),
        outlineVariant = Color(0xFFDDE3EA),
        error = Color(0xFFC62F36),
        secondaryContainer = Color(0xFFD9E2EA),
        onSecondaryContainer = Color(0xFF16202C),
        primaryContainer = Color(0xFFD5F3EE),
        onPrimaryContainer = Color(0xFF004D43),
    )
private val Night =
    darkColorScheme(
        primary = Color(0xFF35D0B8),
        onPrimary = Color(0xFF00201B),
        secondary = Color(0xFF5AA2FF),
        background = Color(0xFF0E141C),
        surface = Color(0xFF18212D),
        onSurface = Color(0xFFE8EDF4),
        surfaceVariant = Color(0xFF243040),
        onSurfaceVariant = Color(0xFFA3B0C2),
        outlineVariant = Color(0xFF2E3B4D),
        error = Color(0xFFFF7B80),
        secondaryContainer = Color(0xFF33465C),
        onSecondaryContainer = Color(0xFFE8EDF4),
        primaryContainer = Color(0xFF0E4A42),
        onPrimaryContainer = Color(0xFFB9F5EA),
    )

@Composable
fun PlugPilotTheme(night: Boolean, content: @Composable () -> Unit) =
    MaterialTheme(if (night) Night else Day, content = content)
