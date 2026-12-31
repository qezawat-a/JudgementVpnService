package com.judgementray.app.vpn

import android.content.Context

/**
 * Used when libbox.aar is absent from app/libs. Excluded from compilation
 * by app/build.gradle.kts when the .aar is present (real factory lives in
 * SingBoxLibboxBridge.kt).
 */
fun createCoreBridge(context: Context): CoreBridge = SingBoxBridge()
