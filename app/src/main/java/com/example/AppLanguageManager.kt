package com.example

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.os.LocaleListCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * All 23 supported app languages (English, Hindi, Hinglish + 20 global & Indian languages).
 * Backed by compact res/values-* string resources (~50 KB total uncompressed across all locales).
 */
enum class AppLanguage(
    val bcp47Tag: String,
    val nativeName: String,
    val englishName: String,
    val shortCode: String,
    val isRtl: Boolean = false
) {
    ENGLISH("en", "English", "English", "EN"),
    HINDI("hi", "हिन्दी", "Hindi", "HI"),
    HINGLISH("hi-Latn", "Hinglish", "Hindi in English script", "HG"),
    SPANISH("es", "Español", "Spanish", "ES"),
    FRENCH("fr", "Français", "French", "FR"),
    GERMAN("de", "Deutsch", "German", "DE"),
    PORTUGUESE("pt", "Português", "Portuguese", "PT"),
    RUSSIAN("ru", "Русский", "Russian", "RU"),
    ARABIC("ar", "العربية", "Arabic", "AR", isRtl = true),
    JAPANESE("ja", "日本語", "Japanese", "JA"),
    KOREAN("ko", "한국어", "Korean", "KO"),
    CHINESE_SIMPLIFIED("zh-CN", "简体中文", "Chinese (Simplified)", "ZH"),
    ITALIAN("it", "Italiano", "Italian", "IT"),
    TURKISH("tr", "Türkçe", "Turkish", "TR"),
    INDONESIAN("id", "Bahasa Indonesia", "Indonesian", "ID"),
    VIETNAMESE("vi", "Tiếng Việt", "Vietnamese", "VI"),
    THAI("th", "ไทย", "Thai", "TH"),
    BENGALI("bn", "বাংলা", "Bengali", "BN"),
    TAMIL("ta", "தமிழ்", "Tamil", "TA"),
    TELUGU("te", "తెలుగు", "Telugu", "TE"),
    MARATHI("mr", "मराठी", "Marathi", "MR"),
    GUJARATI("gu", "ગુજરાતી", "Gujarati", "GU"),
    PUNJABI("pa", "ਪੰਜਾਬੀ", "Punjabi", "PA");

    companion object {
        fun fromTag(tag: String?): AppLanguage {
            val normalized = tag?.trim()?.lowercase() ?: return ENGLISH
            return entries.firstOrNull {
                it.bcp47Tag.lowercase() == normalized ||
                    it.shortCode.lowercase() == normalized
            } ?: when {
                normalized.startsWith("hi-latn") -> HINGLISH
                normalized.startsWith("hi") -> HINDI
                normalized.startsWith("zh") -> CHINESE_SIMPLIFIED
                normalized.startsWith("in") -> INDONESIAN
                else -> entries.firstOrNull {
                    normalized.startsWith(it.bcp47Tag.lowercase())
                } ?: ENGLISH
            }
        }
    }
}

/** Lightweight localized UI labels used inside Settings & Studio Hub Compose screens. */
data class AppUiLabels(
    val settingsTitle: String,
    val settingsSubtitle: String,
    val languageSection: String,
    val languageTitle: String,
    val languageChange: String,
    val shortcutsSection: String,
    val enableBoth: String,
    val hideBoth: String,
    val openTest: String,
    val privacySection: String,
    val infoSection: String,
    val faqTitle: String,
    val faqSubtitle: String,
    val storageTitle: String,
    val storageSubtitle: String,
    val activeLabel: String,
    val hiddenLabel: String,
    val alwaysActiveLabel: String
)

object AppLanguageManager {
    private const val PREFS_NAME = "tigerbeats_language_prefs"
    private const val KEY_SELECTED_TAG = "selected_language_tag"

    private val _currentLanguage = MutableStateFlow(AppLanguage.ENGLISH)
    val currentLanguage: StateFlow<AppLanguage> = _currentLanguage.asStateFlow()

    @Volatile
    private var loaded = false

    fun ensureLoaded(context: Context): AppLanguage {
        if (!loaded) {
            val saved = context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_SELECTED_TAG, null)
            val resolved = if (saved != null) {
                AppLanguage.fromTag(saved)
            } else {
                val appLocales = AppCompatDelegate.getApplicationLocales()
                if (!appLocales.isEmpty) AppLanguage.fromTag(appLocales[0]?.toLanguageTag())
                else AppLanguage.ENGLISH
            }
            _currentLanguage.value = resolved
            loaded = true
        }
        return _currentLanguage.value
    }

    fun applyLanguage(context: Context, language: AppLanguage) {
        val appCtx = context.applicationContext
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SELECTED_TAG, language.bcp47Tag)
            .apply()
        _currentLanguage.value = language
        loaded = true
        AppCompatDelegate.setApplicationLocales(
            LocaleListCompat.forLanguageTags(language.bcp47Tag)
        )
    }

    fun labelsFor(language: AppLanguage): AppUiLabels = when (language) {
        AppLanguage.HINDI -> AppUiLabels(
            settingsTitle = "ऐप सेटिंग्स",
            settingsSubtitle = "भाषा, होम स्क्रीन शॉर्टकट और प्राइवेसी — एक ही साफ़ जगह पर।",
            languageSection = "भाषा · 23 भाषाएँ",
            languageTitle = "ऐप की भाषा",
            languageChange = "बदलें",
            shortcutsSection = "होम स्क्रीन शॉर्टकट आइकन",
            enableBoth = "दोनों चालू करें",
            hideBoth = "दोनों छिपाएँ",
            openTest = "खोलें",
            privacySection = "प्राइवेसी और ऐड शील्ड",
            infoSection = "स्टोरेज और सहायता",
            faqTitle = "सहायता और FAQ",
            faqSubtitle = "डाउनलोड, आइकन या ऑडियो से जुड़ी किसी भी समस्या का तुरंत समाधान।",
            storageTitle = "भाषा पैक स्टोरेज",
            storageSubtitle = "सभी 23 भाषाएँ · केवल ~50 KB",
            activeLabel = "चालू",
            hiddenLabel = "बंद",
            alwaysActiveLabel = "हमेशा चालू"
        )
        AppLanguage.HINGLISH -> AppUiLabels(
            settingsTitle = "App Settings",
            settingsSubtitle = "Language, home screen shortcuts aur privacy — ekdum simple control.",
            languageSection = "LANGUAGE · 23 BHASHAEIN",
            languageTitle = "App ki Language",
            languageChange = "Badlo",
            shortcutsSection = "HOME SCREEN SHORTCUT ICONS",
            enableBoth = "Dono ON karo",
            hideBoth = "Dono Hide karo",
            openTest = "Kholo",
            privacySection = "PRIVACY & AD SHIELD",
            infoSection = "STORAGE & HELP",
            faqTitle = "Support & FAQ",
            faqSubtitle = "Browser, YouTube, downloads ya audio ki problem ka instant fix.",
            storageTitle = "Language Pack Size",
            storageSubtitle = "Saari 23 languages · sirf ~50 KB",
            activeLabel = "ON",
            hiddenLabel = "Hidden",
            alwaysActiveLabel = "Hamesha ON"
        )
        else -> AppUiLabels(
            settingsTitle = "App Settings",
            settingsSubtitle = "Language, home screen shortcuts, and privacy — clean and simple.",
            languageSection = "LANGUAGE · 23 LANGUAGES",
            languageTitle = "App Language",
            languageChange = "Change",
            shortcutsSection = "HOME SCREEN SHORTCUT ICONS",
            enableBoth = "Turn On Both",
            hideBoth = "Hide Both",
            openTest = "Open",
            privacySection = "PRIVACY & AD SHIELD",
            infoSection = "STORAGE & HELP",
            faqTitle = "Support & FAQ",
            faqSubtitle = "Instant fixes for Browser, YouTube, downloads, and audio.",
            storageTitle = "Language Pack Storage",
            storageSubtitle = "All 23 languages · only ~50 KB",
            activeLabel = "Active",
            hiddenLabel = "Hidden",
            alwaysActiveLabel = "Always Active"
        )
    }
}

@Composable
fun LanguagePickerDialog(
    selected: AppLanguage,
    onSelect: (AppLanguage) -> Unit,
    onDismiss: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    var search by remember { mutableStateOf("") }
    val filtered = remember(search) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) AppLanguage.entries
        else AppLanguage.entries.filter {
            it.nativeName.lowercase().contains(q) ||
                it.englishName.lowercase().contains(q) ||
                it.bcp47Tag.lowercase().contains(q)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = scheme.surface,
            border = BorderStroke(1.dp, scheme.primary.copy(alpha = 0.35f)),
            tonalElevation = 8.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 28.dp)
                .heightIn(max = 580.dp)
                .testTag("language_picker_dialog")
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Language,
                        contentDescription = null,
                        tint = scheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Choose Language",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Black),
                            color = scheme.onSurface
                        )
                        Text(
                            text = "23 languages · ~50 KB total storage",
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("language_picker_close")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close",
                            tint = scheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))

                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    singleLine = true,
                    placeholder = { Text("Search Hindi, Hinglish, English…", fontSize = 13.sp) },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("language_search_input")
                )

                Spacer(Modifier.height(12.dp))

                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                ) {
                    items(filtered, key = { it.bcp47Tag }) { lang ->
                        val isSelected = lang == selected
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (isSelected) {
                                scheme.primary.copy(alpha = 0.14f)
                            } else {
                                scheme.surfaceVariant.copy(alpha = 0.5f)
                            },
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) scheme.primary.copy(alpha = 0.65f)
                                else scheme.onSurface.copy(alpha = 0.08f)
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(lang) }
                                .testTag("lang_option_${lang.bcp47Tag}")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (isSelected) scheme.primary else scheme.surface
                                ) {
                                    Text(
                                        text = lang.shortCode,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = FontWeight.ExtraBold
                                        ),
                                        color = if (isSelected) scheme.onPrimary else scheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = lang.nativeName,
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontWeight = FontWeight.Bold
                                        ),
                                        color = scheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = if (lang.isRtl) "${lang.englishName} · RTL" else lang.englishName,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = scheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = "Selected",
                                        tint = scheme.primary,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
