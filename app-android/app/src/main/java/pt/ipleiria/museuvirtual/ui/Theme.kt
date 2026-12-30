package pt.ipleiria.museuvirtual.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val PrimaryGold       = Color(0xFF8B6834)
private val OnPrimary         = Color(0xFFFFFFFF)
private val PrimaryContainer  = Color(0xFFFFDDB4)
private val OnPrimaryContainer= Color(0xFF2B1700)

private val Secondary         = Color(0xFF6F5B40)
private val OnSecondary       = Color(0xFFFFFFFF)
private val SecondaryContainer= Color(0xFFFBDEBC)
private val OnSecondaryContainer = Color(0xFF271904)

private val Tertiary          = Color(0xFF4E6938)
private val OnTertiary        = Color(0xFFFFFFFF)
private val TertiaryContainer = Color(0xFFCFEFB1)
private val OnTertiaryContainer = Color(0xFF0D2000)

private val Error             = Color(0xFFBA1A1A)
private val OnError           = Color(0xFFFFFFFF)
private val ErrorContainer    = Color(0xFFFFDAD6)
private val OnErrorContainer  = Color(0xFF410002)

private val Background        = Color(0xFFFFF8F2)
private val OnBackground      = Color(0xFF1F1B16)
private val Surface           = Color(0xFFFFF8F2)
private val OnSurface         = Color(0xFF1F1B16)
private val SurfaceVariant    = Color(0xFFF0E0CB)
private val OnSurfaceVariant  = Color(0xFF4F4539)
private val Outline           = Color(0xFF817568)
private val OutlineVariant    = Color(0xFFD3C4B4)
private val InverseSurface    = Color(0xFF352F2A)
private val InverseOnSurface  = Color(0xFFFAEEE5)
private val InversePrimary    = Color(0xFFFFB951)

private val MuseuLightScheme = lightColorScheme(
    primary = PrimaryGold,
    onPrimary = OnPrimary,
    primaryContainer = PrimaryContainer,
    onPrimaryContainer = OnPrimaryContainer,
    secondary = Secondary,
    onSecondary = OnSecondary,
    secondaryContainer = SecondaryContainer,
    onSecondaryContainer = OnSecondaryContainer,
    tertiary = Tertiary,
    onTertiary = OnTertiary,
    tertiaryContainer = TertiaryContainer,
    onTertiaryContainer = OnTertiaryContainer,
    error = Error,
    onError = OnError,
    errorContainer = ErrorContainer,
    onErrorContainer = OnErrorContainer,
    background = Background,
    onBackground = OnBackground,
    surface = Surface,
    onSurface = OnSurface,
    surfaceVariant = SurfaceVariant,
    onSurfaceVariant = OnSurfaceVariant,
    outline = Outline,
    outlineVariant = OutlineVariant,
    inverseSurface = InverseSurface,
    inverseOnSurface = InverseOnSurface,
    inversePrimary = InversePrimary,
)

@Composable
fun MuseuTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MuseuLightScheme,
        content = content,
    )
}
