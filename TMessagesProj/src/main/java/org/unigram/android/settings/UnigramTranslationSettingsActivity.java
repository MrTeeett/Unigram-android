package org.unigram.android.settings;

import static android.view.View.OVER_SCROLL_NEVER;
import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getPluralString;
import static org.telegram.messenger.LocaleController.getString;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.text.Editable;
import android.text.SpannableString;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.ClickableSpan;
import android.text.style.DynamicDrawableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.ImageSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.inputmethod.EditorInfo;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BotWebViewVibrationEffect;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.TextInfoPrivacyCell;
import org.telegram.ui.Components.AnimatedEmojiDrawable;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.Premium.PremiumGradient;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.SeekBarView;
import org.telegram.ui.Components.TranslateAlert2;
import org.telegram.ui.RestrictedLanguagesSelectActivity;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import kotlin.Unit;
import org.unigram.android.translation.donor.NekoConfig;
import org.unigram.android.translation.donor.config.ConfigItem;
import org.unigram.android.translation.donor.llm.LlmConfig;
import org.unigram.android.translation.donor.llm.net.OpenAICompatClient;
import org.unigram.android.translation.donor.llm.preset.PresetRegistry;
import org.unigram.android.translation.donor.llm.ui.EditTextFactory;
import org.unigram.android.translation.donor.llm.utils.ModelUtil;
import org.unigram.android.translation.donor.llm.utils.UrlNormalizer;
import org.unigram.android.translation.donor.translate.Translator;
import org.unigram.android.translation.donor.translate.TranslatorKt;
import org.unigram.android.translation.donor.ui.PopupBuilder;
import org.unigram.android.translation.donor.NaConfig;

import org.unigram.android.translation.UnigramTranslationBridge;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;


/** Translation settings ported from NagramX, hosted in the current upstream list. */
public final class UnigramTranslationSettingsActivity extends UnigramSettingsFragment {
    private final int initialTranslationProvider = NekoConfig.translationProvider.Int();
    private final HashMap<Integer, Runnable> actions = new HashMap<>();
    private static final NaConfig OPTIONS = NaConfig.INSTANCE;

    @Override
    protected CharSequence getTitle() { return getString(R.string.TranslatorSettings); }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        actions.clear();
        items.add(UItem.asHeader(getString(R.string.TranslatorOptions)));
        toggle(items, NekoConfig.showTranslate, getString(R.string.ShowTranslateButton), null);
        toggle(items, OPTIONS.getTelegramUIAutoTranslate(), getString(R.string.TelegramUIAutoTranslate), null);
        toggle(items, OPTIONS.getTranslatorKeepMarkdown(), getString(R.string.TranslatorKeepMarkdown), null);
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.Translate)));
        providerRow(items, NekoConfig.translationProvider, R.string.TranslationProvider);
        choice(items, OPTIONS.getTranslatorMode(), new String[] {
                getString(R.string.TranslatorWithOriginalTextOff),
                getString(R.string.TranslatorWithOriginalTextManualOnly),
                getString(R.string.TranslatorWithOriginalTextOn) });
        int languageId = nextId();
        items.add(UnigramGeneralSettingsCell.Factory.button(languageId, getString(R.string.TranslateTo),
                TranslatorKt.getCode2Locale(NekoConfig.translateToLang.String()).getDisplayName()));
        actions.put(languageId, () -> {});
        int restrictedId = nextId();
        items.add(UnigramGeneralSettingsCell.Factory.button(restrictedId, getString(R.string.DoNotTranslate), getRestrictedLanguages()));
        actions.put(restrictedId, () -> presentFragment(new RestrictedLanguagesSelectActivity()));
        input(items, OPTIONS.getPreferredTranslateTargetLang(), R.string.PreferredTranslateTargetLangName,
                R.string.PreferredTranslateTargetLangExample, R.string.PreferredTranslateTargetLangExample);
        if (NekoConfig.translationProvider.Int() == Translator.providerGoogle && !OPTIONS.getGoogleTranslateExp().Bool()) {
            input(items, NekoConfig.googleCloudTranslateKey, R.string.GoogleCloudTransKey,
                    R.string.GoogleCloudTransKeyNotice, R.string.LlmApiKey);
        }
        if (NekoConfig.translationProvider.Int() == Translator.providerDeepL) {
            input(items, OPTIONS.getDeepLTranslateKey(), R.string.DeepLTranslateKey,
                    R.string.DeepLTranslateKeyNotice, R.string.LlmApiKey);
        }
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.AITranslatorSettings)));
        choice(items, OPTIONS.getLlmProviderPreset(), new String[] {
                getString(R.string.LlmProviderCustom), "OpenAI", "Google AI Studio", "Groq",
                "DeepSeek", "xAI", "Cerebras", "Ollama", "OpenRouter", "Vercel AI Gateway" });
        int modelId = nextId();
        items.add(UnigramGeneralSettingsCell.Factory.button(modelId, getString(R.string.LlmModelName),
                LlmConfig.getEffectiveModelName(OPTIONS.getLlmProviderPreset().Int())));
        actions.put(modelId, this::showLlmModelDialog);
        input(items, LlmConfig.getApiKeyConfigItem(OPTIONS.getLlmProviderPreset().Int()),
                R.string.LlmApiKey, R.string.LlmApiKeyNotice, R.string.LlmApiKey);
        if (OPTIONS.getLlmProviderPreset().Int() == PresetRegistry.CUSTOM) {
            input(items, OPTIONS.getLlmApiUrl(), R.string.LlmApiUrl, R.string.LlmApiUrlNotice, R.string.LlmApiUrlHint);
        }
        input(items, OPTIONS.getLlmSystemPrompt(), R.string.LlmSystemPrompt,
                R.string.LlmSystemPromptNotice, R.string.LlmSystemPromptHint);
        input(items, OPTIONS.getLlmUserPrompt(), R.string.LlmUserPrompt,
                R.string.LlmUserPromptNotice, R.string.LlmUserPromptHint);
        toggle(items, OPTIONS.getLlmUseContext(), getString(R.string.LlmUseContext), getString(R.string.LlmUseContextNotice));
        if (OPTIONS.getLlmUseContext().Bool()) {
            toggle(items, OPTIONS.getLlmUseContextInAutoTranslate(), getString(R.string.LlmUseContextInAutoTranslate),
                    getString(R.string.LlmUseContextInAutoTranslateNotice));
            choice(items, OPTIONS.getLlmContextSize(), new String[] {"1", "3", "5", "7", "10"});
        }
        if (isSearchIndexing()) {
            items.add(UnigramGeneralSettingsCell.Factory.button(nextId(), getString(R.string.LlmTemperature)));
        } else if (ModelUtil.supportsTemperature(
                LlmConfig.getEffectiveModelName(OPTIONS.getLlmProviderPreset().Int()))) {
            items.add(UItem.asHeader(getString(R.string.LlmTemperature)));
            items.add(UItem.asCustom(new TemperatureSeekBar(getContext()), 54));
        }
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.InstantViewTranslation)));
        toggle(items, OPTIONS.getEnableSeparateArticleTranslator(), getString(R.string.EnableSeparateArticleTranslator), null);
        if (OPTIONS.getEnableSeparateArticleTranslator().Bool()) {
            providerRow(items, OPTIONS.getArticleTranslationProvider(), R.string.ArticleTranslationProvider);
        }
        items.add(UItem.asShadow(null));
        items.add(UItem.asHeader(getString(R.string.Experimental)));
        toggle(items, OPTIONS.getGoogleTranslateExp(), getString(R.string.GoogleTranslateExp), null);
        toggle(items, OPTIONS.getKeepTranslatorPreferences(), getString(R.string.KeepTranslatorPreferences),
                getString(R.string.KeepTranslatorPreferencesNotice));
        items.add(UItem.asShadow(null));
    }

    private int nextId() { return actions.size() + 1; }

    private void toggle(ArrayList<UItem> items, ConfigItem setting, String title, String subtitle) {
        int id = nextId();
        items.add(UnigramGeneralSettingsCell.Factory.check(id, title, subtitle).setChecked(setting.Bool()));
        actions.put(id, () -> {
            if (setting == OPTIONS.getTelegramUIAutoTranslate() && !setting.Bool()
                    && NekoConfig.translationProvider.Int() == Translator.providerTelegram
                    && !UserConfig.getInstance(currentAccount).isPremium()) {
                BulletinFactory.of(this).createSimpleBulletin(R.raw.info,
                        getString(R.string.LoginEmailResetPremiumRequiredTitle)).show();
                return;
            }
            setting.toggleConfigBool();
            if (setting == NekoConfig.showTranslate) {
                getMessagesController().getTranslateController().setContextTranslateEnabled(setting.Bool());
            }
            refreshRows();
        });
    }

    private void choice(ArrayList<UItem> items, ConfigItem setting, String[] choices) {
        int id = nextId();
        String title = getString(setting.getKey());
        items.add(UnigramGeneralSettingsCell.Factory.button(id, title, choices[Math.max(0, Math.min(choices.length - 1, setting.Int()))]));
        actions.put(id, () -> showDialog(new UnigramSettingsChoiceDialog.Builder(getParentActivity(), getResourceProvider())
                .setTitle(title).setItems(choices, (dialog, which) -> {
                    setting.setConfigInt(which);
                            refreshRows();
                }).setNegativeButton(getString(R.string.Cancel), null).create()));
    }

    private void providerRow(ArrayList<UItem> items, ConfigItem setting, int title) {
        int id = nextId();
        UItem row = UnigramGeneralSettingsCell.Factory.button(id, getString(title), getProviderName(setting.Int()));
        row.object = setting;
        items.add(row);
        actions.put(id, () -> {});
    }

    private void input(ArrayList<UItem> items, ConfigItem setting, int title, int notice, int hint) {
        int id = nextId();
        String value = isSearchIndexing() ? "" : setting.String();
        String label = value.isEmpty() ? getString(R.string.None) : setting.isSecret() ? "••••••••" : value;
        UItem row = UnigramGeneralSettingsCell.Factory.button(id, getString(title), label);
        if (isSearchIndexing()) row.subtext = getString(notice);
        items.add(row);
        actions.put(id, () -> showConfigDialog(id, setting, getString(notice), getString(hint)));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.object instanceof ConfigItem setting) {
            showProviderSelectionPopup(view, setting, () -> {
                    refreshRows();
            });
        } else if (getString(R.string.TranslateTo).contentEquals(item.text)) {
            Translator.showTargetLangSelect(view, false, locale -> {
                NekoConfig.translateToLang.setConfigString(TranslatorKt.getLocale2code(locale));
                TranslateAlert2.setToLanguage(TranslatorKt.getLocale2code(locale));
                    refreshRows();
                return Unit.INSTANCE;
            });
        } else {
            Runnable action = actions.get(item.id);
            if (action != null) action.run();
        }
    }

    private void refreshRows() {
        if (listView != null && listView.adapter != null) listView.adapter.update(true);
    }

    private void checkTemperatureRows() { refreshRows(); }

    @Override
    public void onResume() { super.onResume(); refreshRows(); }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) { return false; }
    private CharSequence getEnhancedSubtitleWithLink(ConfigItem bind, CharSequence originalSubtitle) {
        String providerUrl = getProviderKeyUrl(bind);
        if (providerUrl != null) {
            return AndroidUtilities.replaceSingleTag(
                    originalSubtitle + "\n**" + getString(R.string.HowToObtain) + "**",
                    -1,
                    AndroidUtilities.REPLACING_TAG_TYPE_LINKBOLD,
                    () -> Browser.openUrl(getParentActivity(), providerUrl),
                    getResourceProvider()
            );
        }
        return originalSubtitle;
    }

    private String getProviderKeyUrl(ConfigItem bind) {
        if (bind == NaConfig.INSTANCE.getLlmProviderOpenAIKey()) {
            return "https://platform.openai.com/api-keys";
        } else if (bind == NaConfig.INSTANCE.getLlmProviderGeminiKey()) {
            return "https://aistudio.google.com/app/apikey";
        } else if (bind == NaConfig.INSTANCE.getLlmProviderGroqKey()) {
            return "https://console.groq.com/keys";
        } else if (bind == NaConfig.INSTANCE.getLlmProviderDeepSeekKey()) {
            return "https://platform.deepseek.com/api_keys";
        } else if (bind == NaConfig.INSTANCE.getLlmProviderXAIKey()) {
            return "https://console.x.ai";
        } else if (bind == NaConfig.INSTANCE.getLlmProviderCerebrasKey()) {
            return "https://cloud.cerebras.ai";
        } else if (bind == NaConfig.INSTANCE.getLlmProviderOllamaCloudKey()) {
            return "https://ollama.com/settings/keys";
        } else if (bind == NaConfig.INSTANCE.getLlmProviderOpenRouterKey()) {
            return "https://openrouter.ai/keys";
        } else if (bind == NaConfig.INSTANCE.getLlmProviderVercelAIGatewayKey()) {
            return "https://vercel.com/ai-gateway";
        } else if (bind == NekoConfig.googleCloudTranslateKey) {
            return "https://console.cloud.google.com/apis/credentials";
        } else if (bind == NaConfig.INSTANCE.getDeepLTranslateKey()) {
            return "https://www.deepl.com/your-account/keys";
        }
        return null;
    }

    private void showProviderSelectionPopup(View view, ConfigItem configItem, Runnable onSelected) {
        PopupBuilder builder = new PopupBuilder(view);
        List<ProviderInfo> filteredProviders = new ArrayList<>();
        for (ProviderInfo provider : ProviderInfo.PROVIDERS) {
            if (configItem == NaConfig.INSTANCE.getArticleTranslationProvider() && provider.providerConstant == Translator.providerLLMTranslator) {
                continue;
            }
            filteredProviders.add(provider);
        }
        String[] itemNames = new String[filteredProviders.size()];
        for (int i = 0; i < filteredProviders.size(); i++) {
            itemNames[i] = getString(filteredProviders.get(i).nameResId);
        }
        builder.setItems(itemNames, (i, __) -> {
            configItem.setConfigInt(filteredProviders.get(i).providerConstant);
            onSelected.run();
            return Unit.INSTANCE;
        });
        builder.show();
    }

    private String getProviderName(int providerConstant) {
        for (ProviderInfo info : ProviderInfo.PROVIDERS) {
            if (info.providerConstant == providerConstant) {
                return getString(info.nameResId);
            }
        }
        return "Unknown";
    }

    private static final class ProviderInfo {
        private final int providerConstant;
        private final int nameResId;

        private ProviderInfo(int providerConstant, int nameResId) {
            this.providerConstant = providerConstant;
            this.nameResId = nameResId;
        }


        public static final ProviderInfo[] PROVIDERS = {
                new ProviderInfo(Translator.providerGoogle, R.string.ProviderGoogleTranslate),
                new ProviderInfo(Translator.providerYandex, R.string.ProviderYandexTranslate),
                new ProviderInfo(Translator.providerLingo, R.string.ProviderLingocloud),
                new ProviderInfo(Translator.providerMicrosoft, R.string.ProviderMicrosoftTranslator),
                new ProviderInfo(Translator.providerRealMicrosoft, R.string.ProviderRealMicrosoftTranslator),
                new ProviderInfo(Translator.providerDeepL, R.string.ProviderDeepLTranslate),
                new ProviderInfo(Translator.providerTelegram, R.string.ProviderTelegramAPI),
                new ProviderInfo(Translator.providerTranSmart, R.string.ProviderTranSmartTranslate),
                new ProviderInfo(Translator.providerLLMTranslator, R.string.ProviderLLMTranslator),
        };
    }

    private static class TemperatureSeekBar extends FrameLayout {

        private final SeekBarView sizeBar;
        private final TextPaint textPaint;

        public TemperatureSeekBar(Context context) {
            super(context);

            setWillNotDraw(false);

            textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
            textPaint.setTextSize(AndroidUtilities.dp(16));

            sizeBar = new SeekBarView(context);
            sizeBar.setReportChanges(true);
            sizeBar.setSeparatorsCount(21);
            sizeBar.setDelegate((stop, progress) -> {
                float value = Math.round(progress * 20) / 10f;
                NaConfig.INSTANCE.getLlmTemperature().setConfigFloat(value);
                invalidate();
            });
            float currentValue = NaConfig.INSTANCE.getLlmTemperature().Float();
            sizeBar.setProgress(currentValue / 2f);
            addView(sizeBar, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 38, Gravity.LEFT | Gravity.TOP, 9, 5, 43, 11));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            textPaint.setColor(Theme.getColor(Theme.key_windowBackgroundWhiteValueText));
            @SuppressLint("DefaultLocale") String text = String.format("%.1f", NaConfig.INSTANCE.getLlmTemperature().Float());
            canvas.drawText(text, getMeasuredWidth() - AndroidUtilities.dp(39), AndroidUtilities.dp(28), textPaint);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            float currentValue = NaConfig.INSTANCE.getLlmTemperature().Float();
            sizeBar.setProgress(currentValue / 2f);
        }

        @Override
        public void invalidate() {
            super.invalidate();
            sizeBar.invalidate();
        }
    }

    @Override
    public void onFragmentDestroy() {
        maybeRestoreTranslationProvider();
        super.onFragmentDestroy();
    }

    private void maybeRestoreTranslationProvider() {
        if (NekoConfig.translationProvider.Int() != Translator.providerLLMTranslator) {
            return;
        }
        if (!isCurrentLlmProviderApiKeyEmpty()) {
            return;
        }
        int providerToRestore = initialTranslationProvider;
        if (providerToRestore == Translator.providerLLMTranslator) {
            providerToRestore = Translator.providerGoogle;
        }
        NekoConfig.translationProvider.setConfigInt(providerToRestore);
    }

    private boolean isCurrentLlmProviderApiKeyEmpty() {
        ConfigItem apiKeyItem = getCurrentLlmProviderApiKeyItem();
        return apiKeyItem == null || TextUtils.isEmpty(apiKeyItem.String().trim());
    }

    private ConfigItem getCurrentLlmProviderApiKeyItem() {
        return switch (NaConfig.INSTANCE.getLlmProviderPreset().Int()) {
            case PresetRegistry.CUSTOM -> NaConfig.INSTANCE.getLlmApiKey();
            case PresetRegistry.OPENAI -> NaConfig.INSTANCE.getLlmProviderOpenAIKey();
            case PresetRegistry.GEMINI -> NaConfig.INSTANCE.getLlmProviderGeminiKey();
            case PresetRegistry.GROQ -> NaConfig.INSTANCE.getLlmProviderGroqKey();
            case PresetRegistry.DEEPSEEK -> NaConfig.INSTANCE.getLlmProviderDeepSeekKey();
            case PresetRegistry.XAI -> NaConfig.INSTANCE.getLlmProviderXAIKey();
            case PresetRegistry.CEREBRAS -> NaConfig.INSTANCE.getLlmProviderCerebrasKey();
            case PresetRegistry.OLLAMA_CLOUD -> NaConfig.INSTANCE.getLlmProviderOllamaCloudKey();
            case PresetRegistry.OPENROUTER -> NaConfig.INSTANCE.getLlmProviderOpenRouterKey();
            case PresetRegistry.VERCEL_AI_GATEWAY -> NaConfig.INSTANCE.getLlmProviderVercelAIGatewayKey();
            default -> null;
        };
    }

    private String getRestrictedLanguages() {
        HashSet<String> langCodes = RestrictedLanguagesSelectActivity.getRestrictedLanguages();
        if (langCodes.isEmpty()) return "";
        String doNotTranslateCellValue = null;
        try {
            if (langCodes.size() < 3) {
                List<String> names = new ArrayList<>();
                for (String lang : langCodes) {
                    String name = TranslateAlert2.languageName(lang, null);
                    if (name != null) {
                        names.add(TranslateAlert2.capitalFirst(name));
                    }
                }
                doNotTranslateCellValue = TextUtils.join(", ", names);
            }
        } catch (Exception ignore) {
        }
        if (TextUtils.isEmpty(doNotTranslateCellValue)) {
            doNotTranslateCellValue = String.format(getPluralString("Languages", langCodes.size()), langCodes.size());
        }
        return doNotTranslateCellValue;
    }

    private void showConfigDialog(int position, ConfigItem bind, String subtitle, String hint) {
        Context context = getParentActivity();
        if (context == null) return;
        var resourcesProvider = getResourceProvider();

        AlertDialog.Builder builder = new AlertDialog.Builder(context, resourcesProvider);
        builder.setTitle(shouldUseGenericApiKeyTitle(bind) ? getString(R.string.LlmApiKey) : getString(bind.getKey()));
        builder.setCustomViewOffset(0);

        LinearLayout ll = new LinearLayout(context);
        ll.setOrientation(LinearLayout.VERTICAL);

        boolean isPrompt = bind == NaConfig.INSTANCE.getLlmSystemPrompt() || bind == NaConfig.INSTANCE.getLlmUserPrompt();
        EditTextBoldCursor editText = isPrompt
                ? EditTextFactory.createAndSetupMultilineEditText(context, resourcesProvider, bind.String(), hint, EditorInfo.IME_ACTION_DONE, true)
                : EditTextFactory.createAndSetupEditText(context, resourcesProvider, bind.String(), hint, EditorInfo.IME_ACTION_DONE, true);
        ll.addView(editText, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 24, 0, 24, 0));

        CharSequence enhancedSubtitle = getEnhancedSubtitleWithLink(bind, subtitle);
        if (bind == NaConfig.INSTANCE.getLlmUserPrompt()) {
            enhancedSubtitle = makePlaceholdersClickable(enhancedSubtitle, editText);
        }
        builder.setMessage(enhancedSubtitle);

        builder.setView(ll);
        builder.setNegativeButton(getString(R.string.Cancel), null);
        builder.setPositiveButton(getString(R.string.OK), null);

        AlertDialog dialog = builder.create();
        showDialog(dialog);

        var button = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (button != null) {
            button.setOnClickListener(v -> {
                String value = editText.getText() != null ? editText.getText().toString() : "";
                if (bind == NaConfig.INSTANCE.getLlmApiUrl()) {
                    if (!UrlNormalizer.isValidBaseUrl(value)) {
                        editText.setError(getString(R.string.ErrorOccurred));
                        return;
                    }
                    LlmConfig.setSavedCustomBaseUrl(value);
                } else {
                    if (value.trim().isEmpty()) value = null;
                    try {
                        bind.setConfigString(value);
                    } catch (IllegalStateException error) {
                        editText.setError(getString(R.string.ErrorOccurred));
                        return;
                    }
                }
                    refreshRows();
                AndroidUtilities.runOnUIThread(this::checkTemperatureRows, 500);
                dialog.dismiss();
            });
        }
    }

    private static boolean shouldUseGenericApiKeyTitle(ConfigItem bind) {
        return bind == NaConfig.INSTANCE.getLlmProviderOpenAIKey()
                || bind == NaConfig.INSTANCE.getLlmProviderGeminiKey()
                || bind == NaConfig.INSTANCE.getLlmProviderGroqKey()
                || bind == NaConfig.INSTANCE.getLlmProviderDeepSeekKey()
                || bind == NaConfig.INSTANCE.getLlmProviderXAIKey()
                || bind == NaConfig.INSTANCE.getLlmProviderCerebrasKey()
                || bind == NaConfig.INSTANCE.getLlmProviderOllamaCloudKey()
                || bind == NaConfig.INSTANCE.getLlmProviderOpenRouterKey()
                || bind == NaConfig.INSTANCE.getLlmProviderVercelAIGatewayKey();
    }

    private static CharSequence makePlaceholdersClickable(CharSequence subtitle, EditTextBoldCursor editText) {
        SpannableStringBuilder spannable = subtitle instanceof SpannableStringBuilder
                ? (SpannableStringBuilder) subtitle
                : new SpannableStringBuilder(subtitle);
        AndroidUtilities.replaceTags(spannable);

        Pattern pattern = Pattern.compile("@(?:text|toLang)", Pattern.CASE_INSENSITIVE);
        Matcher matcher = pattern.matcher(spannable);
        while (matcher.find()) {
            String token = matcher.group();
            String placeholder = token.equalsIgnoreCase("@text") ? "@text" : "@toLang";
            spannable.setSpan(new ClickableSpan() {
                @Override
                public void updateDrawState(@NonNull TextPaint ds) {
                    super.updateDrawState(ds);
                    ds.setUnderlineText(false);
                }

                @Override
                public void onClick(@NonNull View widget) {
                    insertTextAtCursor(editText, placeholder);
                }
            }, matcher.start(), matcher.end(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return spannable;
    }

    private static void insertTextAtCursor(EditTextBoldCursor editText, String text) {
        if (editText == null || TextUtils.isEmpty(text)) {
            return;
        }
        try {
            editText.requestFocus();
            AndroidUtilities.showKeyboard(editText);
            Editable editable = editText.getText();
            if (editable == null) {
                return;
            }

            int start = editText.getSelectionStart();
            int end = editText.getSelectionEnd();
            if (start < 0 || end < 0) {
                start = end = editable.length();
            }
            int min = Math.min(start, end);
            int max = Math.max(start, end);
            editable.replace(min, max, text);
            int newCursor = min + text.length();
            editText.setSelection(newCursor, newCursor);
        } catch (Exception ignore) {
        }
    }

    private static final int MODEL_ITEM_TYPE_DEFAULT = 0;
    private static final int MODEL_ITEM_TYPE_MODEL = 1;
    private static final int MODEL_ITEM_TYPE_LOADING = 2;
    private static final int MODEL_ITEM_TYPE_ERROR = 3;
    private static final int MODEL_ITEM_TYPE_ERROR_DETAIL = 4;

    private static final class ModelDialogItem {
        private final int type;
        private final String text;
        private final String value;

        private ModelDialogItem(int type, String text, String value) {
            this.type = type;
            this.text = text;
            this.value = value;
        }

    }

    private static String formatModelNameForList(String modelName) {
        if (TextUtils.isEmpty(modelName)) {
            return "";
        }
        String s = modelName.trim();
        final int max = 28;
        if (s.length() <= max) {
            return s;
        }
        return s.substring(0, max) + "…";
    }

    private static boolean isSelectableModelItem(ModelDialogItem item, HashSet<String> forceEnabledModels) {
        if (item.type == MODEL_ITEM_TYPE_ERROR) {
            return true;
        }
        if (item.type != MODEL_ITEM_TYPE_MODEL && item.type != MODEL_ITEM_TYPE_DEFAULT) {
            return false;
        }
        String model = item.text != null ? item.text.trim().toLowerCase(Locale.ROOT) : "";
        return forceEnabledModels.contains(model) || ModelUtil.isTextGenerationModel(item.text);
    }

    private static void sortModelsForProvider(int preset, ArrayList<String> models) {
        if (preset == PresetRegistry.OPENROUTER) {
            models.sort((a, b) -> {
                boolean aFree = ModelUtil.isOpenRouterFreeModel(a);
                boolean bFree = ModelUtil.isOpenRouterFreeModel(b);
                if (aFree != bFree) {
                    return aFree ? -1 : 1;
                }
                return a.compareToIgnoreCase(b);
            });
        } else {
            models.sort(String::compareToIgnoreCase);
        }
    }

    private static CharSequence highlightQueryInText(CharSequence text, String query, int highlightColor) {
        if (TextUtils.isEmpty(text) || TextUtils.isEmpty(query)) {
            return text;
        }
        String normalizedQuery = query.toLowerCase(Locale.ROOT).trim();
        if (normalizedQuery.isEmpty()) {
            return text;
        }
        String lowerText = text.toString().toLowerCase(Locale.ROOT);
        String[] parts = normalizedQuery.split("\\s+");
        SpannableStringBuilder highlighted = null;
        for (String p : parts) {
            if (p.isEmpty()) {
                continue;
            }
            int idx = 0;
            while (true) {
                int found = lowerText.indexOf(p, idx);
                if (found == -1) {
                    break;
                }
                if (highlighted == null) {
                    highlighted = new SpannableStringBuilder(text);
                }
                try {
                    highlighted.setSpan(new ForegroundColorSpan(highlightColor), found, found + p.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                } catch (Exception ignore) {
                }
                idx = found + p.length();
            }
        }
        return highlighted != null ? highlighted : text;
    }

    private void showLlmModelDialog() {
        Context context = getParentActivity();
        if (context == null) return;
        var resourcesProvider = getResourceProvider();

        int preset = NaConfig.INSTANCE.getLlmProviderPreset().Int();
        String baseUrl = LlmConfig.getEffectiveBaseUrl(preset);
        String apiKey = LlmConfig.getFirstApiKey(preset);
        String defaultModel = LlmConfig.getDefaultModelName(preset);
        String initialText = LlmConfig.getEffectiveModelName(preset);
        final boolean pinDefaultModel;

        if (preset == PresetRegistry.CUSTOM) {
            String userUrl = NaConfig.INSTANCE.getLlmApiUrl().String();
            boolean hasCustomUrl = userUrl != null && !userUrl.trim().isEmpty();
            pinDefaultModel = !hasCustomUrl && !TextUtils.isEmpty(defaultModel);
        } else {
            pinDefaultModel = !TextUtils.isEmpty(defaultModel);
        }

        LinearLayout container = new LinearLayout(context);
        container.setOrientation(LinearLayout.VERTICAL);

        final int dialogSideInsetDp = 24;
        final int listCellSideInsetDp = 20;
        final int listSidePaddingPx = dp(Math.max(0, dialogSideInsetDp - listCellSideInsetDp));

        EditTextBoldCursor editText = EditTextFactory.createAndSetupEditText(
                context,
                resourcesProvider,
                initialText,
                getString(R.string.LlmModelName),
                EditorInfo.IME_ACTION_DONE,
                false
        );
        container.addView(editText, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, dialogSideInsetDp, 0, dialogSideInsetDp, 0));

        RecyclerListView listView = new RecyclerListView(context);
        listView.setOverScrollMode(OVER_SCROLL_NEVER);
        listView.setLayoutManager(new LinearLayoutManager(context, LinearLayoutManager.VERTICAL, false));
        listView.setPadding(listSidePaddingPx, 0, listSidePaddingPx, dp(8));
        container.addView(listView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 0, 1f, 0, -12, 0, 0));

        ArrayList<String> allModels = new ArrayList<>();
        ArrayList<ModelDialogItem> items = new ArrayList<>();
        String[] rawError = new String[]{null};
        boolean[] isLoading = new boolean[]{false};
        boolean[] userEdited = new boolean[]{false};
        boolean[] suppressWatcher = new boolean[]{false};
        String[] currentQuery = new String[]{""};
        HashSet<String> forceEnabledModels = new HashSet<>();
        final AlertDialog[] dialogRef = new AlertDialog[]{null};

        Runnable rebuildItems = () -> {
            String q = editText.getText() != null ? editText.getText().toString().trim() : "";
            if (!userEdited[0]) {
                q = "";
            }
            q = q.toLowerCase(Locale.ROOT);
            currentQuery[0] = q;
            items.clear();
            if (pinDefaultModel) {
                items.add(new ModelDialogItem(MODEL_ITEM_TYPE_DEFAULT, defaultModel, getString(R.string.Default)));
            }

            if (isLoading[0]) {
                items.add(new ModelDialogItem(MODEL_ITEM_TYPE_LOADING, getString(R.string.Loading), null));
                if (listView.getAdapter() != null) {
                    listView.getAdapter().notifyDataSetChanged();
                }
                return;
            }

            if (rawError[0] != null) {
                if (!TextUtils.isEmpty(apiKey)) {
                    items.add(new ModelDialogItem(MODEL_ITEM_TYPE_ERROR, getString(R.string.LlmModelsLoadFailed), null));
                }
                items.add(new ModelDialogItem(MODEL_ITEM_TYPE_ERROR_DETAIL, rawError[0], null));
                if (listView.getAdapter() != null) {
                    listView.getAdapter().notifyDataSetChanged();
                }
                return;
            }
            String[] parts = q.isEmpty() ? new String[0] : q.split("\\s+");
            for (String model : allModels) {
                if (TextUtils.isEmpty(model)) continue;
                if (pinDefaultModel && model.equals(defaultModel)) continue;
                String lower = model.toLowerCase(Locale.ROOT);
                boolean ok = true;
                for (String p : parts) {
                    if (p.isEmpty()) continue;
                    if (!lower.contains(p)) {
                        ok = false;
                        break;
                    }
                }
                if (ok) {
                    items.add(new ModelDialogItem(MODEL_ITEM_TYPE_MODEL, model, null));
                }
            }
            if (listView.getAdapter() != null) {
                listView.getAdapter().notifyDataSetChanged();
            }
        };

        RecyclerListView.SelectionAdapter adapter = new RecyclerListView.SelectionAdapter() {
            @Override
            public boolean isEnabled(RecyclerView.ViewHolder holder) {
                int position = holder.getAdapterPosition();
                if (position < 0 || position >= items.size()) {
                    return false;
                }
                return isSelectableModelItem(items.get(position), forceEnabledModels);
            }

            @Override
            public int getItemCount() {
                return items.size();
            }

            @Override
            public int getItemViewType(int position) {
                if (position < 0 || position >= items.size()) return 0;
                int type = items.get(position).type;
                if (type == MODEL_ITEM_TYPE_ERROR_DETAIL) {
                    return 2;
                }
                return 0;
            }

            @NonNull
            @Override
            public RecyclerListView.Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
                View view;
                if (viewType == 0) {
                    UnigramGeneralSettingsCell cell = new UnigramGeneralSettingsCell(context, resourcesProvider);
                    cell.setBackgroundColor(Theme.getColor(Theme.key_dialogBackground, resourcesProvider));
                    view = cell;
                } else {
                    TextInfoPrivacyCell cell = new TextInfoPrivacyCell(context, listCellSideInsetDp, resourcesProvider);
                    cell.setBackgroundColor(Theme.getColor(Theme.key_dialogBackground, resourcesProvider));
                    cell.setTextColorByKey(Theme.key_dialogTextGray3);
                    view = cell;
                }
                view.setLayoutParams(new RecyclerView.LayoutParams(RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.WRAP_CONTENT));
                return new RecyclerListView.Holder(view);
            }

            @Override
            public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
                ModelDialogItem item = items.get(position);
                boolean divider = position < items.size() - 1;
                String query = currentQuery[0];
                int highlightColor = Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4, resourcesProvider);
                if (holder.itemView instanceof UnigramGeneralSettingsCell cell) {
                        boolean enabled = isSelectableModelItem(item, forceEnabledModels);
                        if (item.type == MODEL_ITEM_TYPE_DEFAULT) {
                            CharSequence text = formatModelNameForList(item.text);
                            if (enabled) {
                                text = highlightQueryInText(text, query, highlightColor);
                            }
                            cell.setData(text, null, item.value, false, false, divider, enabled);
                            cell.setIcon(0);
                        } else if (item.type == MODEL_ITEM_TYPE_LOADING) {
                            cell.setData(item.text, null, null, false, false, divider, enabled);
                            cell.setIcon(0);
                        } else if (item.type == MODEL_ITEM_TYPE_MODEL) {
                            CharSequence text = enabled ? highlightQueryInText(item.text, query, highlightColor) : item.text;
                            cell.setData(text, null, null, false, false, divider, enabled);
                            cell.setIcon(0);
                        } else {
                            cell.setData(item.text, null, null, false, false, divider, enabled);
                            cell.setIcon(item.type == MODEL_ITEM_TYPE_ERROR ? R.drawable.msg_retry : 0);
                        }
                } else if (holder.itemView instanceof TextInfoPrivacyCell cell) {
                    cell.setText(item.text);
                }
            }
        };

        listView.setAdapter(adapter);

        Runnable loadModels = () -> {
            if (isLoading[0]) return;
            if (TextUtils.isEmpty(apiKey)) {
                allModels.clear();
                rawError[0] = getString(R.string.ApiKeyNotSet);
                rebuildItems.run();
                return;
            }
            isLoading[0] = true;
            rawError[0] = null;
            allModels.clear();
            rebuildItems.run();

            Utilities.globalQueue.postRunnable(() -> {
                OpenAICompatClient.LlmResponse<List<String>> res = OpenAICompatClient.fetchModels(baseUrl, apiKey);
                AndroidUtilities.runOnUIThread(() -> {
                    AlertDialog activeDialog = dialogRef[0];
                    if (activeDialog == null || !activeDialog.isShowing()) {
                        return;
                    }
                    isLoading[0] = false;
                    if (res.isSuccess() && res.data() != null) {
                        allModels.addAll(res.data());
                        sortModelsForProvider(preset, allModels);
                    } else {
                        rawError[0] = res.error() != null ? res.error() : getString(R.string.UnknownError);
                    }
                    rebuildItems.run();
                });
            });
        };

        listView.setOnItemClickListener((view, position, x, y) -> {
            if (position < 0 || position >= items.size()) return;
            ModelDialogItem item = items.get(position);
            if (item.type == MODEL_ITEM_TYPE_MODEL || item.type == MODEL_ITEM_TYPE_DEFAULT) {
                if (!isSelectableModelItem(item, forceEnabledModels)) {
                    return;
                }
                suppressWatcher[0] = true;
                editText.setText(item.text);
                editText.setSelection(editText.length());
                suppressWatcher[0] = false;
                userEdited[0] = false;
                rebuildItems.run();
            } else if (item.type == MODEL_ITEM_TYPE_ERROR) {
                loadModels.run();
            }
        });

        listView.setOnItemLongClickListener((view, position) -> {
            if (position < 0 || position >= items.size()) return false;
            ModelDialogItem item = items.get(position);
            if ((item.type != MODEL_ITEM_TYPE_MODEL && item.type != MODEL_ITEM_TYPE_DEFAULT) || ModelUtil.isTextGenerationModel(item.text)) {
                return false;
            }
            String model = item.text != null ? item.text.trim().toLowerCase(Locale.ROOT) : "";
            if (!forceEnabledModels.add(model)) {
                return false;
            }
            adapter.notifyItemChanged(position);
            return true;
        });

        editText.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (suppressWatcher[0]) {
                    return;
                }
                userEdited[0] = true;
                rebuildItems.run();
            }
        });

        AlertDialog.Builder builder = new AlertDialog.Builder(context, resourcesProvider);
        builder.setTitle(getString(R.string.LlmModelName));

        final int screenHeightDp = (int) (AndroidUtilities.displaySize.y / AndroidUtilities.density);
        final int viewHeightDp = Math.max(320, Math.min(600, (int) (screenHeightDp * 0.6f)));

        builder.setView(container, viewHeightDp);
        builder.setNegativeButton(getString(R.string.Cancel), null);
        builder.setPositiveButton(getString(R.string.OK), null);
        builder.setNeutralButton(getString(R.string.LlmTest), null);
        AlertDialog dialog = builder.create();
        dialogRef[0] = dialog;

        final ScrollView[] contentScrollView = new ScrollView[]{null};
        final ViewTreeObserver.OnGlobalLayoutListener[] globalLayoutListener = new ViewTreeObserver.OnGlobalLayoutListener[]{null};
        final AlertDialog[] testResultDialog = new AlertDialog[]{null};

        dialog.setOnShowListener(d -> {
            AndroidUtilities.runOnUIThread(() -> {
                editText.requestFocus();
                editText.setSelection(editText.length());
            }, 250);

            container.post(() -> {
                ViewParent parent = container.getParent();
                if (!(parent instanceof ViewGroup scrollContainer)) {
                    return;
                }
                ViewParent scrollParent = scrollContainer.getParent();
                if (!(scrollParent instanceof ScrollView scrollView)) {
                    return;
                }
                contentScrollView[0] = scrollView;
                globalLayoutListener[0] = () -> {
                    if (scrollView.getHeight() <= 0) {
                        return;
                    }
                    int editHeight = editText.getMeasuredHeight();
                    if (editHeight <= 0) {
                        return;
                    }
                    int maxListHeight = scrollView.getHeight() - editHeight;
                    if (maxListHeight <= 0) {
                        return;
                    }
                    int listPaddingTop = listView.getPaddingTop();
                    int listPaddingBottom = listView.getPaddingBottom();
                    int maxCellsArea = maxListHeight - listPaddingTop - listPaddingBottom;
                    if (maxCellsArea <= 0) {
                        return;
                    }

                    int cellHeight = 0;
                    View sampleChild = listView.getChildAt(0);
                    if (sampleChild != null) {
                        cellHeight = sampleChild.getMeasuredHeight();
                    }
                    if (cellHeight <= 0) {
                        cellHeight = dp(50) + (items.size() > 1 ? 1 : 0);
                    }

                    int rows = Math.max(1, maxCellsArea / cellHeight);
                    int desiredListHeight = rows * cellHeight + listPaddingTop + listPaddingBottom;

                    ViewGroup.LayoutParams rawListLp = listView.getLayoutParams();
                    if (rawListLp instanceof LinearLayout.LayoutParams listLp) {
                        if (listLp.height != desiredListHeight || listLp.weight != 0f) {
                            listLp.height = desiredListHeight;
                            listLp.weight = 0f;
                            listView.setLayoutParams(listLp);
                        }
                    } else if (rawListLp != null && rawListLp.height != desiredListHeight) {
                        rawListLp.height = desiredListHeight;
                        listView.setLayoutParams(rawListLp);
                    }

                    int desiredContainerHeight = editHeight + desiredListHeight;
                    ViewGroup.LayoutParams rawContainerLp = container.getLayoutParams();
                    if (rawContainerLp != null && rawContainerLp.height != desiredContainerHeight) {
                        rawContainerLp.height = desiredContainerHeight;
                        container.setLayoutParams(rawContainerLp);
                    }

                    ViewGroup.LayoutParams containerLp = container.getLayoutParams();
                    if (containerLp != null && containerLp.height > scrollView.getHeight()) {
                        containerLp.height = scrollView.getHeight();
                        container.setLayoutParams(containerLp);
                    }
                    if (scrollView.getScrollY() != 0) {
                        scrollView.scrollTo(0, 0);
                    }
                };
                scrollView.getViewTreeObserver().addOnGlobalLayoutListener(globalLayoutListener[0]);
                globalLayoutListener[0].onGlobalLayout();
            });
            loadModels.run();
        });
        showDialog(dialog, d -> {
            dialogRef[0] = null;
            AlertDialog rDialog = testResultDialog[0];
            if (rDialog != null) {
                testResultDialog[0] = null;
                rDialog.dismiss();
            }

            ScrollView scrollView = contentScrollView[0];
            ViewTreeObserver.OnGlobalLayoutListener listener = globalLayoutListener[0];
            if (scrollView == null || listener == null) {
                return;
            }
            try {
                ViewTreeObserver observer = scrollView.getViewTreeObserver();
                if (observer.isAlive()) {
                    observer.removeOnGlobalLayoutListener(listener);
                }
            } catch (Exception ignore) {
            }
        });

        var okButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (okButton != null) {
            okButton.setOnClickListener(v -> {
                String value = editText.getText() != null ? editText.getText().toString().trim() : "";
                if (value.isEmpty() || value.equals(defaultModel)) {
                    value = "";
                }
                LlmConfig.setSavedModelName(preset, value);
                    refreshRows();
                checkTemperatureRows();
                dialog.dismiss();
            });
        }

        View testButtonView = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        if (testButtonView instanceof TextView testButton) {
            testButton.setOnClickListener(v -> {
                String value = editText.getText() != null ? editText.getText().toString().trim() : "";
                String modelToTest = value.isEmpty() ? defaultModel : value;
                testButton.setEnabled(false);
                String originalText = testButton.getText() != null ? testButton.getText().toString() : "";
                testButton.setText(getString(R.string.Loading));

                Utilities.globalQueue.postRunnable(() -> {
                    OpenAICompatClient.LlmResponse<String> res = OpenAICompatClient.testChatCompletions(baseUrl, apiKey, modelToTest);
                    AndroidUtilities.runOnUIThread(() -> {
                        testButton.setEnabled(true);
                        testButton.setText(originalText);
                        if (!dialog.isShowing()) {
                            return;
                        }
                        AlertDialog.Builder rBuilder = new AlertDialog.Builder(context, resourcesProvider);
                        rBuilder.setTitle(getString(R.string.LlmTest));
                        SpannableStringBuilder message = new SpannableStringBuilder();
                        message.append(getString(R.string.LlmModelName)).append(": ").append(modelToTest).append('\n');
                        int httpCode = res.httpCode();
                        message.append(getString(R.string.LlmTestResultHttpStatusCode)).append(": ").append(httpCode > 0 ? String.valueOf(httpCode) : "N/A").append('\n');
                        message.append(getString(R.string.LlmTestResultDuration)).append(": ").append(String.valueOf(res.durationMs())).append(" ms").append("\n\n");
                        if (res.isSuccess()) {
                            message.append(getString(R.string.LlmTestResultResponse)).append(":\n").append(res.data() != null ? res.data() : getString(R.string.OK));
                        } else {
                            message.append(getString(R.string.ErrorOccurred)).append("\n").append(res.error() != null ? res.error() : getString(R.string.UnknownError));
                        }
                        rBuilder.setMessage(message);
                        rBuilder.setPositiveButton(getString(R.string.OK), null);
                        AlertDialog previousDialog = testResultDialog[0];
                        if (previousDialog != null) {
                            testResultDialog[0] = null;
                            previousDialog.dismiss();
                        }
                        AlertDialog resultDialog = rBuilder.create();
                        testResultDialog[0] = resultDialog;
                        resultDialog.setCanceledOnTouchOutside(true);
                        resultDialog.setOnDismissListener(d2 -> {
                            if (testResultDialog[0] == resultDialog) {
                                testResultDialog[0] = null;
                            }
                        });
                        resultDialog.show();
                    });
                });
            });
        }
    }

}
