package com.riteldevelopment.carriertestoverride.xposed;

import java.lang.reflect.Method;
import java.util.Locale;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Optional surgical LSPosed hook scoped ONLY to {@code com.android.phone}.
 *
 * <p>On Android 12-17 stock user builds, {@code TelephonyManager.getNetworkCountryIso()} ignores
 * {@code gsm.operator.iso-country} and instead queries
 * {@code PhoneInterfaceManager.getNetworkCountryIsoForPhone(phoneId) -> LocaleTracker.getCurrentCountry()},
 * which stays locked to the physical tower's MCC in RAM.
 *
 * <p>By hooking ONLY {@code PhoneInterfaceManager.getNetworkCountryIsoForPhone} (and never
 * {@code LocaleTracker}, {@code ServiceStateTracker}, RIL, or IMS), all apps across the OS receive
 * the spoofed network country ISO while LTE, 5G, VoLTE, VoWiFi, emergency routing, and Wi-Fi
 * regulatory logic stay 100% untouched.
 *
 * <p>Instant on/off with zero reboot or XSharedPreferences: overrides ONLY when
 * {@code gsm.operator.numeric} matches {@code gsm.sim.operator.numeric} for that slot (i.e. while
 * Country IMS's experimental Root network-operator spoof is active).
 */
public final class CountryImsXposedHook implements IXposedHookLoadPackage {
    private static final String TAG = "CountryIMS-LSPosed";
    private static volatile Method sGetPropMethod;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || !"com.android.phone".equals(lpparam.packageName)) {
            return;
        }
        try {
            Class<?> pimClass = XposedHelpers.findClassIfExists(
                    "com.android.phone.PhoneInterfaceManager",
                    lpparam.classLoader
            );
            if (pimClass == null) {
                XposedBridge.log(TAG + ": PhoneInterfaceManager class not found");
                return;
            }
            XposedBridge.hookAllMethods(pimClass, "getNetworkCountryIsoForPhone", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        int slot = resolveSlotIndex(param.args);
                        String simNum = readSlotProp("gsm.sim.operator.numeric", slot);
                        String netNum = readSlotProp("gsm.operator.numeric", slot);
                        if (simNum.length() < 5 || !simNum.equals(netNum)) {
                            return;
                        }

                        Object rawResult = param.getResult();
                        String origIso = rawResult instanceof String
                                ? ((String) rawResult).trim().toLowerCase(Locale.ROOT)
                                : "";

                        String netIso = readSlotProp("gsm.operator.iso-country", slot).toLowerCase(Locale.ROOT);
                        String simIso = readSlotProp("gsm.sim.operator.iso-country", slot).toLowerCase(Locale.ROOT);

                        String targetIso = "";
                        if (isValidIso(netIso) && !netIso.equals(origIso)) {
                            targetIso = netIso;
                        } else if (isValidIso(simIso) && !simIso.equals(origIso)) {
                            targetIso = simIso;
                        } else if (isValidIso(netIso)) {
                            targetIso = netIso;
                        }

                        if (!targetIso.isEmpty() && !targetIso.equals(origIso)) {
                            param.setResult(targetIso);
                        }
                    } catch (Throwable ignored) {
                        // Never interfere with com.android.phone stability.
                    }
                }
            });
            XposedBridge.log(TAG + ": hooked PhoneInterfaceManager.getNetworkCountryIsoForPhone");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook setup failed");
            XposedBridge.log(t);
        }
    }

    private static int resolveSlotIndex(Object[] args) {
        if (args != null && args.length > 0 && args[0] instanceof Integer) {
            int raw = (Integer) args[0];
            if (raw >= 0 && raw <= 3) {
                return raw;
            }
        }
        return 0;
    }

    private static boolean isValidIso(String iso) {
        return iso != null
                && iso.length() == 2
                && iso.charAt(0) >= 'a' && iso.charAt(0) <= 'z'
                && iso.charAt(1) >= 'a' && iso.charAt(1) <= 'z';
    }

    private static String readSlotProp(String key, int slot) {
        String raw = readSystemProp(key);
        if (raw.isEmpty()) {
            return "";
        }
        String[] parts = raw.split(",", -1);
        if (slot >= 0 && slot < parts.length) {
            String candidate = parts[slot].trim();
            if (!candidate.isEmpty()) {
                return candidate;
            }
        }
        return parts.length > 0 ? parts[0].trim() : "";
    }

    private static String readSystemProp(String key) {
        try {
            Method m = sGetPropMethod;
            if (m == null) {
                Class<?> sp = Class.forName("android.os.SystemProperties");
                m = sp.getMethod("get", String.class, String.class);
                sGetPropMethod = m;
            }
            Object value = m.invoke(null, key, "");
            return value instanceof String ? ((String) value).trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }
}
