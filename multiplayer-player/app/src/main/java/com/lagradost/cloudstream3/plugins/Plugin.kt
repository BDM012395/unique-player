package com.lagradost.cloudstream3.plugins

import android.content.Context
import android.content.res.Resources

/**
 * Android-side CloudStream plugin base-class compatibility shim.
 *
 * CloudStream's BasePlugin API is supplied by the pinned library dependency.
 * This class preserves the app-side Plugin entry point used by resource-aware
 * extensions without importing or copying the CloudStream application UI.
 */
abstract class Plugin : BasePlugin() {
    open fun load(context: Context) {
        load()
    }

    var resources: Resources? = null
    var openSettings: ((context: Context) -> Unit)? = null
}
