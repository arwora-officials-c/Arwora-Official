package com.arwora.feature.system.htmltoapk

import android.content.Context
import java.io.File

/**
 * Backward-compatible alias delegating APK signing to [ApkSignerHelper].
 */
object ApkSignerUtil {
    fun signApk(unsignedApk: File, signedApk: File, context: Context? = null): Boolean {
        return ApkSignerHelper.signApk(unsignedApk, signedApk, context)
    }
}
