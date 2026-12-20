package bck.xahz.app.demo.xhzmsg

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate

/** 深浅色：跟随系统 / 强制浅色 / 强制深色，选择持久化。 */
object ThemePrefs {

    private const val PREFS = "xhzmsg_settings"
    private const val KEY_MODE = "night_mode"

    fun readMode(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_MODE, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)

    fun writeMode(context: Context, mode: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY_MODE, mode).apply()
        AppCompatDelegate.setDefaultNightMode(mode)
    }

    fun label(context: Context): String = when (readMode(context)) {
        AppCompatDelegate.MODE_NIGHT_NO -> "浅色"
        AppCompatDelegate.MODE_NIGHT_YES -> "深色"
        else -> "跟随系统"
    }
}
