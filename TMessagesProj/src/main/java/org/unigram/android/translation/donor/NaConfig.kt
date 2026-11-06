package org.unigram.android.translation.donor

import org.unigram.android.translation.donor.config.ConfigItem

object NaConfig {
    val articleTranslationProvider = ConfigItem("ArticleTranslationProvider", ConfigItem.configTypeInt, 1)
    val deepLTranslateKey = ConfigItem("DeepLTranslateKey", ConfigItem.configTypeString, "")
    val enableSeparateArticleTranslator = ConfigItem("EnableSeparateArticleTranslator", ConfigItem.configTypeBool, false)
    val googleTranslateExp = ConfigItem("GoogleTranslateExp", ConfigItem.configTypeBool, true)
    val keepTranslatorPreferences = ConfigItem("KeepTranslatorPreferences", ConfigItem.configTypeBool, false)
    val llmApiKey = ConfigItem("LlmApiKey", ConfigItem.configTypeString, "")
    val llmApiUrl = ConfigItem("LlmApiUrl", ConfigItem.configTypeString, "")
    val llmContextSize = ConfigItem("LlmContextSize", ConfigItem.configTypeInt, 2)
    val llmModelName = ConfigItem("LlmModelName", ConfigItem.configTypeString, "")
    val llmProviderCerebrasKey = ConfigItem("LlmProviderCerebrasKey", ConfigItem.configTypeString, "")
    val llmProviderCerebrasModel = ConfigItem("LlmProviderCerebrasModel", ConfigItem.configTypeString, "")
    val llmProviderDeepSeekKey = ConfigItem("LlmProviderDeepSeekKey", ConfigItem.configTypeString, "")
    val llmProviderDeepSeekModel = ConfigItem("LlmProviderDeepSeekModel", ConfigItem.configTypeString, "")
    val llmProviderGeminiKey = ConfigItem("LlmProviderGeminiKey", ConfigItem.configTypeString, "")
    val llmProviderGeminiModel = ConfigItem("LlmProviderGeminiModel", ConfigItem.configTypeString, "")
    val llmProviderGroqKey = ConfigItem("LlmProviderGroqKey", ConfigItem.configTypeString, "")
    val llmProviderGroqModel = ConfigItem("LlmProviderGroqModel", ConfigItem.configTypeString, "")
    val llmProviderOllamaCloudKey = ConfigItem("LlmProviderOllamaCloudKey", ConfigItem.configTypeString, "")
    val llmProviderOllamaCloudModel = ConfigItem("LlmProviderOllamaCloudModel", ConfigItem.configTypeString, "")
    val llmProviderOpenAIKey = ConfigItem("LlmProviderOpenAIKey", ConfigItem.configTypeString, "")
    val llmProviderOpenAIModel = ConfigItem("LlmProviderOpenAIModel", ConfigItem.configTypeString, "")
    val llmProviderOpenRouterKey = ConfigItem("LlmProviderOpenRouterKey", ConfigItem.configTypeString, "")
    val llmProviderOpenRouterModel = ConfigItem("LlmProviderOpenRouterModel", ConfigItem.configTypeString, "")
    val llmProviderPreset = ConfigItem("LlmProviderPreset", ConfigItem.configTypeInt, 0)
    val llmProviderVercelAIGatewayKey = ConfigItem("LlmProviderVercelAIGatewayKey", ConfigItem.configTypeString, "")
    val llmProviderVercelAIGatewayModel = ConfigItem("LlmProviderVercelAIGatewayModel", ConfigItem.configTypeString, "")
    val llmProviderXAIKey = ConfigItem("LlmProviderXAIKey", ConfigItem.configTypeString, "")
    val llmProviderXAIModel = ConfigItem("LlmProviderXAIModel", ConfigItem.configTypeString, "")
    val llmSystemPrompt = ConfigItem("LlmSystemPrompt", ConfigItem.configTypeString, "")
    val llmTemperature = ConfigItem("LlmTemperature", ConfigItem.configTypeFloat, 0.7f)
    val llmUseContext = ConfigItem("LlmUseContext", ConfigItem.configTypeBool, false)
    val llmUseContextInAutoTranslate = ConfigItem("LlmUseContextInAutoTranslate", ConfigItem.configTypeBool, false)
    val llmUserPrompt = ConfigItem("LlmUserPrompt", ConfigItem.configTypeString, "")
    val preferredTranslateTargetLang = ConfigItem("PreferredTranslateTargetLang", ConfigItem.configTypeString, "")
    val telegramUIAutoTranslate = ConfigItem("TelegramUIAutoTranslate", ConfigItem.configTypeBool, true)
    val translatorKeepMarkdown = ConfigItem("TranslatorKeepMarkdown", ConfigItem.configTypeBool, true)
    val translatorMode = ConfigItem("TranslatorMode", ConfigItem.configTypeInt, 0)
    val preferredTranslateTargetLangList: List<String>
        get() = preferredTranslateTargetLang.String().split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }
    fun updatePreferredTranslateTargetLangList() = Unit
}
