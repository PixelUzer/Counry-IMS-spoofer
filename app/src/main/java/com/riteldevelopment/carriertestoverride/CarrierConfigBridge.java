package com.riteldevelopment.carriertestoverride;

import android.app.Activity;
import android.Manifest;
import android.os.IBinder;
import android.os.Bundle;
import android.os.Build;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.Arrays;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;

/** Starts the registered CarrierConfig instrumentation from the shell UserService or Root process. */
public final class CarrierConfigBridge {
    private static final String AM_PATH = "/system/bin/am";
    private static final String INSTRUMENTATION_CLASS =
            "com.riteldevelopment.carriertestoverride.CarrierConfigInstrumentation";
    private static final String RESULT_PREFIX = "INSTRUMENTATION_RESULT: ";
    private static final String CODE_PREFIX = "INSTRUMENTATION_CODE: ";
    private static final long TIMEOUT_SECONDS = 25;
    private static final int MAX_OUTPUT_CHARS = 16_384;

    public static final String KEY_INFLATE_SIGNAL_STRENGTH = "inflate_signal_strength_bool";
    public static final String KEY_HIDE_LTE_PLUS_DATA_ICON = "hide_lte_plus_data_icon_bool";
    public static final String KEY_LTE_PLUS_THRESHOLD_BW_KHZ = "lte_plus_threshold_bandwidth_khz_int";
    public static final String KEY_SHOW_4G_FOR_LTE_DATA_ICON = "show_4g_for_lte_data_icon_bool";

    public static final String KEY_SHOW_4G_FOR_3G_DATA_ICON = "show_4g_for_3g_data_icon_bool";
    public static final String KEY_5G_ICON_CONFIGURATION = "5g_icon_configuration_string";
    public static final String KEY_5G_ICON_DISPLAY_GRACE_PERIOD = "5g_icon_display_grace_period_string";
    public static final String KEY_5G_ICON_DISPLAY_SECONDARY_GRACE_PERIOD =
            "5g_icon_display_secondary_grace_period_string";
    public static final String KEY_ADDITIONAL_NR_ADVANCED_BANDS =
            "additional_nr_advanced_bands_int_array";
    public static final String KEY_NR_ADVANCED_THRESHOLD_BW_KHZ =
            "nr_advanced_threshold_bandwidth_khz_int";
    public static final String KEY_INCLUDE_LTE_FOR_NR_ADVANCED_BW =
            "include_lte_for_nr_advanced_threshold_bandwidth_bool";
    public static final String KEY_NR_ADVANCED_CAPABLE_PCO_ID =
            "nr_advanced_capable_pco_id_int";
    public static final String KEY_LTE_RSRP_THRESHOLDS = "lte_rsrp_thresholds_int_array";
    public static final String KEY_5G_NR_SSRSRP_THRESHOLDS = "5g_nr_ssrsrp_thresholds_int_array";
    public static final String KEY_WCDMA_RSCP_THRESHOLDS = "wcdma_rscp_thresholds_int_array";
    public static final String KEY_GSM_RSSI_THRESHOLDS = "gsm_rssi_thresholds_int_array";

    /**
     * 5G icon mapping:
     * - Plain 5G or ULI-only advertisement from the base station ("not_restricted_rrc_idle" /
     *   "not_restricted_rrc_con") shows "5G".
     * - Physical connection to high-speed NR-Advanced bands (such as n79 in Moscow, n78, n77, n41,
     *   or mmWave) triggers "connected_mmwave" -> "5G_Plus" ("5G+").
     */
    public static final String HONEST_5G_ICON_CONFIG =
            "connected_mmwave:5G_Plus,connected:5G,connected_rrc_idle:5G,not_restricted_rrc_idle:5G,not_restricted_rrc_con:5G";

    /** High-speed 5G NSA/SA bands treated as real 5G+ (includes n79 = 79 for Moscow, plus n38/n41/n77/n78 and mmWave). */
    private static final int[] HONEST_NR_ADVANCED_BANDS =
            new int[] {38, 41, 77, 78, 79, 257, 258, 260, 261};

    /** Standard un-inflated 3GPP/AOSP signal bar thresholds (dBm). */
    private static final int[] HONEST_LTE_RSRP_THRESHOLDS = new int[] {-128, -118, -108, -98};
    private static final int[] HONEST_5G_SSRSRP_THRESHOLDS = new int[] {-125, -115, -105, -95};
    private static final int[] HONEST_WCDMA_RSCP_THRESHOLDS = new int[] {-115, -105, -95, -85};
    private static final int[] HONEST_GSM_RSSI_THRESHOLDS = new int[] {-107, -103, -97, -89};

    private static volatile boolean sInflateSignalStrength = false;
    private static volatile boolean sForceLtePlusAggregation = false;
    private static volatile boolean sHonestNetworkAndSignal = false;

    private CarrierConfigBridge() {
    }

    public static void setAospTweaksState(boolean inflateSignalStrength,
            boolean forceLtePlusAggregation) {
        setAospTweaksState(inflateSignalStrength, forceLtePlusAggregation, sHonestNetworkAndSignal);
    }

    public static void setAospTweaksState(boolean inflateSignalStrength,
            boolean forceLtePlusAggregation, boolean honestNetworkAndSignal) {
        if (TelephonyBridge.isSamsungOneUi()) {
            sInflateSignalStrength = false;
            sForceLtePlusAggregation = false;
        } else {
            sInflateSignalStrength = inflateSignalStrength;
            sForceLtePlusAggregation = forceLtePlusAggregation;
        }
        sHonestNetworkAndSignal = honestNetworkAndSignal;
    }

    public static boolean isInflateSignalStrengthEnabled() {
        return !TelephonyBridge.isSamsungOneUi() && sInflateSignalStrength;
    }

    public static boolean isForceLtePlusAggregationEnabled() {
        return !TelephonyBridge.isSamsungOneUi() && sForceLtePlusAggregation;
    }

    public static boolean isHonestNetworkAndSignalEnabled() {
        return sHonestNetworkAndSignal;
    }

    /**
     * Populates the AOSP-only CarrierConfig switches into {@code bundle}.
     * On Samsung One UI firmware, these keys are never added under any circumstances.
     * When a switch is disabled (false), its keys are omitted so that clearing the previous
     * transient bundle before applying removes those keys and restores the carrier defaults.
     */
    public static void populateAospTweaks(android.os.PersistableBundle bundle,
            boolean inflateSignalStrength, boolean forceLtePlusAggregation) {
        populateAospTweaks(bundle, inflateSignalStrength, forceLtePlusAggregation,
                sHonestNetworkAndSignal);
    }

    public static void populateAospTweaks(android.os.PersistableBundle bundle,
            boolean inflateSignalStrength, boolean forceLtePlusAggregation,
            boolean honestNetworkAndSignal) {
        if (bundle == null) {
            return;
        }
        if (honestNetworkAndSignal) {
            populateHonestNetworkAndSignal(bundle, inflateSignalStrength, forceLtePlusAggregation);
        }
        if (TelephonyBridge.isSamsungOneUi()) {
            return;
        }
        if (inflateSignalStrength) {
            bundle.putBoolean(KEY_INFLATE_SIGNAL_STRENGTH, true);
        } else if (honestNetworkAndSignal) {
            bundle.putBoolean(KEY_INFLATE_SIGNAL_STRENGTH, false);
        }
        if (forceLtePlusAggregation) {
            bundle.putBoolean(KEY_HIDE_LTE_PLUS_DATA_ICON, false);
            bundle.putInt(KEY_LTE_PLUS_THRESHOLD_BW_KHZ, 0);
            bundle.putBoolean(KEY_SHOW_4G_FOR_LTE_DATA_ICON, false);
        }
    }

    /**
     * Populates keys for "Честный индикатор сети и сигнала":
     * 1. Disables carrier network icon spoofing (e.g. AT&T showing 4G on 3G/H+), shows LTE / LTE+
     *    for 4G / 4G+ carrier aggregation, and configures 5G vs 5G+ so marketing/ULI 5G shows "5G"
     *    while real high-speed 5G NSA/SA on bands like n79 (Moscow) / n78 / n77 / n41 shows "5G+".
     * 2. Disables artificial signal bar inflation and restores honest 3GPP signal thresholds.
     */
    public static void populateHonestNetworkAndSignal(android.os.PersistableBundle bundle,
            boolean inflateSignalStrength, boolean forceLtePlusAggregation) {
        if (bundle == null) {
            return;
        }
        // 1. Honest network type icons (2G, 3G, H+, LTE, LTE+, 5G, 5G+ on n79)
        bundle.putBoolean(KEY_SHOW_4G_FOR_3G_DATA_ICON, false);
        bundle.putBoolean(KEY_HIDE_LTE_PLUS_DATA_ICON, false);
        bundle.putInt(KEY_LTE_PLUS_THRESHOLD_BW_KHZ, 0);
        bundle.putBoolean(KEY_SHOW_4G_FOR_LTE_DATA_ICON, false);
        bundle.putString(KEY_5G_ICON_CONFIGURATION, HONEST_5G_ICON_CONFIG);
        bundle.putIntArray(KEY_ADDITIONAL_NR_ADVANCED_BANDS, HONEST_NR_ADVANCED_BANDS.clone());
        bundle.putInt(KEY_NR_ADVANCED_THRESHOLD_BW_KHZ, 0);
        bundle.putBoolean(KEY_INCLUDE_LTE_FOR_NR_ADVANCED_BW, false);
        bundle.putInt(KEY_NR_ADVANCED_CAPABLE_PCO_ID, 0);
        bundle.putString(KEY_5G_ICON_DISPLAY_GRACE_PERIOD, "");
        bundle.putString(KEY_5G_ICON_DISPLAY_SECONDARY_GRACE_PERIOD, "");

        // 2. Honest signal strength bars (disable +1 bar inflation & restore standard dBm thresholds)
        bundle.putBoolean(KEY_INFLATE_SIGNAL_STRENGTH,
                !TelephonyBridge.isSamsungOneUi() && inflateSignalStrength);
        bundle.putIntArray(KEY_LTE_RSRP_THRESHOLDS, HONEST_LTE_RSRP_THRESHOLDS.clone());
        bundle.putIntArray(KEY_5G_NR_SSRSRP_THRESHOLDS, HONEST_5G_SSRSRP_THRESHOLDS.clone());
        bundle.putIntArray(KEY_WCDMA_RSCP_THRESHOLDS, HONEST_WCDMA_RSCP_THRESHOLDS.clone());
        bundle.putIntArray(KEY_GSM_RSSI_THRESHOLDS, HONEST_GSM_RSSI_THRESHOLDS.clone());
    }

    public static String overrideValues(int subId, android.os.PersistableBundle values,
            boolean preferPersistent) {
        try {
            if (values == null || values.isEmpty()) {
                try {
                    invokeDirectCarrierConfig(subId, null, true);
                } catch (Throwable ignored) {
                }
                invokeDirectCarrierConfig(subId, null, false);
                return "overrideConfig(clear) OK";
            }
            if (preferPersistent || !TelephonyBridge.isSamsungOneUi()) {
                boolean persistentOk = false;
                try {
                    invokeDirectCarrierConfig(subId, values, true);
                    persistentOk = true;
                } catch (Throwable ignored) {
                }
                try {
                    invokeDirectCarrierConfig(subId, values, false);
                    return persistentOk
                            ? "overrideConfig(persistent+transient) OK"
                            : "overrideConfig(persistent=false fallback) OK";
                } catch (Throwable transientErr) {
                    if (persistentOk) {
                        return "overrideConfig(persistent=true) OK";
                    }
                    throw transientErr;
                }
            } else {
                invokeDirectCarrierConfig(subId, values, false);
                return "overrideConfig(persistent=false) OK";
            }
        } catch (Throwable error) {
            return "overrideConfig failed: " + error.getMessage();
        }
    }

    public static String clearOverride(int subId) {
        try {
            invokeDirectCarrierConfig(subId, null, true);
            invokeDirectCarrierConfig(subId, null, false);
            return "clearOverride OK";
        } catch (Throwable error) {
            return "clearOverride failed: " + error.getMessage();
        }
    }

    static String inspectRuntime() throws Exception {
        Bundle arguments = new Bundle();
        arguments.putString(CarrierConfigInstrumentation.ARG_ACTION,
                CarrierConfigInstrumentation.ACTION_PROBE);
        return runInstrumentation(arguments);
    }

    static String applyTransient(int subId, String countryIso, String carrierName,
            boolean overrideCarrierName) throws Exception {
        return applyTransient(subId, countryIso, carrierName, overrideCarrierName,
                isInflateSignalStrengthEnabled(), isForceLtePlusAggregationEnabled(),
                isHonestNetworkAndSignalEnabled());
    }

    static String applyTransient(int subId, String countryIso, String carrierName,
            boolean overrideCarrierName, boolean inflateSignalStrength,
            boolean forceLtePlusAggregation) throws Exception {
        return applyTransient(subId, countryIso, carrierName, overrideCarrierName,
                inflateSignalStrength, forceLtePlusAggregation,
                isHonestNetworkAndSignalEnabled());
    }

    static String applyTransient(int subId, String countryIso, String carrierName,
            boolean overrideCarrierName, boolean inflateSignalStrength,
            boolean forceLtePlusAggregation, boolean honestNetworkAndSignal) throws Exception {
        requireValidSubId(subId);
        boolean effectiveInflate = !TelephonyBridge.isSamsungOneUi() && inflateSignalStrength;
        boolean effectiveLtePlus = !TelephonyBridge.isSamsungOneUi() && forceLtePlusAggregation;
        setAospTweaksState(effectiveInflate, effectiveLtePlus, honestNetworkAndSignal);
        if ((android.os.Process.myUid() == 0 || android.os.Process.myUid() == 2000)
                && !TelephonyBridge.isSamsungFirmware()) {
            try {
                return applyDirectBinder(subId, countryIso, carrierName, overrideCarrierName,
                        effectiveInflate, effectiveLtePlus, honestNetworkAndSignal);
            } catch (Throwable ignored) {
                // Fall back to instrumentation path if direct ICarrierConfigLoader call fails
            }
        }
        Bundle arguments = new Bundle();
        arguments.putString(CarrierConfigInstrumentation.ARG_ACTION,
                CarrierConfigInstrumentation.ACTION_APPLY_TRANSIENT);
        arguments.putInt(CarrierConfigInstrumentation.ARG_SUB_ID, subId);
        if (countryIso != null && !countryIso.trim().isEmpty()) {
            arguments.putString(CarrierConfigInstrumentation.ARG_COUNTRY_ISO, countryIso);
        }
        if (carrierName != null && !carrierName.trim().isEmpty()) {
            arguments.putString(CarrierConfigInstrumentation.ARG_CARRIER_NAME, carrierName);
        }
        arguments.putBoolean(CarrierConfigInstrumentation.ARG_OVERRIDE_NAME,
                overrideCarrierName);
        arguments.putBoolean(CarrierConfigInstrumentation.ARG_INFLATE_SIGNAL, effectiveInflate);
        arguments.putBoolean(CarrierConfigInstrumentation.ARG_FORCE_LTE_PLUS, effectiveLtePlus);
        arguments.putBoolean(CarrierConfigInstrumentation.ARG_HONEST_NET_SIGNAL,
                honestNetworkAndSignal);
        return runInstrumentation(arguments);
    }

    /**
     * Applies or updates the CarrierConfig signal/network switches either on top of an active
     * operator override ({@code countryIso} non-empty) or completely standalone when no operator
     * profile is active ({@code countryIso} null/empty).
     */
    public static String applyAospCarrierTweaks(int subId, String countryIso, String carrierName,
            boolean overrideCarrierName, boolean inflateSignalStrength,
            boolean forceLtePlusAggregation) throws Exception {
        return applyAospCarrierTweaks(subId, countryIso, carrierName, overrideCarrierName,
                inflateSignalStrength, forceLtePlusAggregation, isHonestNetworkAndSignalEnabled());
    }

    public static String applyAospCarrierTweaks(int subId, String countryIso, String carrierName,
            boolean overrideCarrierName, boolean inflateSignalStrength,
            boolean forceLtePlusAggregation, boolean honestNetworkAndSignal) throws Exception {
        requireValidSubId(subId);
        boolean effectiveInflate = !TelephonyBridge.isSamsungOneUi() && inflateSignalStrength;
        boolean effectiveLtePlus = !TelephonyBridge.isSamsungOneUi() && forceLtePlusAggregation;
        setAospTweaksState(effectiveInflate, effectiveLtePlus, honestNetworkAndSignal);
        return applyTransient(subId, countryIso, carrierName, overrideCarrierName,
                effectiveInflate, effectiveLtePlus, honestNetworkAndSignal);
    }

    static String clearTransient(int subId, String restoreCountryIso) throws Exception {
        requireValidSubId(subId);
        if ((android.os.Process.myUid() == 0 || android.os.Process.myUid() == 2000)
                && !TelephonyBridge.isSamsungFirmware()) {
            try {
                try {
                    clearDirectBinder(subId, true);
                } catch (Throwable ignored) {
                }
                String res = clearDirectBinder(subId, false);
                if (isInflateSignalStrengthEnabled()
                        || isForceLtePlusAggregationEnabled()
                        || isHonestNetworkAndSignalEnabled()) {
                    applyDirectBinder(subId, null, null, false,
                            isInflateSignalStrengthEnabled(),
                            isForceLtePlusAggregationEnabled(),
                            isHonestNetworkAndSignalEnabled());
                }
                return res;
            } catch (Throwable ignored) {
            }
        }
        Bundle arguments = new Bundle();
        arguments.putString(CarrierConfigInstrumentation.ARG_ACTION,
                CarrierConfigInstrumentation.ACTION_CLEAR_TRANSIENT);
        arguments.putInt(CarrierConfigInstrumentation.ARG_SUB_ID, subId);
        if (restoreCountryIso != null) {
            arguments.putString(CarrierConfigInstrumentation.ARG_COUNTRY_ISO,
                    restoreCountryIso);
        }
        arguments.putBoolean(CarrierConfigInstrumentation.ARG_INFLATE_SIGNAL,
                isInflateSignalStrengthEnabled());
        arguments.putBoolean(CarrierConfigInstrumentation.ARG_FORCE_LTE_PLUS,
                isForceLtePlusAggregationEnabled());
        arguments.putBoolean(CarrierConfigInstrumentation.ARG_HONEST_NET_SIGNAL,
                isHonestNetworkAndSignalEnabled());
        return runInstrumentation(arguments);
    }

    static String clearAll(int subId) throws Exception {
        if ((android.os.Process.myUid() == 0 || android.os.Process.myUid() == 2000)
                && !TelephonyBridge.isSamsungFirmware()) {
            try {
                return clearDirectBinder(subId, true);
            } catch (Throwable ignored) {
            }
        }
        return runForSubscription(CarrierConfigInstrumentation.ACTION_CLEAR_ALL, subId);
    }

    private static String applyDirectBinder(int subId, String countryIso, String carrierName,
            boolean overrideCarrierName, boolean inflateSignalStrength,
            boolean forceLtePlusAggregation, boolean honestNetworkAndSignal) throws Exception {
        String iso = countryIso == null ? "" : countryIso.trim().toLowerCase(java.util.Locale.ROOT);
        boolean hasCountry = !iso.isEmpty() && !"-".equals(iso);
        if (hasCountry && !iso.matches("[a-z]{2}")) {
            throw new IllegalArgumentException("Country ISO must be two letters");
        }
        android.os.PersistableBundle values = new android.os.PersistableBundle();
        if (hasCountry) {
            values.putString("sim_country_iso_override_string", iso);
            if (overrideCarrierName) {
                String name = carrierName == null ? "" : carrierName.trim();
                if (name.isEmpty()) {
                    throw new IllegalArgumentException("Carrier name must not be empty");
                }
                values.putBoolean("carrier_name_override_bool", true);
                values.putString("carrier_name_string", name);
                values.putString("carrier_config_version_string", ":3");
                try {
                    TelephonyBridge.restoreDisplayName(subId, name, 2);
                } catch (Throwable ignored) {
                }
            } else {
                values.putBoolean("carrier_name_override_bool", false);
            }
        }
        populateAospTweaks(values, inflateSignalStrength, forceLtePlusAggregation,
                honestNetworkAndSignal);
        // Replace the override bundle atomically without flashing an empty null config first.
        // In AOSP CarrierConfigLoader, passing a non-null PersistableBundle replaces the previous
        // override bundle completely; flashing null first triggered redundant ACTION_CARRIER_CONFIG_CHANGED
        // broadcasts that raced on Pixel Android 15/16 and dropped 5-bar / honest-network keys.
        if (values.isEmpty()) {
            try {
                invokeDirectCarrierConfig(subId, null, true);
            } catch (Throwable ignored) {
            }
            invokeDirectCarrierConfig(subId, null, false);
        } else {
            boolean persistentOk = false;
            if (!TelephonyBridge.isSamsungOneUi()) {
                try {
                    invokeDirectCarrierConfig(subId, values, true);
                    persistentOk = true;
                } catch (Throwable ignored) {
                }
            }
            try {
                invokeDirectCarrierConfig(subId, values, false);
            } catch (Throwable transientErr) {
                if (!persistentOk) {
                    throw transientErr;
                }
            }
        }
        return "App country: wrote CarrierConfig override via direct ICarrierConfigLoader"
                + "\nsubId=" + subId
                + (hasCountry ? ", ISO=" + iso : ", standalone CarrierConfig tweaks")
                + (hasCountry && overrideCarrierName ? ", displayName=" + carrierName : "")
                + " [honestNetSignal=" + honestNetworkAndSignal
                + (!TelephonyBridge.isSamsungOneUi()
                ? ", inflate5Bars=" + inflateSignalStrength + ", forceLtePlus=" + forceLtePlusAggregation
                : "")
                + "]";
    }

    private static String clearDirectBinder(int subId, boolean persistent) throws Exception {
        invokeDirectCarrierConfig(subId, null, persistent);
        return persistent
                ? "Cleared this subscription's transient and persistent CarrierConfig test overrides"
                : "App country: cleared the transient CarrierConfig override";
    }

    private static void invokeDirectCarrierConfig(int subId, android.os.PersistableBundle values,
            boolean persistent) throws Exception {
        Object loader = service("carrier_config", "com.android.internal.telephony.ICarrierConfigLoader");
        Class<?> iface = Class.forName("com.android.internal.telephony.ICarrierConfigLoader");
        try {
            Method m = iface.getMethod("overrideConfig", int.class,
                    android.os.PersistableBundle.class, boolean.class);
            invoke(m, loader, subId, values, persistent);
        } catch (NoSuchMethodException fallback) {
            Method m = iface.getMethod("overrideConfig", int.class,
                    android.os.PersistableBundle.class);
            invoke(m, loader, subId, values);
        }
    }

    private static String runForSubscription(String action, int subId) throws Exception {
        requireValidSubId(subId);
        Bundle arguments = new Bundle();
        arguments.putString(CarrierConfigInstrumentation.ARG_ACTION, action);
        arguments.putInt(CarrierConfigInstrumentation.ARG_SUB_ID, subId);
        return runInstrumentation(arguments);
    }

    /**
     * Uses Android's command host for instrumentation lifecycle and delegates phone permissions
     * directly from the shell. Its automation Binder remains unconnected, so other automation
     * services retain their accessibility connection.
     *
     * <p>The shell permission delegate requires an active instrumentation with the command host's
     * non-null automation Binder, but does not require that Binder to register an accessibility
     * service. {@code --no-restart} also prevents ActivityManager from force-stopping the separate
     * UI process while starting or finishing this operation.</p>
     */
    private static synchronized String runInstrumentation(Bundle arguments) throws Exception {
        java.lang.Process process = null;
        try {
            // Android 15+ finishes only its own delegation. Older frameworks may clear any
            // delegate when instrumentation ends, so reject an existing one before starting.
            // This read-only preflight is not atomic with another tool starting a delegation.
            PermissionHandshake.ensureLegacyDelegationAvailable(Build.VERSION.SDK_INT,
                    CarrierConfigBridge::readDelegatedPermissions);
            Bundle runArguments = new Bundle(arguments);
            String token = UUID.randomUUID().toString();
            runArguments.putString(PermissionHandshake.ARG_TOKEN, token);
            PermissionHandshake handshake = new PermissionHandshake(token,
                    CarrierConfigBridge::delegatePermissions);
            process = new ProcessBuilder(buildCommand(runArguments))
                    .redirectErrorStream(true)
                    .start();
            StreamDrain drain = new StreamDrain(process.getInputStream(), handshake);
            Thread reader = new Thread(drain, "carrier-config-instrumentation-output");
            reader.setDaemon(true);
            reader.start();

            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                reader.join(TimeUnit.SECONDS.toMillis(1));
                handshake.throwIfFailed();
                throw new IllegalStateException("CarrierConfig instrumentation timed out after "
                        + TIMEOUT_SECONDS + " seconds");
            }
            reader.join(TimeUnit.SECONDS.toMillis(1));
            handshake.throwIfFailed();
            return parseInstrumentationOutput(drain.text(), process.exitValue());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("CarrierConfig instrumentation was interrupted",
                    interrupted);
        } finally {
            if (process != null) {
                process.destroy();
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static List<String> readDelegatedPermissions() throws Exception {
        Object activity = service("activity", "android.app.IActivityManager");
        Method getter = Class.forName("android.app.IActivityManager")
                .getMethod("getDelegatedShellPermissions");
        return (List<String>) invoke(getter, activity);
    }

    private static void delegatePermissions(int uid) throws Exception {
        Object packages = service("package", "android.content.pm.IPackageManager");
        Method getPackages = Class.forName("android.content.pm.IPackageManager")
                .getMethod("getPackagesForUid", int.class);
        String[] names = (String[]) invoke(getPackages, packages, uid);
        if (names == null || !Arrays.asList(names).contains(BuildConfig.APPLICATION_ID)) {
            throw new SecurityException("Permission request UID does not belong to this app");
        }
        Object activity = service("activity", "android.app.IActivityManager");
        Method delegate = Class.forName("android.app.IActivityManager").getMethod(
                "startDelegateShellPermissionIdentity", int.class, String[].class);
        invoke(delegate, activity, uid, new String[] {
                Manifest.permission.MODIFY_PHONE_STATE, Manifest.permission.READ_PHONE_STATE});
        // Android 15+ normal finish revokes only its own delegation; older versions require the
        // pre-start guard above. Never call the global stop API and revoke another tool's identity.
    }

    private static Object service(String name, String interfaceName) throws Exception {
        IBinder binder = (IBinder) Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class).invoke(null, name);
        if (binder == null) throw new IllegalStateException(name + " service is unavailable");
        return Class.forName(interfaceName + "$Stub").getMethod("asInterface", IBinder.class)
                .invoke(null, binder);
    }

    private static Object invoke(Method method, Object target, Object... arguments) throws Exception {
        try {
            return method.invoke(target, arguments);
        } catch (InvocationTargetException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw new RuntimeException(cause);
        }
    }

    private static List<String> buildCommand(Bundle arguments) {
        List<String> command = new ArrayList<>();
        Collections.addAll(command,
                AM_PATH,
                "instrument",
                "-w",
                "-r",
                "--no-restart",
                "--no-hidden-api-checks",
                "--user",
                "current");

        List<String> keys = new ArrayList<>(arguments.keySet());
        Collections.sort(keys);
        for (String key : keys) {
            Object value = arguments.get(key);
            if (value == null) {
                continue;
            }
            command.add("-e");
            command.add(key);
            command.add(String.valueOf(value));
        }
        command.add(BuildConfig.APPLICATION_ID + "/" + INSTRUMENTATION_CLASS);
        return command;
    }

    static String parseInstrumentationOutput(String output, int exitCode) {
        String encodedError = resultValue(
                output, CarrierConfigInstrumentation.RESULT_ERROR_BASE64);
        if (encodedError != null) {
            throw new IllegalStateException(decode(encodedError));
        }

        String encodedMessage = resultValue(
                output, CarrierConfigInstrumentation.RESULT_MESSAGE_BASE64);
        Integer resultCode = instrumentationCode(output);
        if (exitCode != 0 || resultCode == null || resultCode != Activity.RESULT_OK
                || encodedMessage == null) {
            throw new IllegalStateException("CarrierConfig instrumentation failed: exit="
                    + exitCode + ", code=" + resultCode + ", output=" + compact(output));
        }
        return decode(encodedMessage);
    }

    private static String resultValue(String output, String key) {
        String prefix = RESULT_PREFIX + key + "=";
        for (String line : lines(output)) {
            if (line.startsWith(prefix)) {
                return line.substring(prefix.length()).trim();
            }
        }
        return null;
    }

    private static Integer instrumentationCode(String output) {
        for (String line : lines(output)) {
            if (!line.startsWith(CODE_PREFIX)) {
                continue;
            }
            try {
                return Integer.valueOf(line.substring(CODE_PREFIX.length()).trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String decode(String encoded) {
        try {
            return new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalStateException("CarrierConfig instrumentation returned invalid data",
                    invalid);
        }
    }

    private static String compact(String output) {
        String normalized = output == null ? "" : output.replaceAll("\\s+", " ").trim();
        return normalized.length() <= 500 ? normalized : normalized.substring(0, 500);
    }

    private static String[] lines(String output) {
        return output == null ? new String[0] : output.split("\\R");
    }

    private static void requireValidSubId(int subId) {
        if (subId < 0) {
            throw new IllegalArgumentException("Invalid subId: " + subId);
        }
    }

    private static final class StreamDrain implements Runnable {
        private final InputStream source;
        private final StringBuilder sink = new StringBuilder();
        private final PermissionHandshake handshake;
        private final StringBuilder line = new StringBuilder();

        StreamDrain(InputStream source, PermissionHandshake handshake) {
            this.source = source;
            this.handshake = handshake;
        }

        @Override
        public void run() {
            char[] buffer = new char[512];
            try (Reader reader = new InputStreamReader(source, StandardCharsets.UTF_8)) {
                int read;
                while ((read = reader.read(buffer)) != -1) {
                    for (int i = 0; i < read; i++) {
                        char character = buffer[i];
                        if (character == '\n') {
                            handshake.acceptLine(line.toString());
                            line.setLength(0);
                        } else if (character != '\r' && line.length() < MAX_OUTPUT_CHARS) {
                            line.append(character);
                        }
                    }
                    synchronized (sink) {
                        int remaining = MAX_OUTPUT_CHARS - sink.length();
                        if (remaining > 0) {
                            sink.append(buffer, 0, Math.min(read, remaining));
                        }
                    }
                }
            } catch (Throwable ignored) {
                // The process owns the stream; output received before it closed is still useful.
            }
        }

        String text() {
            synchronized (sink) {
                return sink.toString();
            }
        }
    }
}
