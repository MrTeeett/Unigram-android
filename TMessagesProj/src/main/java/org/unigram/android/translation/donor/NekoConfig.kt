package org.unigram.android.translation.donor

import org.unigram.android.translation.donor.config.ConfigItem

object NekoConfig {
    @JvmField val googleCloudTranslateKey = ConfigItem("GoogleCloudTransKey", ConfigItem.configTypeString, "")
    @JvmField val showTranslate = ConfigItem("showTranslate", ConfigItem.configTypeBool, true)
    @JvmField val translateInputLang = ConfigItem("TransInputToLang", ConfigItem.configTypeString, "en")
    @JvmField val translateToLang = ConfigItem("TransToLang", ConfigItem.configTypeString, "")
    @JvmField val translationProvider = ConfigItem("translationProvider", ConfigItem.configTypeInt, 1)
    @JvmStatic fun getPreferences() = org.telegram.messenger.ApplicationLoader.applicationContext
        .getSharedPreferences("unigram_nagram_translation", android.content.Context.MODE_PRIVATE)
}
