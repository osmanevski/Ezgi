package com.osmanevski.ezgi

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

/** Tema kipi. Sıra Ayarlar'daki sıradır. */
enum class ThemeMode(val label: String) {
    SISTEM("Sistem"),
    KOYU("Koyu"),
    ACIK("Açık"),
}

/**
 * Vurgu renkleri. Her biri iki tonlu: koyu zeminde açık ton, açık zeminde koyu ton;
 * yanında üstüne yazılacak (onPrimary) renk. Sıra Ayarlar'daki sıradır.
 */
enum class Accent(
    val label: String,
    val dark: Color, val onDark: Color,
    val light: Color, val onLight: Color,
) {
    AMBER("Kehribar", Color(0xFFF2B66D), Color(0xFF2A1A05), Color(0xFF9A6115), Color.White),
    KIRMIZI("Kırmızı", Color(0xFFF2766B), Color(0xFF3A0603), Color(0xFFA70000), Color.White),
    PEMBE("Pembe", Color(0xFFF2A0C4), Color(0xFF3E0A24), Color(0xFFB0336E), Color.White),
    MOR("Mor", Color(0xFFC3A6F2), Color(0xFF2A1250), Color(0xFF6A43B0), Color.White),
    MAVI("Mavi", Color(0xFF8DB8F2), Color(0xFF0A2240), Color(0xFF2459A8), Color.White),
    TURKUAZ("Turkuaz", Color(0xFF6FD3CB), Color(0xFF02312E), Color(0xFF00796F), Color.White),
    YESIL("Yeşil", Color(0xFF8FD19E), Color(0xFF08301A), Color(0xFF2E7D45), Color.White);

    fun tone(dark: Boolean) = if (dark) this.dark else light
}

/** Görünüm ayarları: "ayarlar" tercih dosyasında; Compose durumu olduğu için değişiklik anında uygulanır. */
object ThemePrefs {
    private const val KEY_MODE = "tema"
    private const val KEY_ACCENT = "vurgu"
    private var prefs: SharedPreferences? = null

    var mode by mutableStateOf(ThemeMode.KOYU)
        private set
    var accent by mutableStateOf(Accent.AMBER)
        private set

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("ayarlar", Context.MODE_PRIVATE).also { prefs = it }
        mode = runCatching { ThemeMode.valueOf(p.getString(KEY_MODE, null)!!) }.getOrDefault(ThemeMode.KOYU)
        accent = runCatching { Accent.valueOf(p.getString(KEY_ACCENT, null)!!) }.getOrDefault(Accent.AMBER)
    }

    fun selectMode(m: ThemeMode) { mode = m; prefs?.edit()?.putString(KEY_MODE, m.name)?.apply() }
    fun selectAccent(a: Accent) { accent = a; prefs?.edit()?.putString(KEY_ACCENT, a.name)?.apply() }

    /** Compose dışında (Activity açılışı) sistem gecesini bilmeden verilen karar. */
    fun isDark(systemDark: Boolean) = when (mode) {
        ThemeMode.SISTEM -> systemDark
        ThemeMode.KOYU -> true
        ThemeMode.ACIK -> false
    }
}

/** Seçili kip ve sistem ayarına göre koyu mu. */
@Composable
fun ezgiIsDark(): Boolean = ThemePrefs.isDark(isSystemInDarkTheme())

private val DarkBg = Color(0xFF121014)
private val LightBg = Color(0xFFFAF7F3)
private val LightInk = Color(0xFF1E1A1D)

private fun ezgiDark(a: Accent) = darkColorScheme(
    primary = a.dark,
    onPrimary = a.onDark,
    background = DarkBg,
    surface = DarkBg,
    surfaceContainer = Color(0xFF1C1920),
    surfaceContainerHigh = Color(0xFF25212A),
)

/** Açık tema: sıcak kırık beyaz zemin, koyu paletin aynası; kaplar vurgudan hafif renk alır. */
private fun ezgiLight(a: Accent) = lightColorScheme(
    primary = a.light,
    onPrimary = a.onLight,
    background = LightBg,
    onBackground = LightInk,
    surface = LightBg,
    onSurface = LightInk,
    surfaceVariant = Color(0xFFEDE6DF),
    onSurfaceVariant = Color(0xFF524A4F),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF6F2ED),
    surfaceContainer = Color(0xFFF1ECE6),
    surfaceContainerHigh = Color(0xFFEAE4DD),
    surfaceContainerHighest = Color(0xFFE4DDD5),
    outline = Color(0xFF857B80),
    outlineVariant = Color(0xFFD6CDC5),
    secondaryContainer = lerp(LightBg, a.light, 0.16f),
    onSecondaryContainer = LightInk,
    primaryContainer = lerp(LightBg, a.light, 0.22f),
    onPrimaryContainer = LightInk,
)

@Composable
fun EzgiTheme(content: @Composable () -> Unit) {
    val dark = ezgiIsDark()
    val accent = ThemePrefs.accent
    MaterialTheme(
        colorScheme = if (dark) ezgiDark(accent) else ezgiLight(accent),
        content = content,
    )
}
