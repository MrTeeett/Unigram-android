package org.unigram.android.privacy;

import org.unigram.android.network.UnigramNetworkGateway;
import org.unigram.shared.contracts.UnigramNetworkPurpose;
import org.unigram.shared.contracts.UnigramTelemetryCategory;

/**
 * Fork-owned boundary for optional diagnostics and usage telemetry.
 *
 * <p>Telegram bootstrap and MTProto are required for the messenger to work and
 * are not disabled here. Optional telemetry carried over MTProto still needs
 * an explicit category decision and is denied by default.</p>
 */
public final class UnigramPrivacyPolicy {
    private UnigramPrivacyPolicy() {
    }

    public static boolean isMandatoryTelegramProtocol(UnigramNetworkPurpose purpose) {
        return purpose == UnigramNetworkPurpose.TELEGRAM_BOOTSTRAP
                || purpose == UnigramNetworkPurpose.TELEGRAM_MTPROTO;
    }

    public static boolean isOptionalTelemetryAllowed(UnigramTelemetryCategory category) {
        final boolean categoryAllowed = isOptionalTelemetryCategoryAllowed(category);
        final boolean transportAllowed =
                UnigramNetworkGateway.isOptionalTelemetryTransportAllowed(category, categoryAllowed);
        return categoryAllowed && transportAllowed;
    }

    /** Policy boundary for a real optional-telemetry attempt. */
    public static boolean isOptionalTelemetryAttemptAllowed(UnigramTelemetryCategory category) {
        final boolean categoryAllowed = isOptionalTelemetryCategoryAllowed(category);
        final boolean transportAllowed =
                UnigramNetworkGateway.isOptionalTelemetryTransportAttemptAllowed(category, categoryAllowed);
        return categoryAllowed && transportAllowed;
    }

    private static boolean isOptionalTelemetryCategoryAllowed(UnigramTelemetryCategory category) {
        if (category == null) {
            return UnigramTelemetryCategory.UNKNOWN_CATEGORY_ALLOWED;
        }
        switch (category) {
            case CALL_DEBUG_UPLOAD:
            case CRASH_REPORT_UPLOAD:
            case PREMIUM_APP_LOG:
            case READ_METRICS:
                return UnigramTelemetryCategory.DEFAULT_ALLOWED;
            default:
                return UnigramTelemetryCategory.UNKNOWN_CATEGORY_ALLOWED;
        }
    }
}
