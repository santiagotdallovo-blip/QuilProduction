package com.santiovox.quilproduction.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.core.view.WindowCompat
import com.santiovox.quilproduction.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.graphics.BitmapFactory
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.AppEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** O violeta do anel do ícone: a única cor da marca. O resto da interface é neutro, para as capas e as prévias dos apps darem a cor. */
val QuilAccent = Color(0xFF8B7CFF)
val QuilBg = Color(0xFF13121A)

private val Dark = darkColorScheme(
    primary = Color(0xFFA99BFF), onPrimary = Color(0xFF1B1145), primaryContainer = Color(0xFF3A2F86), onPrimaryContainer = Color(0xFFE8E3FF), inversePrimary = Color(0xFF5540D6),
    secondary = Color(0xFFC3BFDA), onSecondary = Color(0xFF232131), secondaryContainer = Color(0xFF383551), onSecondaryContainer = Color(0xFFECE9FB),
    tertiary = Color(0xFFFFB86B), onTertiary = Color(0xFF3A2100), tertiaryContainer = Color(0xFF55370F), onTertiaryContainer = Color(0xFFFFE1BF),
    error = Color(0xFFFF9A91), onError = Color(0xFF3D0A07), errorContainer = Color(0xFF5B211E), onErrorContainer = Color(0xFFFFDAD6),
    background = QuilBg, onBackground = Color(0xFFEDEBF6), surface = QuilBg, onSurface = Color(0xFFEDEBF6), surfaceVariant = Color(0xFF262533), onSurfaceVariant = Color(0xFFB7B3CB),
    surfaceDim = Color(0xFF0E0D14), surfaceBright = Color(0xFF383648), surfaceContainerLowest = Color(0xFF0E0D14), surfaceContainerLow = Color(0xFF191822), surfaceContainer = Color(0xFF1E1D28),
    surfaceContainerHigh = Color(0xFF262533), surfaceContainerHighest = Color(0xFF302F40), inverseSurface = Color(0xFFEDEBF6), inverseOnSurface = Color(0xFF1E1D28),
    outline = Color(0xFF7A7694), outlineVariant = Color(0xFF383649), scrim = Color.Black,
)

/** Telas OLED: fundo apagado de verdade; os cartões continuam se separando do fundo. */
private val Black = Dark.copy(background = Color.Black, surface = Color.Black, surfaceContainerLowest = Color.Black, surfaceContainerLow = Color(0xFF0F0E14), surfaceContainer = Color(0xFF15141C), surfaceContainerHigh = Color(0xFF1E1D28), surfaceContainerHighest = Color(0xFF292836))

private val Light = lightColorScheme(
    primary = Color(0xFF5540D6), onPrimary = Color.White, primaryContainer = Color(0xFFDFD9FF), onPrimaryContainer = Color(0xFF1D0F6B), inversePrimary = Color(0xFFA99BFF),
    secondary = Color(0xFF5B5775), onSecondary = Color.White, secondaryContainer = Color(0xFFE3DFF4), onSecondaryContainer = Color(0xFF1F1B36),
    tertiary = Color(0xFF8A4B00), onTertiary = Color.White, tertiaryContainer = Color(0xFFFFDDB8), onTertiaryContainer = Color(0xFF2C1600),
    error = Color(0xFFB3261E), onError = Color.White, errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410E0B),
    background = Color(0xFFF4F3F8), onBackground = Color(0xFF1A1924), surface = Color(0xFFF4F3F8), onSurface = Color(0xFF1A1924), surfaceVariant = Color(0xFFE6E3EF), onSurfaceVariant = Color(0xFF555168),
    surfaceDim = Color(0xFFDAD8E3), surfaceBright = Color.White, surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFFBFAFD), surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFEEECF5), surfaceContainerHighest = Color(0xFFE7E4F0), inverseSurface = Color(0xFF302F40), inverseOnSurface = Color(0xFFF4F3F8),
    outline = Color(0xFF7A768F), outlineVariant = Color(0xFFD2CEDF), scrim = Color.Black,
)

/** Cores de estado, iguais em toda a interface. Nunca sozinhas: sempre com texto ou ícone. */
@Immutable
class StatusColors(val good: Color, val warn: Color, val bad: Color, val info: Color, val quiet: Color)
private val DarkStatus = StatusColors(Color(0xFF7FDDAE), Color(0xFFFFC766), Color(0xFFFF9A91), Color(0xFF8FC7FF), Color(0xFFB7B3CB))
private val LightStatus = StatusColors(Color(0xFF14663F), Color(0xFF7A4B00), Color(0xFFB3261E), Color(0xFF0B5394), Color(0xFF555168))
val LocalStatusColors = staticCompositionLocalOf { DarkStatus }

/** Aparência escolhida em Ajustes. */
enum class Look(val id: String, val label: String) {
    AUTO("auto", "Igual ao Android"), LIGHT("claro", "Clara"), DARK("escuro", "Escura"), BLACK("preto", "Preta (OLED)");

    companion object {
        private var state: MutableStateFlow<Look>? = null
        private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("quil-aparencia", Context.MODE_PRIVATE)
        fun flow(c: Context): StateFlow<Look> = synchronized(this) { state ?: MutableStateFlow(prefs(c).getString("tema", null).let { id -> entries.firstOrNull { it.id == id } ?: AUTO }).also { state = it } }
        fun set(c: Context, look: Look) { prefs(c).edit().putString("tema", look.id).apply(); (flow(c) as MutableStateFlow).value = look; var a: Context? = c; while (a is ContextWrapper && a !is Activity) a = a.baseContext; (a as? Activity)?.let(::splash) }

        /** A cor da primeira imagem de cada janela, que é o Android quem desenha (12+). */
        fun splash(a: Activity) { if (android.os.Build.VERSION.SDK_INT >= 31) a.splashScreen.setSplashScreenTheme(when (flow(a).value) { AUTO -> 0; LIGHT -> R.style.Abertura_Clara; DARK -> R.style.Abertura_Escura; BLACK -> R.style.Abertura_Preta }) }

        /** Claro agora? */
        fun light(c: Context) = when (flow(c).value) { LIGHT -> true; AUTO -> c.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK != android.content.res.Configuration.UI_MODE_NIGHT_YES; else -> false }
    }
}

@OptIn(ExperimentalTextApi::class)
private fun archivo(weight: Int, width: Float) = Font(R.font.archivo, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight), FontVariation.width(width)))
/** Títulos em Archivo larga: um letreiro. Rótulos na mesma família, em largura normal. O texto corrido usa a letra que a pessoa escolheu no Android. */
val Sign = FontFamily(archivo(680, 116f))
val Label = FontFamily(archivo(560, 100f), archivo(640, 100f))

private val Type = Typography(
    displayLarge = TextStyle(fontFamily = Sign, fontWeight = FontWeight(680), fontSize = 48.sp, lineHeight = 52.sp, letterSpacing = (-0.8).sp),
    displayMedium = TextStyle(fontFamily = Sign, fontWeight = FontWeight(680), fontSize = 40.sp, lineHeight = 44.sp, letterSpacing = (-0.6).sp),
    displaySmall = TextStyle(fontFamily = Sign, fontWeight = FontWeight(680), fontSize = 34.sp, lineHeight = 38.sp, letterSpacing = (-0.4).sp),
    headlineLarge = TextStyle(fontFamily = Sign, fontWeight = FontWeight(680), fontSize = 30.sp, lineHeight = 35.sp, letterSpacing = (-0.3).sp),
    headlineMedium = TextStyle(fontFamily = Sign, fontWeight = FontWeight(680), fontSize = 26.sp, lineHeight = 31.sp, letterSpacing = (-0.2).sp),
    headlineSmall = TextStyle(fontFamily = Sign, fontWeight = FontWeight(680), fontSize = 23.sp, lineHeight = 28.sp, letterSpacing = (-0.2).sp),
    titleLarge = TextStyle(fontFamily = Sign, fontWeight = FontWeight(680), fontSize = 20.sp, lineHeight = 26.sp, letterSpacing = (-0.1).sp),
    titleMedium = TextStyle(fontFamily = Label, fontWeight = FontWeight(640), fontSize = 17.sp, lineHeight = 23.sp),
    titleSmall = TextStyle(fontFamily = Label, fontWeight = FontWeight(640), fontSize = 15.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp), bodyMedium = TextStyle(fontSize = 14.5.sp, lineHeight = 21.sp), bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 18.5.sp),
    labelLarge = TextStyle(fontFamily = Label, fontWeight = FontWeight(640), fontSize = 14.5.sp, lineHeight = 19.sp),
    labelMedium = TextStyle(fontFamily = Label, fontWeight = FontWeight(560), fontSize = 13.sp, lineHeight = 17.sp),
    labelSmall = TextStyle(fontFamily = Label, fontWeight = FontWeight(560), fontSize = 12.sp, lineHeight = 16.sp),
)
private val Forms = Shapes(extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(18.dp), large = RoundedCornerShape(22.dp), extraLarge = RoundedCornerShape(28.dp))

/** [central]: segue o tema escolhido, sem mexer nas barras da janela. [over]: por cima de um app aberto (barra, avisos, Central): escuro sempre, porque quem manda na tela é o app. */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun QuilTheme(over: Boolean = false, central: Boolean = false, content: @Composable () -> Unit) {
    val look by Look.flow(LocalContext.current).collectAsState()
    val light = !over && (look == Look.LIGHT || look == Look.AUTO && !isSystemInDarkTheme())
    MaterialTheme(colorScheme = if (light) Light else if (look == Look.BLACK) Black else Dark, typography = Type, shapes = Forms) {
        val view = LocalView.current; val inside = LocalOutlined.current === view; val outer = LocalFocusRing.current; val ring = remember(inside) { if (inside) outer else FocusRing() }; val bars = MaterialTheme.colorScheme.background
        if (!over && !central) SideEffect {
            // até o Android 9 o sistema não põe fundo atrás dos botões de navegação: sem isto o conteúdo que rola passa por baixo deles e os dois ficam ilegíveis
            // ícones das barras do Android legíveis sobre a cor da tela
            generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()?.window?.let { w -> if (android.os.Build.VERSION.SDK_INT < 29) @Suppress("DEPRECATION") run { w.navigationBarColor = bars.copy(alpha = 0.92f).toArgb() }; WindowCompat.getInsetsController(w, view).run { isAppearanceLightStatusBars = light; isAppearanceLightNavigationBars = light } }
        }
        // quem mostra o foco é o contorno (focusOutline), que se vê do sofá; o realce cinza por cima de uma capa só a escurecia
        CompositionLocalProvider(LocalRippleConfiguration provides FocusRipple, LocalFocusRing provides ring, LocalOutlined provides view, androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides Peek, LocalStatusColors provides if (light) LightStatus else DarkStatus, LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            if (inside) content() else Box(Modifier.focusOutline(ring), propagateMinConstraints = true) { TypeOnConfirm(content) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
private val FocusRipple = RippleConfiguration(rippleAlpha = RippleAlpha(draggedAlpha = 0.16f, focusedAlpha = 0.10f, hoveredAlpha = 0.08f, pressedAlpha = 0.1f))

/** Ícone do app: o PNG do manifesto ou, na falta dele, uma letra sobre uma cor derivada do nome. */
@Composable
fun AppIcon(app: AppEntity, modifier: Modifier = Modifier, size: Dp = 56.dp) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(null, app.id, app.updatedAt, app.hasIcon) {
        value = if (!app.hasIcon) null else withContext(Dispatchers.IO) {
            BitmapFactory.decodeFile(context.container.repository.iconFile(app.id).path)?.asImageBitmap()
        }
    }
    val shape = RoundedCornerShape(size * 0.24f)
    val img = bitmap
    if (img != null) {
        Image(img, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier.size(size).clip(shape))
    } else {
        val hue = (app.name.hashCode().toLong() and 0x7fffffff) % 360
        Box(
            modifier.size(size).clip(shape).background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(Color.hsv(hue.toFloat(), 0.52f, 0.68f), Color.hsv((hue + 28f) % 360f, 0.62f, 0.46f)))),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                app.name.trim().firstOrNull()?.uppercase() ?: "?",
                color = Color.White, fontFamily = Sign, fontWeight = FontWeight(680), fontSize = (size.value * 0.42f).sp,
            )
        }
    }
}
