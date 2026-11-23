package com.riteldevelopment.carriertestoverride;

/**
 * Shell entry point for inspecting and exercising the privileged layers without the UI.
 *
 * <p>Run under {@code app_process} as the shell user, which has the same {@code MODIFY_PHONE_STATE}
 * the Shizuku UserService runs with:</p>
 *
 * <pre>
 * adb shell CLASSPATH=&lt;path-to-base.apk&gt; app_process / \
 *     com.riteldevelopment.carriertestoverride.RuntimeProbe sim-probe
 * </pre>
 *
 * <p>The {@code sim-*} commands take one field at a time so the effect of each on live IMS can be
 * measured separately. That isolated the fake MCC/MNC as the identity used on the next registration;
 * CarrierConfig changes commonly trigger that registration. {@code -} means "pass null".</p>
 */
public final class RuntimeProbe {
    private RuntimeProbe() {
    }

    public static void main(String[] args) {
        try {
            if (args.length > 0) {
                runCommand(args);
                return;
            }
            System.out.println(TelephonyBridge.inspectRuntime());
            System.out.println(CarrierConfigBridge.inspectRuntime());
        } catch (Throwable throwable) {
            throwable.printStackTrace(System.err);
            System.exit(1);
        }
    }

    private static void runCommand(String[] args) throws Exception {
        String command = args[0];
        if ("sim-probe".equals(command) && args.length == 1) {
            // Telephony only. The CarrierConfig probe needs the instrumentation host, which does not
            // exist in an app_process shell, so the default no-arg path cannot be used here.
            System.out.println(TelephonyBridge.inspectRuntime());
            return;
        }
        if ("methods".equals(command) && args.length == 2) {
            System.out.println(TelephonyBridge.listMethods("telephony", args[1]));
            return;
        }
        if ("sim-set".equals(command) && args.length == 5) {
            System.out.println(TelephonyBridge.overrideRaw(Integer.parseInt(args[1]),
                    nullable(args[2]), nullable(args[3]), nullable(args[4])));
            return;
        }
        if ("sim-fast".equals(command) && args.length == 5) {
            System.out.println(new CarrierOverrideUserService().applySimIdentityFast(
                    Integer.parseInt(args[1]), nullable(args[2]), nullable(args[3]), nullable(args[4])));
            return;
        }
        if ("sim-restore".equals(command) && args.length == 4) {
            System.out.println(TelephonyBridge.restoreOriginal(
                    Integer.parseInt(args[1]), nullable(args[2]), nullable(args[3])));
            return;
        }
        if ("sub-methods".equals(command) && args.length == 2) {
            System.out.println(TelephonyBridge.listMethods("sub", args[1]));
            return;
        }
        if ("ims-state".equals(command) && args.length == 2) {
            System.out.println("isImsRegistered(" + args[1] + ")="
                    + TelephonyBridge.isImsRegistered(Integer.parseInt(args[1])));
            return;
        }
        if ("sim-fingerprint".equals(command) && args.length == 2) {
            String fingerprint = TelephonyBridge.readSimFingerprint(Integer.parseInt(args[1]));
            System.out.println("simFingerprint(" + args[1] + ")="
                    + (fingerprint == null ? "<unavailable>" : fingerprint));
            return;
        }
        if ("ims-restart".equals(command) && args.length == 2) {
            System.out.println(TelephonyBridge.restartIms(Integer.parseInt(args[1])));
            return;
        }
        if ("display-read".equals(command) && args.length == 2) {
            String[] captured = TelephonyBridge.readDisplayName(Integer.parseInt(args[1]));
            System.out.println(captured == null
                    ? "displayName: unreadable on this build"
                    : "displayName=" + captured[0] + " source=" + captured[1]);
            return;
        }
        // The repair hatch for a SIM whose name was already overridden before this tool learned to
        // capture it. Nothing in the UI can fix that case: the capture is write-once and would record
        // the overridden name as the original, so the real one has to come from the user.
        if ("display-set".equals(command) && args.length == 4) {
            System.out.println(TelephonyBridge.restoreDisplayName(
                    Integer.parseInt(args[1]), args[2], Integer.parseInt(args[3])));
            return;
        }
        if ("uicc-refresh".equals(command) && args.length == 2) {
            System.out.println(TelephonyBridge.refreshUiccProfile(Integer.parseInt(args[1])));
            return;
        }
        if ("country-apply".equals(command) && args.length == 4) {
            System.out.println(CarrierConfigBridge.applyTransient(
                    Integer.parseInt(args[1]), args[2], args[3], true));
            return;
        }
        if ("country-clear".equals(command) && (args.length == 2 || args.length == 3)) {
            System.out.println(CarrierConfigBridge.clearTransient(
                    Integer.parseInt(args[1]), args.length == 3 ? args[2] : null));
            return;
        }
        if ("country-clear-all".equals(command) && args.length == 2) {
            System.out.println( new CarrierOverrideUserService().clearAllCarrierConfigOverrides(
                    Integer.parseInt(args[1])));
            return;
        }
        if ("apply-full".equals(command) && (args.length == 9 || args.length == 11 || args.length == 12)) {
            if (args.length == 11) {
                CarrierConfigBridge.setAospTweaksState(
                        Boolean.parseBoolean(args[9]),
                        Boolean.parseBoolean(args[10]));
            } else if (args.length == 12) {
                CarrierConfigBridge.setAospTweaksState(
                        Boolean.parseBoolean(args[9]),
                        Boolean.parseBoolean(args[10]),
                        Boolean.parseBoolean(args[11]));
            }
            System.out.println(new CarrierOverrideUserService().applyRegionOverride(
                    Integer.parseInt(args[1]),
                    nullable(args[2]),
                    nullable(args[3]),
                    nullable(args[4]),
                    nullable(args[5]),
                    Boolean.parseBoolean(args[6]),
                    Boolean.parseBoolean(args[7]),
                    Boolean.parseBoolean(args[8])));
            return;
        }
        if ("aosp-tweaks".equals(command) && (args.length == 7 || args.length == 8)) {
            boolean honest = args.length == 8 && Boolean.parseBoolean(args[7]);
            System.out.println(new CarrierOverrideUserService().applyAospCarrierTweaks(
                    Integer.parseInt(args[1]),
                    nullable(args[2]),
                    nullable(args[3]),
                    Boolean.parseBoolean(args[4]),
                    Boolean.parseBoolean(args[5]),
                    Boolean.parseBoolean(args[6]),
                    honest));
            return;
        }
        if ("restore-full".equals(command) && (args.length == 10 || args.length == 12 || args.length == 13)) {
            if (args.length == 12) {
                CarrierConfigBridge.setAospTweaksState(
                        Boolean.parseBoolean(args[10]),
                        Boolean.parseBoolean(args[11]));
            } else if (args.length == 13) {
                CarrierConfigBridge.setAospTweaksState(
                        Boolean.parseBoolean(args[10]),
                        Boolean.parseBoolean(args[11]),
                        Boolean.parseBoolean(args[12]));
            }
            System.out.println(new CarrierOverrideUserService().restoreTransient(
                    Integer.parseInt(args[1]),
                    nullable(args[2]),
                    nullable(args[3]),
                    nullable(args[4]),
                    nullable(args[5]),
                    Integer.parseInt(args[6]),
                    Boolean.parseBoolean(args[7]),
                    Boolean.parseBoolean(args[8]),
                    Boolean.parseBoolean(args[9])));
            return;
        }
        if ("refresh-apps".equals(command) && args.length == 4) {
            String rawPkgs = nullable(args[1]);
            String[] packages = rawPkgs == null ? new String[0] : rawPkgs.split(",");
            System.out.println(TargetApps.refresh(
                    packages, Integer.parseInt(args[2]), Boolean.parseBoolean(args[3])));
            return;
        }
        if ("display-read-raw".equals(command) && args.length == 2) {
            String[] captured = TelephonyBridge.readDisplayName(Integer.parseInt(args[1]));
            System.out.println(captured == null ? "<null>" : captured[0] + "|" + captured[1]);
            return;
        }
        if ("sim-fingerprint-raw".equals(command) && args.length == 2) {
            String fingerprint = TelephonyBridge.readSimFingerprint(Integer.parseInt(args[1]));
            System.out.println(fingerprint == null ? "<unavailable>" : fingerprint);
            return;
        }
        if ("ims-apply".equals(command) && args.length == 3) {
            System.out.println(com.riteldevelopment.carriertestoverride.ims.PixelImsInstrumentationBridge
                    .applyFromCliArgs(args[1], args[2]));
            return;
        }
        if ("ims-reset".equals(command) && args.length == 2) {
            System.out.println(com.riteldevelopment.carriertestoverride.ims.PixelImsInstrumentationBridge
                    .resetFromCliArgs(args[1]));
            return;
        }
        if ("ims-status".equals(command) && args.length == 2) {
            boolean reg = TelephonyBridge.isImsRegistered(Integer.parseInt(args[1]));
            System.out.println("IMS_REGISTERED=" + reg);
            return;
        }
        if ("apn-sync".equals(command) && args.length == 5) {
            System.out.println(ApnPreserver.syncOriginalApns(
                    Integer.parseInt(args[1]),
                    Integer.parseInt(args[2]),
                    args[3],
                    args[4]));
            return;
        }
        if ("apn-clear".equals(command) && args.length == 3) {
            System.out.println(ApnPreserver.clearAutoApns(
                    Integer.parseInt(args[1]),
                    Integer.parseInt(args[2])));
            return;
        }
        if ("apn-inject".equals(command) && args.length == 5) {
            System.out.println("APN_INJECTED subId=" + args[1] + " mccmnc=" + args[2]
                    + " name=" + args[3] + " apn=" + args[4]);
            return;
        }
        // Every branch above is listed here. A command that works but is undocumented is a command
        // nobody finds.
        throw new IllegalArgumentException("Usage: RuntimeProbe ["
                + "sim-probe"
                + " | methods NAME_SUBSTRING | sub-methods NAME_SUBSTRING"
                + " | sim-set SUB_ID MCCMNC|- IMSI|- NAME|-"
                + " | sim-restore SUB_ID MCCMNC|- NAME|-"
                + " | apply-full SUB_ID MCCMNC IMSI NAME ISO SIM_BOOL CTY_BOOL NAME_BOOL"
                + " | restore-full SUB_ID MCCMNC SPN ISO DISP SRC NET_LIVE SIM_BOOL CTY_BOOL"
                + " | ims-apply SUB_IDS_CSV FLAGS_SPEC | ims-reset SUB_IDS_CSV | ims-status SUB_ID"
                + " | apn-sync SUB_ID SLOT_INDEX ORIG_MCCMNC SPOOF_MCCMNC | apn-clear SUB_ID SLOT_INDEX"
                + " | apn-inject SUB_ID MCCMNC NAME APN"
                + " | ims-state SUB_ID | sim-fingerprint SUB_ID | ims-restart SLOT_INDEX"
                + " | uicc-refresh SUB_ID"
                + " | display-read SUB_ID | display-set SUB_ID NAME SOURCE"
                + " | country-apply SUB_ID ISO NAME"
                + " | country-clear SUB_ID [RESTORE_ISO] | country-clear-all SUB_ID"
                + " | refresh-apps PACKAGES WIPE_MODE RELAUNCH]");
    }

    /** {@code -} is the shell's way of saying null, which is a meaningful value for every field here. */
    private static String nullable(String value) {
        return "-".equals(value) ? null : value;
    }
}
