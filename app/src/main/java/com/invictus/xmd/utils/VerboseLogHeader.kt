package com.invictus.xmd.utils

import android.os.Build
import com.invictus.xmd.BuildConfig

/** First line of a verbose log: what it was recorded on. */
fun verboseLogHeader(): String =
    "XMD ${BuildConfig.VERSION_NAME}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}"
