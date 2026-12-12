package ua.acclorite.book_story.encyclopedia

import android.content.Context
import android.net.Uri
import android.util.Log

/**
 * Sanctioned bridge to Bigme's exported E-Ink provider (content://com.xrz.SettingProvider).
 * - setting_globalrefresh: triggers hardware XrzEinkManager.forceGlobalRefresh(4)
 * - setting_einkcenter: opens Bigme's E-Ink Center overlay for the current app
 * No-ops safely on non-Bigme devices.
 */
object BigmeEinkController {
    private const val TAG = "BigmeEinkController"
    private val PROVIDER_URI: Uri = Uri.parse("content://com.xrz.SettingProvider")

    // Recommended per-app E-Ink Center profile for mostly-text reading on B7 Pro:
    // Refresh mode: Regal (180)
    // Dark enhancement / Contrast: 25
    // Color enhancement / Vividness: 0 (clean B&W)
    // Anti-flicker: Off, Auto-clean: On, Page-turn animation: Off
    const val DEFAULT_EPUB_FULL_REFRESH_PAGES = 8
    const val DEFAULT_PDF_FULL_REFRESH_PAGES = 5

    fun forceGlobalRefresh(context: Context): Boolean {
        return try {
            context.contentResolver.call(PROVIDER_URI, "setting_globalrefresh", null, null)
            true
        } catch (t: Throwable) {
            Log.d(TAG, "setting_globalrefresh unavailable: ${t.message}")
            false
        }
    }

    fun openEinkCenter(context: Context): Boolean {
        return try {
            context.contentResolver.call(PROVIDER_URI, "setting_einkcenter", null, null)
            true
        } catch (t: Throwable) {
            Log.d(TAG, "setting_einkcenter unavailable: ${t.message}")
            false
        }
    }
}
