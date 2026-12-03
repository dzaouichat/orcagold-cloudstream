package com.orcagold.provider.sweetfox

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import com.orcagold.core.OrcaBootstrap

@CloudstreamPlugin
class SweetfoxPlugin : Plugin() {
    override fun load(context: Context) {
        // ★ إقلاع نواة OrcaGold أولاً (سياق + قواعد + طبقة شبكة)
        OrcaBootstrap.boot(context)
        registerMainAPI(SweetfoxProvider())
    }
}
