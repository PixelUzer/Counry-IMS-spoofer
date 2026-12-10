package com.riteldevelopment.carriertestoverride.xposed;

import android.app.Application;
import android.content.ContentResolver;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import java.lang.reflect.Method;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Optional surgical LSPosed hook scoped ONLY to {@code com.android.phone} and
 * {@code com.android.systemui} (never touching Google Wallet, Play Services, or banking apps).
 *
 * <ol>
 *   <li><b>{@code com.android.phone}</b>:
 *     <ul>
 *       <li>Intercepts {@code SystemProperties.set} for {@code gsm.operator.numeric},
 *           {@code gsm.operator.iso-country}, and {@code gsm.operator.alpha} so
 *           {@code ServiceStateTracker.pollStateDone()} cannot overwrite the spoofed values back to
 *           the real tower MCC/MNC (e.g. {@code 25002}) during cell handovers or RRC transitions.</li>
 *       <li>Hooks {@code PhoneInterfaceManager.getNetworkCountryIsoForPhone} so all apps (including
 *           AIDA64) always see the spoofed network country ISO while the experimental Root
 *           network-operator spoof is active — without touching {@code LocaleTracker}, RIL, IMS,
 *           LTE, 5G, VoLTE, or VoWiFi.</li>
 *     </ul>
 *   </li>
 *   <li><b>{@code com.android.systemui}</b>: When the user enables the dedicated sub-toggle
 *       ({@code Settings.Global["cims_custom_rat_icons"] == 1}), remaps legacy status-bar RAT icons:
 *       {@code G -> 2G}, {@code E -> 2G+}, {@code 3G -> 3G}, {@code H -> 3G}, {@code H+ -> 3G+},
 *       and forces {@code config_hspa_data_distinguishable = true} so HSPA+ reliably shows {@code 3G+}.</li>
 * </ol>
 */
public final class CountryImsXposedHook implements IXposedHookLoadPackage {
    private static final String TAG = "CountryIMS-LSPosed";
    public static final String SETTING_CUSTOM_RAT_ICONS = "cims_custom_rat_icons";
    public static final String SETTING_SPOOF_NET_OP_ROOT = "cims_spoof_net_op_root";

    private static volatile Method sGetPropMethod;
    private static volatile Method sSetPropMethod;
    private static final ThreadLocal<Boolean> sInPropHook = new ThreadLocal<Boolean>() {
        @Override
        protected Boolean initialValue() {
            return Boolean.FALSE;
        }
    };

    // Phone process experimental network-operator spoof state:
    // -1 = not yet read from Settings.Global, 0 = disabled, 1 = enabled.
    private static volatile int sPhoneNetOpSpoofSetting = -1;
    private static volatile boolean sPhoneNetOpSpoofLatched = false;
    private static final AtomicBoolean sPhoneObserverInstalled = new AtomicBoolean(false);
    private static volatile ContentResolver sPhoneContentResolver;

    // SystemUI custom RAT icon state (updated live via ContentObserver on Settings.Global)
    private static volatile boolean sCustomRatIconsEnabled = false;
    private static final AtomicBoolean sSystemUiObserverInstalled = new AtomicBoolean(false);
    private static volatile boolean sIdsResolved = false;
    private static volatile int sIdG = 0;
    private static volatile int sIdE = 0;
    private static volatile int sId3G = 0;
    private static volatile int sIdH = 0;
    private static volatile int sIdHPlus = 0;
    private static volatile int sIdHspaDistinguishable = 0;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || lpparam.packageName == null) {
            return;
        }
        if ("com.android.phone".equals(lpparam.packageName)) {
            hookPhoneProcess(lpparam);
        } else if ("com.android.systemui".equals(lpparam.packageName)) {
            hookSystemUiProcess(lpparam);
        }
    }

    private static void hookPhoneProcess(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            // 1. Observe Settings.Global["cims_spoof_net_op_root"] inside com.android.phone
            XposedHelpers.findAndHookMethod(
                    Application.class,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!(param.thisObject instanceof Application)) return;
                                installPhoneSettingsObserver((Application) param.thisObject);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
            );

            // 2. Intercept SystemProperties.set inside com.android.phone so ServiceStateTracker
            // cannot overwrite gsm.operator.numeric / iso-country / alpha back to real tower values
            // (e.g. 25002 / ru) during cell tower handovers.
            Class<?> spClass = XposedHelpers.findClassIfExists(
                    "android.os.SystemProperties",
                    lpparam.classLoader
            );
            if (spClass != null) {
                XposedBridge.hookAllMethods(spClass, "set", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (Boolean.TRUE.equals(sInPropHook.get())) {
                            return;
                        }
                        if (param.args == null || param.args.length < 2) {
                            return;
                        }
                        if (!(param.args[0] instanceof String) || !(param.args[1] instanceof String)) {
                            return;
                        }
                        String key = (String) param.args[0];
                        boolean isNumeric = "gsm.operator.numeric".equals(key);
                        boolean isIso = !isNumeric && "gsm.operator.iso-country".equals(key);
                        boolean isAlpha = !isNumeric && !isIso && "gsm.operator.alpha".equals(key);
                        if (!isNumeric && !isIso && !isAlpha) {
                            return;
                        }

                        sInPropHook.set(Boolean.TRUE);
                        try {
                            if (!isPhoneNetOpSpoofEnabled()) {
                                return;
                            }
                            String incomingVal = (String) param.args[1];
                            String simKey = isNumeric
                                    ? "gsm.sim.operator.numeric"
                                    : (isIso ? "gsm.sim.operator.iso-country" : "gsm.sim.operator.alpha");
                            String simVal = readSystemProp(simKey);
                            if (simVal.isEmpty()) {
                                return;
                            }
                            String merged = rewriteOperatorPropWithSimDisguise(
                                    incomingVal,
                                    simVal,
                                    isNumeric,
                                    isIso
                            );
                            if (!merged.isEmpty() && !merged.equals(incomingVal)) {
                                param.args[1] = merged;
                            }
                        } catch (Throwable ignored) {
                        } finally {
                            sInPropHook.set(Boolean.FALSE);
                        }
                    }
                });
                XposedBridge.log(TAG + ": hooked SystemProperties.set in com.android.phone");
            }

            // 3. Hook PhoneInterfaceManager.getNetworkCountryIsoForPhone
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
                        if (!isValidMccMnc(simNum)) {
                            return;
                        }
                        if (!isPhoneNetOpSpoofEnabled()) {
                            return;
                        }

                        // Self-heal gsm.operator.* directly inside com.android.phone (radio UID 1001)
                        // if any property drifted prior to the SystemProperties.set hook latching.
                        healPhoneNetworkOperatorPropsInProcess();

                        Object rawResult = param.getResult();
                        String origIso = rawResult instanceof String
                                ? ((String) rawResult).trim().toLowerCase(Locale.ROOT)
                                : "";

                        String simIso = readSlotProp("gsm.sim.operator.iso-country", slot).toLowerCase(Locale.ROOT);
                        String netIso = readSlotProp("gsm.operator.iso-country", slot).toLowerCase(Locale.ROOT);

                        String targetIso = "";
                        if (isValidIso(simIso) && !simIso.equals(origIso)) {
                            targetIso = simIso;
                        } else if (isValidIso(netIso) && !netIso.equals(origIso)) {
                            targetIso = netIso;
                        } else if (isValidIso(simIso)) {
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
            XposedBridge.log(TAG + ": phone hook setup failed");
            XposedBridge.log(t);
        }
    }

    private static void installPhoneSettingsObserver(Application app) {
        if (!sPhoneObserverInstalled.compareAndSet(false, true)) {
            return;
        }
        try {
            final ContentResolver cr = app.getContentResolver();
            if (cr == null) return;
            sPhoneContentResolver = cr;
            refreshPhoneNetOpSpoofSetting(cr);
            Uri uri = Settings.Global.getUriFor(SETTING_SPOOF_NET_OP_ROOT);
            cr.registerContentObserver(uri, false, new ContentObserver(new Handler(Looper.getMainLooper())) {
                @Override
                public void onChange(boolean selfChange) {
                    refreshPhoneNetOpSpoofSetting(cr);
                }
            });
            XposedBridge.log(TAG + ": com.android.phone net-op spoof observer active (setting=" + sPhoneNetOpSpoofSetting + ")");
        } catch (Throwable t) {
            sPhoneObserverInstalled.set(false);
            XposedBridge.log(t);
        }
    }

    private static void refreshPhoneNetOpSpoofSetting(ContentResolver cr) {
        try {
            int val = Settings.Global.getInt(cr, SETTING_SPOOF_NET_OP_ROOT, -1);
            sPhoneNetOpSpoofSetting = val;
            if (val == 1) {
                sPhoneNetOpSpoofLatched = true;
                healPhoneNetworkOperatorPropsInProcess();
            } else if (val == 0) {
                sPhoneNetOpSpoofLatched = false;
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Determines whether the experimental Root network-operator spoof is currently enabled.
     * Uses {@code Settings.Global["cims_spoof_net_op_root"]} when available, and also latches
     * {@code true} whenever {@code gsm.operator.numeric} was synced to {@code gsm.sim.operator.numeric}
     * by {@code resetprop -n}, so a cell tower handover cannot disable the hook by overwriting
     * {@code gsm.operator.numeric} back to {@code 25002}.
     */
    private static boolean isPhoneNetOpSpoofEnabled() {
        int setting = sPhoneNetOpSpoofSetting;
        if (setting == -1) {
            ContentResolver cr = sPhoneContentResolver;
            if (cr != null) {
                try {
                    setting = Settings.Global.getInt(cr, SETTING_SPOOF_NET_OP_ROOT, -1);
                    sPhoneNetOpSpoofSetting = setting;
                } catch (Throwable ignored) {
                }
            }
        }
        if (setting == 0) {
            sPhoneNetOpSpoofLatched = false;
            return false;
        }
        if (setting == 1 || sPhoneNetOpSpoofLatched) {
            sPhoneNetOpSpoofLatched = true;
            return true;
        }
        // Fallback before Settings.Global is first written: check if any slot currently has
        // gsm.sim.operator.numeric == gsm.operator.numeric. Once matched, latch in memory.
        for (int slot = 0; slot <= 1; slot++) {
            String simNum = readSlotProp("gsm.sim.operator.numeric", slot);
            String netNum = readSlotProp("gsm.operator.numeric", slot);
            if (isValidMccMnc(simNum) && simNum.equals(netNum)) {
                sPhoneNetOpSpoofLatched = true;
                return true;
            }
        }
        return false;
    }

    /**
     * Directly heals {@code gsm.operator.numeric}, {@code gsm.operator.iso-country}, and
     * {@code gsm.operator.alpha} inside {@code com.android.phone} (which runs as UID 1001 {@code radio}
     * and has native SELinux write permission to {@code gsm.operator.*}).
     */
    private static void healPhoneNetworkOperatorPropsInProcess() {
        if (Boolean.TRUE.equals(sInPropHook.get())) {
            return;
        }
        sInPropHook.set(Boolean.TRUE);
        try {
            String simNumRaw = readSystemProp("gsm.sim.operator.numeric");
            String netNumRaw = readSystemProp("gsm.operator.numeric");
            if (!simNumRaw.isEmpty()) {
                String targetNum = rewriteOperatorPropWithSimDisguise(netNumRaw, simNumRaw, true, false);
                if (!targetNum.isEmpty() && !targetNum.equals(netNumRaw)) {
                    writeSystemProp("gsm.operator.numeric", targetNum);
                }
            }

            String simIsoRaw = readSystemProp("gsm.sim.operator.iso-country");
            String netIsoRaw = readSystemProp("gsm.operator.iso-country");
            if (!simIsoRaw.isEmpty()) {
                String targetIso = rewriteOperatorPropWithSimDisguise(netIsoRaw, simIsoRaw, false, true);
                if (!targetIso.isEmpty() && !targetIso.equals(netIsoRaw)) {
                    writeSystemProp("gsm.operator.iso-country", targetIso);
                }
            }

            String simAlphaRaw = readSystemProp("gsm.sim.operator.alpha");
            String netAlphaRaw = readSystemProp("gsm.operator.alpha");
            if (!simAlphaRaw.isEmpty()) {
                String targetAlpha = rewriteOperatorPropWithSimDisguise(netAlphaRaw, simAlphaRaw, false, false);
                if (!targetAlpha.isEmpty() && !targetAlpha.equals(netAlphaRaw)) {
                    writeSystemProp("gsm.operator.alpha", targetAlpha);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            sInPropHook.set(Boolean.FALSE);
        }
    }

    private static String rewriteOperatorPropWithSimDisguise(
            String incomingNetRaw,
            String simRaw,
            boolean validateNumeric,
            boolean validateIso
    ) {
        String[] simParts = simRaw.split(",", -1);
        String[] netParts = (incomingNetRaw != null && !incomingNetRaw.isEmpty())
                ? incomingNetRaw.split(",", -1)
                : new String[0];
        int count = Math.max(simParts.length, netParts.length);
        if (count <= 0) {
            return incomingNetRaw != null ? incomingNetRaw : "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < count; i++) {
            if (i > 0) sb.append(',');
            String simToken = i < simParts.length ? simParts[i].trim() : "";
            if (simToken.isEmpty() && simParts.length > 0) {
                simToken = simParts[0].trim();
            }
            String netToken = i < netParts.length ? netParts[i].trim() : "";
            boolean useSim;
            if (validateNumeric) {
                useSim = isValidMccMnc(simToken);
            } else if (validateIso) {
                simToken = simToken.toLowerCase(Locale.ROOT);
                useSim = isValidIso(simToken);
            } else {
                useSim = !simToken.isEmpty();
            }
            sb.append(useSim ? simToken : netToken);
        }
        return sb.toString();
    }

    private static void hookSystemUiProcess(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            // Observe Settings.Global["cims_custom_rat_icons"] live inside SystemUI so the
            // sub-toggle takes effect immediately without rebooting.
            XposedHelpers.findAndHookMethod(
                    Application.class,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!(param.thisObject instanceof Application)) return;
                                Application app = (Application) param.thisObject;
                                installSystemUiSettingsObserver(app);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
            );

            XC_MethodHook drawableHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!sCustomRatIconsEnabled) return;
                    if (param.args == null || param.args.length == 0 || !(param.args[0] instanceof Integer)) {
                        return;
                    }
                    int resId = (Integer) param.args[0];
                    if (resId <= 0) return;
                    if (!(param.thisObject instanceof Resources)) return;
                    Resources res = (Resources) param.thisObject;

                    ensureSystemUiIdsResolved(res);
                    if (!sIdsResolved) return;

                    if (resId == sIdG && sIdG != 0) {
                        param.setResult(new StatusBarNetworkTextDrawable(res, "2G", false));
                    } else if (resId == sIdE && sIdE != 0) {
                        param.setResult(new StatusBarNetworkTextDrawable(res, "2G", true));
                    } else if (resId == sIdH && sIdH != 0) {
                        if (sId3G != 0) {
                            param.args[0] = sId3G;
                        } else {
                            param.setResult(new StatusBarNetworkTextDrawable(res, "3G", false));
                        }
                    } else if (resId == sIdHPlus && sIdHPlus != 0) {
                        param.setResult(new StatusBarNetworkTextDrawable(res, "3G", true));
                    }
                }
            };

            XposedBridge.hookAllMethods(Resources.class, "getDrawable", drawableHook);
            XposedBridge.hookAllMethods(Resources.class, "getDrawableForDensity", drawableHook);

            XposedBridge.hookAllMethods(Resources.class, "getBoolean", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!sCustomRatIconsEnabled) return;
                    if (param.args == null || param.args.length == 0 || !(param.args[0] instanceof Integer)) {
                        return;
                    }
                    int resId = (Integer) param.args[0];
                    if (resId <= 0 || !(param.thisObject instanceof Resources)) return;
                    Resources res = (Resources) param.thisObject;
                    ensureSystemUiIdsResolved(res);
                    if (sIdHspaDistinguishable != 0 && resId == sIdHspaDistinguishable) {
                        param.setResult(Boolean.TRUE);
                    }
                }
            });

            XposedBridge.log(TAG + ": hooked SystemUI status-bar RAT icons (2G/2G+/3G/3G+)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": SystemUI hook setup failed");
            XposedBridge.log(t);
        }
    }

    private static void installSystemUiSettingsObserver(Application app) {
        if (!sSystemUiObserverInstalled.compareAndSet(false, true)) {
            return;
        }
        try {
            Resources appRes = app.getResources();
            if (appRes != null) {
                ensureSystemUiIdsResolved(appRes);
            }
            final ContentResolver cr = app.getContentResolver();
            if (cr == null) return;
            sCustomRatIconsEnabled = Settings.Global.getInt(cr, SETTING_CUSTOM_RAT_ICONS, 0) == 1;
            Uri uri = Settings.Global.getUriFor(SETTING_CUSTOM_RAT_ICONS);
            cr.registerContentObserver(uri, false, new ContentObserver(new Handler(Looper.getMainLooper())) {
                @Override
                public void onChange(boolean selfChange) {
                    try {
                        sCustomRatIconsEnabled = Settings.Global.getInt(cr, SETTING_CUSTOM_RAT_ICONS, 0) == 1;
                    } catch (Throwable ignored) {
                    }
                }
            });
            XposedBridge.log(TAG + ": SystemUI custom RAT icon observer active (enabled=" + sCustomRatIconsEnabled + ")");
        } catch (Throwable t) {
            sSystemUiObserverInstalled.set(false);
            XposedBridge.log(t);
        }
    }

    private static void ensureSystemUiIdsResolved(Resources res) {
        if (sIdsResolved) return;
        try {
            int idG = res.getIdentifier("ic_g_mobiledata", "drawable", "com.android.systemui");
            int idE = res.getIdentifier("ic_e_mobiledata", "drawable", "com.android.systemui");
            int id3G = res.getIdentifier("ic_3g_mobiledata", "drawable", "com.android.systemui");
            int idH = res.getIdentifier("ic_h_mobiledata", "drawable", "com.android.systemui");
            int idHPlus = res.getIdentifier("ic_h_plus_mobiledata", "drawable", "com.android.systemui");
            int idHspaBool = res.getIdentifier("config_hspa_data_distinguishable", "bool", "com.android.systemui");
            if (idG != 0 || idE != 0 || idH != 0 || idHPlus != 0) {
                sIdG = idG;
                sIdE = idE;
                sId3G = id3G;
                sIdH = idH;
                sIdHPlus = idHPlus;
                sIdHspaDistinguishable = idHspaBool;
                sIdsResolved = true;
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Crisp, theme-tintable status-bar icon drawable that matches Pixel AOSP mobile data icons
     * (17dp height, bold condensed sans-serif, superscript '+' like native LTE+/5G+).
     */
    private static final class StatusBarNetworkTextDrawable extends Drawable {
        private final float mDensity;
        private final String mBaseLabel;
        private final boolean mHasPlus;
        private final Paint mMainPaint;
        private final Paint mPlusPaint;
        private final int mIntrinsicWidth;
        private final int mIntrinsicHeight;
        private ColorStateList mTintList;
        private int mTintColor = 0xFFFFFFFF;
        private int mAlpha = 255;
        private ColorFilter mColorFilter;

        StatusBarNetworkTextDrawable(Resources res, String baseLabel, boolean hasPlus) {
            this(res.getDisplayMetrics().density, baseLabel, hasPlus);
        }

        private StatusBarNetworkTextDrawable(float density, String baseLabel, boolean hasPlus) {
            mDensity = density > 0f ? density : 3f;
            mBaseLabel = baseLabel;
            mHasPlus = hasPlus;

            Typeface tf = Typeface.create("sans-serif-condensed", Typeface.BOLD);
            mMainPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
            mMainPaint.setTypeface(tf);
            mMainPaint.setColor(mTintColor);
            mMainPaint.setTextAlign(Paint.Align.LEFT);

            mPlusPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
            mPlusPaint.setTypeface(tf);
            mPlusPaint.setColor(mTintColor);
            mPlusPaint.setTextAlign(Paint.Align.LEFT);

            mIntrinsicHeight = Math.max(1, Math.round(17f * mDensity));
            float mainSize = mIntrinsicHeight * 0.62f;
            float plusSize = mainSize * 0.64f;
            mMainPaint.setTextSize(mainSize);
            mPlusPaint.setTextSize(plusSize);

            float mainW = mMainPaint.measureText(mBaseLabel);
            float plusW = mHasPlus ? mPlusPaint.measureText("+") : 0f;
            float pad = 1.5f * mDensity;
            mIntrinsicWidth = Math.max(
                    Math.round(15f * mDensity),
                    Math.round(mainW + plusW + pad * 2f)
            );
        }

        @Override
        public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            if (bounds.isEmpty()) return;

            int h = bounds.height();
            int w = bounds.width();
            float mainSize = h * 0.62f;
            float plusSize = mainSize * 0.64f;
            mMainPaint.setTextSize(mainSize);
            mPlusPaint.setTextSize(plusSize);

            int tintAlpha = (mTintColor >>> 24) & 0xFF;
            int finalAlpha = (tintAlpha * mAlpha) / 255;

            mMainPaint.setColor(mTintColor);
            mMainPaint.setAlpha(finalAlpha);
            mMainPaint.setColorFilter(mColorFilter);

            mPlusPaint.setColor(mTintColor);
            mPlusPaint.setAlpha(finalAlpha);
            mPlusPaint.setColorFilter(mColorFilter);

            float mainW = mMainPaint.measureText(mBaseLabel);
            float plusW = mHasPlus ? mPlusPaint.measureText("+") : 0f;
            float totalW = mainW + (mHasPlus ? plusW * 0.92f : 0f);
            float startX = bounds.left + (w - totalW) * 0.5f;

            Paint.FontMetrics fm = mMainPaint.getFontMetrics();
            float baselineY = bounds.top + h * 0.5f - (fm.ascent + fm.descent) * 0.5f;
            canvas.drawText(mBaseLabel, startX, baselineY, mMainPaint);

            if (mHasPlus) {
                float plusX = startX + mainW - (0.35f * mDensity);
                float plusY = baselineY + fm.ascent * 0.42f;
                canvas.drawText("+", plusX, plusY, mPlusPaint);
            }
        }

        @Override
        public int getIntrinsicWidth() {
            return mIntrinsicWidth;
        }

        @Override
        public int getIntrinsicHeight() {
            return mIntrinsicHeight;
        }

        @Override
        public void setAlpha(int alpha) {
            mAlpha = alpha;
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            mColorFilter = colorFilter;
            invalidateSelf();
        }

        @Override
        public void setTint(int tintColor) {
            mTintList = ColorStateList.valueOf(tintColor);
            mTintColor = tintColor;
            invalidateSelf();
        }

        @Override
        public void setTintList(ColorStateList tint) {
            mTintList = tint;
            updateTintColor();
            invalidateSelf();
        }

        @Override
        public void setTintMode(PorterDuff.Mode tintMode) {
            invalidateSelf();
        }

        @Override
        public boolean isStateful() {
            return (mTintList != null && mTintList.isStateful()) || super.isStateful();
        }

        @Override
        protected boolean onStateChange(int[] state) {
            if (mTintList != null) {
                int before = mTintColor;
                updateTintColor();
                if (before != mTintColor) {
                    invalidateSelf();
                    return true;
                }
            }
            return false;
        }

        private void updateTintColor() {
            if (mTintList != null) {
                mTintColor = mTintList.getColorForState(getState(), mTintList.getDefaultColor());
            } else {
                mTintColor = 0xFFFFFFFF;
            }
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }

        @Override
        public ConstantState getConstantState() {
            return new ConstantState() {
                @Override
                public Drawable newDrawable() {
                    StatusBarNetworkTextDrawable copy =
                            new StatusBarNetworkTextDrawable(mDensity, mBaseLabel, mHasPlus);
                    copy.mTintList = mTintList;
                    copy.mTintColor = mTintColor;
                    copy.mAlpha = mAlpha;
                    copy.mColorFilter = mColorFilter;
                    return copy;
                }

                @Override
                public int getChangingConfigurations() {
                    return 0;
                }
            };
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

    private static boolean isValidMccMnc(String num) {
        if (num == null) return false;
        int len = num.length();
        if (len < 5 || len > 6) return false;
        for (int i = 0; i < len; i++) {
            char c = num.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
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

    private static void writeSystemProp(String key, String val) {
        try {
            Method m = sSetPropMethod;
            if (m == null) {
                Class<?> sp = Class.forName("android.os.SystemProperties");
                m = sp.getMethod("set", String.class, String.class);
                sSetPropMethod = m;
            }
            m.invoke(null, key, val);
        } catch (Throwable ignored) {
        }
    }
}
