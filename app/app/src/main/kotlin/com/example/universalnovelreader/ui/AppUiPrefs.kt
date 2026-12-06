package com.example.universalnovelreader.ui

import android.content.Context

data class AppUiSettings(
    val applyThemeToApp: Boolean = true,
    val alwaysShowReaderTopBar: Boolean = false,
    val alwaysShowReaderBottomBar: Boolean = false
)

/**
 * アプリ全体のテーマ適用・読書画面の上下バー常時表示などの UI 設定を永続化するヘルパー。
 */
object AppUiPrefs {
    private const val PREFS_NAME = "universal_novel_reader_ui_prefs"
    private const val KEY_APPLY_THEME_TO_APP = "apply_theme_to_app"
    private const val KEY_ALWAYS_SHOW_TOP_BAR = "always_show_reader_top_bar"
    private const val KEY_ALWAYS_SHOW_BOTTOM_BAR = "always_show_reader_bottom_bar"
    private const val KEY_APP_THEME = "app_theme_key"

    fun load(context: Context): AppUiSettings {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return AppUiSettings(
            applyThemeToApp = prefs.getBoolean(KEY_APPLY_THEME_TO_APP, true),
            alwaysShowReaderTopBar = prefs.getBoolean(KEY_ALWAYS_SHOW_TOP_BAR, false),
            alwaysShowReaderBottomBar = prefs.getBoolean(KEY_ALWAYS_SHOW_BOTTOM_BAR, false)
        )
    }

    fun save(context: Context, settings: AppUiSettings): AppUiSettings {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_APPLY_THEME_TO_APP, settings.applyThemeToApp)
            .putBoolean(KEY_ALWAYS_SHOW_TOP_BAR, settings.alwaysShowReaderTopBar)
            .putBoolean(KEY_ALWAYS_SHOW_BOTTOM_BAR, settings.alwaysShowReaderBottomBar)
            .apply()
        return settings
    }

    /**
     * 起動直後の白画面ちらつきを防ぐため、最後に選択されたテーマキーを同期読み出しできるようにキャッシュする。
     */
    fun loadAppThemeKey(context: Context): String? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_APP_THEME, null)
    }

    fun saveAppThemeKey(context: Context, themeKey: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_APP_THEME, themeKey).apply()
    }
}
