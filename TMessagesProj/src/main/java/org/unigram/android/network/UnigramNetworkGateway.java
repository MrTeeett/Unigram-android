package org.unigram.android.network;

import org.unigram.shared.contracts.UnigramNetworkPolicy;
import org.unigram.shared.contracts.UnigramNetworkPurpose;
import org.unigram.shared.contracts.UnigramTelemetryCategory;

/**
 * Android-owned gateway for the shared, side-effect-free network policy.
 *
 * <p>This class classifies policy facts only. It does not resolve endpoints,
 * select a proxy or open a connection. Callers that have live route and grant
 * state must construct a full {@link UnigramNetworkPolicy.Request} and pass it to
 * {@link #evaluate(UnigramNetworkPolicy.Request)}.</p>
 */
public final class UnigramNetworkGateway {
    public enum SelectedRoute {
        NONE("none"),
        DIRECT("direct"),
        PROXY("proxy");

        private final String wireName;

        SelectedRoute(String wireName) {
            this.wireName = wireName;
        }

        public String wireName() {
            return wireName;
        }
    }

    private UnigramNetworkGateway() {
    }

    public static UnigramNetworkPolicy.Result evaluate(UnigramNetworkPolicy.Request request) {
        return UnigramNetworkPolicy.evaluate(request);
    }

    /** Evaluates and records a redacted decision for an actual network attempt. */
    public static UnigramNetworkPolicy.Result evaluateAttempt(UnigramNetworkPolicy.Request request) {
        final UnigramNetworkPolicy.Result result = evaluate(request);
        UnigramNetworkDecisionLedger.recordAttempt(request, result);
        return result;
    }

    /**
     * Evaluates the catalog defaults without inventing user grants.
     *
     * <p>Each purpose retains its declared enabled default, while selection,
     * user action, opt-in, consent, preview and integrity grants remain false.
     * Telegram bootstrap and MTProto are still subject to the selected route
     * and proxy-only policy.</p>
     */
    public static UnigramNetworkPolicy.Result evaluateCatalogDefaults(
            UnigramNetworkPurpose purpose,
            boolean proxyOnly,
            SelectedRoute selectedRoute) {
        return evaluate(catalogDefaultRequest(purpose, true, proxyOnly, selectedRoute));
    }

    /** Catalog-default variant for an actual attempt; status checks must use the pure API. */
    public static UnigramNetworkPolicy.Result evaluateCatalogDefaultsAttempt(
            UnigramNetworkPurpose purpose,
            boolean proxyOnly,
            SelectedRoute selectedRoute) {
        return evaluateAttempt(catalogDefaultRequest(purpose, true, proxyOnly, selectedRoute));
    }

    private static UnigramNetworkPolicy.Request catalogDefaultRequest(
            UnigramNetworkPurpose purpose,
            boolean enabledByCaller,
            boolean proxyOnly,
            SelectedRoute selectedRoute) {
        return new UnigramNetworkPolicy.Request(
                UnigramNetworkPolicy.POLICY_VERSION,
                purpose == null ? null : purpose.wireName(),
                purpose != null && purpose.defaultEnabled() && enabledByCaller,
                false,
                false,
                false,
                false,
                false,
                purpose == null ? null : purpose.endpointClass(),
                false,
                proxyOnly,
                selectedRoute == null ? null : selectedRoute.wireName(),
                false);
    }

    /** Static direct-route catalog smoke; not a substitute for live route authorization. */
    public static boolean isMandatoryTelegramCatalogDefaultAllowed(UnigramNetworkPurpose purpose) {
        if (purpose != UnigramNetworkPurpose.TELEGRAM_BOOTSTRAP
                && purpose != UnigramNetworkPurpose.TELEGRAM_MTPROTO) {
            return false;
        }
        return evaluateCatalogDefaults(purpose, false, SelectedRoute.DIRECT).allowed();
    }

    public static boolean isOptionalTelemetryTransportAllowed(
            UnigramTelemetryCategory category,
            boolean categoryAllowed) {
        final UnigramNetworkPurpose purpose = optionalTelemetryTransportPurpose(category);
        // Existing telemetry hooks do not expose the live selected route. Keep
        // that missing fact explicit and fail closed instead of assuming a
        // direct connection that could bypass a future proxy-only setting.
        return evaluate(catalogDefaultRequest(
                purpose,
                categoryAllowed,
                true,
                SelectedRoute.NONE)).allowed();
    }

    public static boolean isOptionalTelemetryTransportAttemptAllowed(
            UnigramTelemetryCategory category,
            boolean categoryAllowed) {
        final UnigramNetworkPurpose purpose = optionalTelemetryTransportPurpose(category);
        return evaluateAttempt(catalogDefaultRequest(
                purpose,
                categoryAllowed,
                true,
                SelectedRoute.NONE)).allowed();
    }

    static UnigramNetworkPurpose optionalTelemetryTransportPurpose(UnigramTelemetryCategory category) {
        if (category == null) {
            return null;
        }
        switch (category) {
            case CRASH_REPORT_UPLOAD:
                return UnigramNetworkPurpose.CRASH_REPORT;
            case CALL_DEBUG_UPLOAD:
            case PREMIUM_APP_LOG:
            case READ_METRICS:
                return UnigramNetworkPurpose.TELEGRAM_MTPROTO;
            default:
                return null;
        }
    }
}
