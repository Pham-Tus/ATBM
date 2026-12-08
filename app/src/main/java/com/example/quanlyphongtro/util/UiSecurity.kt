package com.example.quanlyphongtro.util

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.view.WindowManager

object UiSecurity {
    /** [ATBM - YC 2] Chặn chụp/quay màn hình và ẩn nội dung ở màn hình đa nhiệm cho các màn có PII. */
    fun protectScreen(activity: Activity) {
        activity.window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
    }

    /** true với bản debug; bản release (R8, debuggable=false) trả về false. */
    fun isDebugBuild(activity: Activity): Boolean =
        (activity.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
}
