package com.example.universalnovelreader.ui.bookshelf

import android.content.Context

/**
 * 本棚のタブ選択およびタブごとの並び順設定を SharedPreferences へ永続化するヘルパー。
 */
object BookshelfDisplayPrefs {
    private const val PREFS_NAME = "universal_novel_reader_bookshelf_display_prefs"
    private const val KEY_ACTIVE_TAB = "active_tab"
    private const val KEY_SORT_FIELD_PREFIX = "sort_field_"
    private const val KEY_SORT_DIR_PREFIX = "sort_dir_"

    fun load(context: Context): BookshelfDisplayConfig {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val tabName = prefs.getString(KEY_ACTIVE_TAB, BookshelfTab.ALL.name)
        val activeTab = BookshelfTab.entries.firstOrNull { it.name == tabName } ?: BookshelfTab.ALL

        val sortMap = mutableMapOf<BookshelfTab, TabSortOption>()
        for (tab in BookshelfTab.entries) {
            val defaultOpt = BookshelfDisplayConfig.defaultSortForTab(tab)
            val fieldName = prefs.getString("$KEY_SORT_FIELD_PREFIX${tab.name}", defaultOpt.field.name)
            val dirName = prefs.getString("$KEY_SORT_DIR_PREFIX${tab.name}", defaultOpt.direction.name)
            val field = BookshelfSortField.entries.firstOrNull { it.name == fieldName } ?: defaultOpt.field
            val dir = SortDirection.entries.firstOrNull { it.name == dirName } ?: defaultOpt.direction
            sortMap[tab] = TabSortOption(field = field, direction = dir)
        }

        return BookshelfDisplayConfig(
            activeTab = activeTab,
            sortByTab = sortMap
        )
    }

    fun save(context: Context, config: BookshelfDisplayConfig): BookshelfDisplayConfig {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit().putString(KEY_ACTIVE_TAB, config.activeTab.name)
        for (tab in BookshelfTab.entries) {
            val opt = config.sortFor(tab)
            editor.putString("$KEY_SORT_FIELD_PREFIX${tab.name}", opt.field.name)
            editor.putString("$KEY_SORT_DIR_PREFIX${tab.name}", opt.direction.name)
        }
        editor.apply()
        return config
    }
}
