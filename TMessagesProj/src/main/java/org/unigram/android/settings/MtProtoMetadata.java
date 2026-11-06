package org.unigram.android.settings;


/**
 * Resolves the client metadata sent in MTProto initConnection.
 *
 * Real mode preserves upstream behavior. Generic and custom modes avoid falling
 * back to real device values when a configured value is empty or invalid.
 */
public final class MtProtoMetadata {

    public static final int MODE_REAL = 0;
    public static final int MODE_GENERIC = 1;
    public static final int MODE_CUSTOM = 2;

    public static final String GENERIC_DEVICE_MODEL = "Android";
    public static final String GENERIC_SYSTEM_VERSION = "Android";
    public static final String GENERIC_APP_VERSION = "1.0";
    public static final String GENERIC_LANG_CODE = "en";
    public static final String GENERIC_SYSTEM_LANG_CODE = "en";
    public static final int GENERIC_TIMEZONE_OFFSET = 0;

    private static final int MAX_VALUE_LENGTH = 128;
    private static final int MAX_TIMEZONE_OFFSET_SECONDS = 24 * 60 * 60;

    private MtProtoMetadata() {
    }

    public static int getMode() {
        int mode = UnigramGeneralSettings.integer("MtProtoMetadataMode");
        if (mode < MODE_REAL || mode > MODE_CUSTOM) {
            return MODE_GENERIC;
        }
        return mode;
    }

    public static boolean shouldSendRealOptionalMetadata() {
        return getMode() == MODE_REAL;
    }

    public static Values resolve(
            String realDeviceModel,
            String realSystemVersion,
            String realAppVersion,
            String realLangCode,
            String realSystemLangCode,
            int realTimezoneOffset
    ) {
        return switch (getMode()) {
            case MODE_REAL -> new Values(
                    realDeviceModel,
                    realSystemVersion,
                    realAppVersion,
                    realLangCode,
                    realSystemLangCode,
                    realTimezoneOffset
            );
            case MODE_CUSTOM -> new Values(
                    sanitizeValue(UnigramGeneralSettings.text("MtProtoDeviceModel"), GENERIC_DEVICE_MODEL),
                    sanitizeValue(UnigramGeneralSettings.text("MtProtoSystemVersion"), GENERIC_SYSTEM_VERSION),
                    sanitizeValue(UnigramGeneralSettings.text("MtProtoAppVersion"), GENERIC_APP_VERSION),
                    sanitizeValue(UnigramGeneralSettings.text("MtProtoLangCode"), GENERIC_LANG_CODE),
                    sanitizeValue(UnigramGeneralSettings.text("MtProtoSystemLangCode"), GENERIC_SYSTEM_LANG_CODE),
                    parseTimezoneOffset(UnigramGeneralSettings.text("MtProtoTimezoneOffset"))
            );
            default -> genericValues();
        };
    }

    public static String resolveLangCodeUpdate(String realLangCode) {
        return switch (getMode()) {
            case MODE_REAL -> normalizeUpstreamLanguageCode(realLangCode);
            case MODE_CUSTOM -> sanitizeValue(UnigramGeneralSettings.text("MtProtoLangCode"), GENERIC_LANG_CODE);
            default -> GENERIC_LANG_CODE;
        };
    }

    public static String resolveSystemLangCodeUpdate(String realSystemLangCode) {
        return switch (getMode()) {
            case MODE_REAL -> normalizeUpstreamLanguageCode(realSystemLangCode);
            case MODE_CUSTOM -> sanitizeValue(UnigramGeneralSettings.text("MtProtoSystemLangCode"), GENERIC_SYSTEM_LANG_CODE);
            default -> GENERIC_SYSTEM_LANG_CODE;
        };
    }

    public static String sanitizeCustomValue(String value, String fallback) {
        return sanitizeValue(value, fallback);
    }

    public static String normalizeTimezoneOffsetForStorage(String value) {
        if (value == null || value.trim().isEmpty()) {
            return Integer.toString(GENERIC_TIMEZONE_OFFSET);
        }
        try {
            int offset = Integer.parseInt(value.trim());
            if (Math.abs((long) offset) <= MAX_TIMEZONE_OFFSET_SECONDS) {
                return Integer.toString(offset);
            }
        } catch (NumberFormatException ignored) {
        }
        return Integer.toString(GENERIC_TIMEZONE_OFFSET);
    }

    public static boolean isInvalidTimezoneOffsetInput(String input, String normalized) {
        if (input == null || input.trim().isEmpty()) {
            return false;
        }
        try {
            int offset = Integer.parseInt(input.trim());
            return Math.abs((long) offset) > MAX_TIMEZONE_OFFSET_SECONDS;
        } catch (NumberFormatException ignored) {
            return true;
        }
    }

    private static Values genericValues() {
        return new Values(
                GENERIC_DEVICE_MODEL,
                GENERIC_SYSTEM_VERSION,
                GENERIC_APP_VERSION,
                GENERIC_LANG_CODE,
                GENERIC_SYSTEM_LANG_CODE,
                GENERIC_TIMEZONE_OFFSET
        );
    }

    private static int parseTimezoneOffset(String value) {
        return Integer.parseInt(normalizeTimezoneOffsetForStorage(value));
    }

    private static String normalizeUpstreamLanguageCode(String value) {
        return value.replace('_', '-').toLowerCase();
    }

    private static String sanitizeValue(String value, String fallback) {
        String source = value == null ? "" : value.trim();
        StringBuilder output = new StringBuilder(Math.min(source.length(), MAX_VALUE_LENGTH));
        for (int i = 0; i < source.length() && output.length() < MAX_VALUE_LENGTH; i++) {
            char c = source.charAt(i);
            output.append(Character.isISOControl(c) ? ' ' : c);
        }
        String normalized = output.toString().trim();
        return normalized.isEmpty() ? fallback : normalized;
    }

    public static final class Values {
        public final String deviceModel;
        public final String systemVersion;
        public final String appVersion;
        public final String langCode;
        public final String systemLangCode;
        public final int timezoneOffset;

        private Values(
                String deviceModel,
                String systemVersion,
                String appVersion,
                String langCode,
                String systemLangCode,
                int timezoneOffset
        ) {
            this.deviceModel = deviceModel;
            this.systemVersion = systemVersion;
            this.appVersion = appVersion;
            this.langCode = langCode;
            this.systemLangCode = systemLangCode;
            this.timezoneOffset = timezoneOffset;
        }
    }
}
