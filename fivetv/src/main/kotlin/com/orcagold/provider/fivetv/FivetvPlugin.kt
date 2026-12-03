package com.orcagold.provider.fivetv

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import com.orcagold.core.OrcaBootstrap

@CloudstreamPlugin
class FivetvPlugin : Plugin() {
    override fun load(context: Context) {
        // ★ إقلاع نواة OrcaGold أولاً (سياق + قواعد + طبقة شبكة)
        OrcaBootstrap.boot(context)
        registerMainAPI(FivetvProvider())
    }
}
