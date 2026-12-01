package com.jarvis.auto.provider

object ProviderPolicy {
    private val switchableStatuses = setOf(429, 500, 502, 503, 504)

    fun eligibleModels(models: List<ProviderModel>, freeOnly: Boolean): List<ProviderModel> =
        if (freeOnly) models.filter(ProviderModel::free) else models

    fun shouldSwitchProvider(automaticFallback: Boolean, statusCode: Int?, networkFailure: Boolean): Boolean =
        automaticFallback && if (statusCode != null) statusCode in switchableStatuses else networkFailure
}
