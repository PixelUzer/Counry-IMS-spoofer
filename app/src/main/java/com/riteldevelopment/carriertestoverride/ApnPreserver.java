package com.riteldevelopment.carriertestoverride;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Root-only per-SIM APN preservation engine.
 *
 * <p>When a SIM's MCC/MNC is spoofed via {@code setCarrierTestOverride} (e.g. Yota {@code 25011} ->
 * AT&amp;T {@code 310410}), Android's {@code TelephonyProvider} stops matching the real operator's APNs
 * and switches to the spoofed operator's APNs, breaking mobile data, VoLTE, VoWiFi, and MMS.
 *
 * <p>This class runs under UID 0 via {@link RuntimeProbe}:
 * <ol>
 *   <li>Reads the real operator's APN rows for {@code originalMccMnc} from a non-blocking temporary
 *       read-only copy of {@code telephony.db} (with a built-in fallback catalog for major carriers
 *       and an automatic {@code ims} APN guarantee for VoLTE/VoWiFi).</li>
 *   <li>Deletes only previous auto-generated APN rows tagged for this exact SIM slot
 *       ({@code [AutoAPN-S<slot+1>]}), never touching the other SIM slot.</li>
 *   <li>Clones the original operator's APNs under {@code numeric = spoofedMccMnc} through
 *       {@code /system/bin/content} (triggering live {@code TelephonyProvider} notifications) and
 *       scopes them to this SIM's real ICCID prefix ({@code mvno_type=iccid}) so SIM 1 and SIM 2
 *       remain 100% isolated even when both are spoofed to the exact same MCC/MNC.</li>
 *   <li>Sets the cloned default APN as {@code preferapn/subId/<subId>} for this subscription.</li>
 * </ol>
 */
final class ApnPreserver {

    private static final String[] TELEPHONY_DB_PATHS = new String[]{
            "/data/user_de/0/com.android.providers.telephony/databases/telephony.db",
            "/data/data/com.android.providers.telephony/databases/telephony.db",
    };

    private static final Pattern ROW_ID_PATTERN = Pattern.compile("(?:^|[,\\s])_id=(\\d+)");

    private ApnPreserver() {
    }

    private static final class ApnRow {
        String name = "";
        String apn = "";
        String type = "default,supl";
        String protocol = "IPV4V6";
        String roamingProtocol = "IPV4V6";
        String mmsc = "";
        String mmsProxy = "";
        String mmsPort = "";
        String proxy = "";
        String port = "";
        String user = "";
        String password = "";
        String server = "";
        int authType = -1;
        int bearerBitmask = 0;
        String mvnoType = "";
        boolean isDefault() {
            String lower = type == null ? "" : type.toLowerCase(Locale.ROOT);
            return lower.isEmpty() || lower.contains("default") || lower.equals("*");
        }
        boolean isIms() {
            String lower = type == null ? "" : type.toLowerCase(Locale.ROOT);
            return lower.contains("ims");
        }
    }

    static String syncOriginalApns(int subId, int slotIndex, String originalMccMnc, String spoofedMccMnc) {
        if (subId < 0) {
            return "ERROR: invalid subId=" + subId;
        }
        String orig = normalizeMccMnc(originalMccMnc);
        String spoof = normalizeMccMnc(spoofedMccMnc);
        if (orig == null) {
            return "ERROR: invalid originalMccMnc=" + originalMccMnc;
        }
        if (spoof == null) {
            return "ERROR: invalid spoofedMccMnc=" + spoofedMccMnc;
        }
        if (orig.equals(spoof)) {
            return "APN_SYNC_SKIPPED slot=" + slotIndex + " subId=" + subId
                    + " orig==spoof (" + orig + ")";
        }

        int safeSlot = Math.max(0, slotIndex);
        String slotTag = "[AutoAPN-S" + (safeSlot + 1) + "]";
        String iccidPrefix = readIccidPrefix(subId);

        List<ApnRow> sourceRows = readApnsFromTelephonyDb(orig);
        String sourceLabel = "telephony.db";
        if (sourceRows.isEmpty()) {
            sourceRows = fallbackApnsForMccMnc(orig);
            sourceLabel = "builtin-fallback";
        }
        ensureDefaultAndImsRows(sourceRows, orig);

        // Clean up ONLY previous auto-generated rows belonging to THIS slot.
        deleteTaggedRows(slotTag);

        String spoofMcc = spoof.substring(0, 3);
        String spoofMnc = spoof.substring(3);
        int insertedCount = 0;
        String defaultApnTagName = null;
        List<String> summaryItems = new ArrayList<>();

        for (ApnRow row : sourceRows) {
            String baseName = (row.name == null || row.name.trim().isEmpty())
                    ? (row.apn.isEmpty() ? "Internet" : row.apn)
                    : row.name.trim();
            // Strip any existing AutoAPN tag just in case
            baseName = baseName.replaceAll("\\s*\\[AutoAPN-S\\d+\\]", "").trim();
            if (baseName.isEmpty()) baseName = "Carrier APN";
            String taggedName = baseName + " " + slotTag;

            boolean ok = insertApnRow(
                    row,
                    taggedName,
                    subId,
                    spoof,
                    spoofMcc,
                    spoofMnc,
                    iccidPrefix
            );
            if (ok) {
                insertedCount++;
                summaryItems.add(row.apn + "(" + row.type + ")");
                if (defaultApnTagName == null && row.isDefault()) {
                    defaultApnTagName = taggedName;
                }
            }
        }

        long preferredId = -1L;
        if (defaultApnTagName != null) {
            preferredId = queryInsertedRowId(spoof, defaultApnTagName);
            if (preferredId > 0L) {
                setPreferredApn(subId, preferredId);
            }
        }

        return "APN_SYNC_OK slot=" + safeSlot
                + " subId=" + subId
                + " orig=" + orig
                + " -> spoof=" + spoof
                + " src=" + sourceLabel
                + " inserted=" + insertedCount + "/" + sourceRows.size()
                + " mvno=" + (iccidPrefix != null ? "iccid" : "none")
                + " preferApnId=" + preferredId
                + " apns=[" + String.join(", ", summaryItems) + "]";
    }

    static String clearAutoApns(int subId, int slotIndex) {
        int safeSlot = Math.max(0, slotIndex);
        String slotTag = "[AutoAPN-S" + (safeSlot + 1) + "]";
        String delOut = deleteTaggedRows(slotTag);
        if (subId >= 0) {
            execContent(Arrays.asList(
                    "delete",
                    "--uri", "content://telephony/carriers/preferapn/subId/" + subId
            ));
        }
        return "APN_CLEAR_OK slot=" + safeSlot + " subId=" + subId + " tag=" + slotTag
                + (delOut.isEmpty() ? "" : " (" + delOut.trim() + ")");
    }

    private static String readIccidPrefix(int subId) {
        String raw = null;
        try {
            raw = TelephonyBridge.readRawIccId(subId);
        } catch (Throwable ignored) {
        }
        if (raw == null || raw.trim().length() < 12) {
            raw = readIccidFromSimInfoDb(subId);
        }
        if (raw == null) return null;
        String cleaned = raw.trim();
        while (cleaned.endsWith("f") || cleaned.endsWith("F")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1);
        }
        String digits = cleaned.replaceAll("[^0-9A-Fa-f]", "");
        if (digits.length() < 12) return null;
        // 18-digit prefix is globally unique to one physical/eSIM chip and matches both
        // 19-digit and 20-digit ICCID representations under AOSP's iccId.startsWith().
        return digits.length() > 18 ? digits.substring(0, 18) : digits;
    }

    private static String readIccidFromSimInfoDb(int subId) {
        File dbFile = findTelephonyDb();
        if (dbFile == null) return null;
        String tempBase = "/data/local/tmp/cto_siminfo_read_" + android.os.Process.myPid() + ".db";
        File tmpDb = new File(tempBase);
        File tmpWal = new File(tempBase + "-wal");
        File tmpShm = new File(tempBase + "-shm");
        SQLiteDatabase db = null;
        Cursor cursor = null;
        try {
            copyFile(dbFile, tmpDb);
            File srcWal = new File(dbFile.getAbsolutePath() + "-wal");
            File srcShm = new File(dbFile.getAbsolutePath() + "-shm");
            if (srcWal.exists()) copyFile(srcWal, tmpWal);
            if (srcShm.exists()) copyFile(srcShm, tmpShm);

            db = SQLiteDatabase.openDatabase(tmpDb.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY);
            cursor = db.rawQuery(
                    "SELECT icc_id FROM siminfo WHERE _id = ? LIMIT 1",
                    new String[]{String.valueOf(subId)}
            );
            if (cursor.moveToFirst() && !cursor.isNull(0)) {
                return cursor.getString(0);
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (cursor != null) {
                try { cursor.close(); } catch (Throwable ignored) {}
            }
            if (db != null) {
                try { db.close(); } catch (Throwable ignored) {}
            }
            //noinspection ResultOfMethodCallIgnored
            tmpDb.delete();
            //noinspection ResultOfMethodCallIgnored
            tmpWal.delete();
            //noinspection ResultOfMethodCallIgnored
            tmpShm.delete();
        }
    }

    private static File findTelephonyDb() {
        for (String path : TELEPHONY_DB_PATHS) {
            File candidate = new File(path);
            if (candidate.exists() && candidate.length() > 0) {
                return candidate;
            }
        }
        return null;
    }

    private static List<ApnRow> readApnsFromTelephonyDb(String origMccMnc) {
        File dbFile = findTelephonyDb();
        if (dbFile == null) {
            return new ArrayList<>();
        }

        // Copy telephony.db (+ wal/shm if present) to a temp file so we NEVER contend for locks
        // with the live com.android.providers.telephony process.
        String tempBase = "/data/local/tmp/cto_apn_read_" + android.os.Process.myPid() + ".db";
        File tmpDb = new File(tempBase);
        File tmpWal = new File(tempBase + "-wal");
        File tmpShm = new File(tempBase + "-shm");
        SQLiteDatabase db = null;
        Cursor cursor = null;
        try {
            copyFile(dbFile, tmpDb);
            File srcWal = new File(dbFile.getAbsolutePath() + "-wal");
            File srcShm = new File(dbFile.getAbsolutePath() + "-shm");
            if (srcWal.exists()) copyFile(srcWal, tmpWal);
            if (srcShm.exists()) copyFile(srcShm, tmpShm);

            db = SQLiteDatabase.openDatabase(tmpDb.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY);
            cursor = db.rawQuery(
                    "SELECT * FROM carriers WHERE numeric = ? "
                            + "AND (edited IS NULL OR edited NOT IN (2, 3)) "
                            + "AND (carrier_enabled IS NULL OR carrier_enabled != 0) "
                            + "AND (name IS NULL OR name NOT LIKE '%[AutoAPN-S%')",
                    new String[]{origMccMnc}
            );
            List<ApnRow> baseRows = new ArrayList<>();
            List<ApnRow> mvnoRows = new ArrayList<>();
            while (cursor.moveToNext()) {
                ApnRow row = readRowFromCursor(cursor);
                if (row == null) continue;
                if (row.mvnoType == null || row.mvnoType.trim().isEmpty()) {
                    baseRows.add(row);
                } else {
                    mvnoRows.add(row);
                }
            }
            List<ApnRow> chosen = !baseRows.isEmpty() ? baseRows : mvnoRows;
            return deduplicateRows(chosen);
        } catch (Throwable ignored) {
            return new ArrayList<>();
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Throwable ignored) {
                }
            }
            if (db != null) {
                try {
                    db.close();
                } catch (Throwable ignored) {
                }
            }
            //noinspection ResultOfMethodCallIgnored
            tmpDb.delete();
            //noinspection ResultOfMethodCallIgnored
            tmpWal.delete();
            //noinspection ResultOfMethodCallIgnored
            tmpShm.delete();
        }
    }

    private static ApnRow readRowFromCursor(Cursor c) {
        String apn = getStringCol(c, "apn", "").trim();
        String type = getStringCol(c, "type", "").trim();
        if (apn.isEmpty() && !type.toLowerCase(Locale.ROOT).contains("ims")) {
            return null;
        }
        // Skip DUN/FOTA/HIPRI-only or emergency-only APNs that aren't needed for normal data/VoLTE/MMS
        String lowerType = type.toLowerCase(Locale.ROOT);
        if (lowerType.equals("fota") || lowerType.equals("cbs") || lowerType.equals("emergency")
                || lowerType.equals("ia") || lowerType.equals("mcx")) {
            return null;
        }
        ApnRow row = new ApnRow();
        row.name = getStringCol(c, "name", apn);
        row.apn = apn.isEmpty() ? "ims" : apn;
        row.type = type.isEmpty() ? "default,supl" : type;
        row.protocol = nonEmpty(getStringCol(c, "protocol", "IPV4V6"), "IPV4V6");
        row.roamingProtocol = nonEmpty(getStringCol(c, "roaming_protocol", row.protocol), row.protocol);
        row.mmsc = getStringCol(c, "mmsc", "");
        row.mmsProxy = getStringCol(c, "mmsproxy", "");
        row.mmsPort = getStringCol(c, "mmsport", "");
        row.proxy = getStringCol(c, "proxy", "");
        row.port = getStringCol(c, "port", "");
        row.user = getStringCol(c, "user", "");
        row.password = getStringCol(c, "password", "");
        row.server = getStringCol(c, "server", "");
        row.authType = getIntCol(c, "authtype", -1);
        row.bearerBitmask = getIntCol(c, "bearer_bitmask", 0);
        row.mvnoType = getStringCol(c, "mvno_type", "");
        return row;
    }

    private static List<ApnRow> deduplicateRows(List<ApnRow> input) {
        Map<String, ApnRow> unique = new LinkedHashMap<>();
        for (ApnRow row : input) {
            String key = row.apn.toLowerCase(Locale.ROOT) + "|" + row.type.toLowerCase(Locale.ROOT);
            if (!unique.containsKey(key)) {
                unique.put(key, row);
            }
        }
        // Cap at 6 rows per SIM so we keep default, ims, mms, xcap, dun without bloating carriers table
        List<ApnRow> all = new ArrayList<>(unique.values());
        if (all.size() <= 6) {
            return all;
        }
        List<ApnRow> prioritized = new ArrayList<>();
        for (ApnRow r : all) {
            if (r.isDefault() || r.isIms() || r.type.toLowerCase(Locale.ROOT).contains("mms")
                    || r.type.toLowerCase(Locale.ROOT).contains("xcap")) {
                prioritized.add(r);
                if (prioritized.size() >= 6) break;
            }
        }
        return prioritized.isEmpty() ? all.subList(0, 6) : prioritized;
    }

    private static void ensureDefaultAndImsRows(List<ApnRow> rows, String origMccMnc) {
        boolean hasDefault = false;
        boolean hasIms = false;
        for (ApnRow r : rows) {
            if (r.isDefault()) hasDefault = true;
            if (r.isIms()) hasIms = true;
        }
        if (!hasDefault) {
            List<ApnRow> fb = fallbackApnsForMccMnc(origMccMnc);
            for (ApnRow r : fb) {
                if (r.isDefault()) {
                    rows.add(0, r);
                    hasDefault = true;
                    break;
                }
            }
        }
        if (!hasIms) {
            ApnRow ims = new ApnRow();
            ims.name = "IMS";
            ims.apn = "ims";
            ims.type = "ims";
            ims.protocol = "IPV4V6";
            ims.roamingProtocol = "IPV4V6";
            rows.add(ims);
        }
    }

    private static List<ApnRow> fallbackApnsForMccMnc(String mccMnc) {
        List<ApnRow> out = new ArrayList<>();
        Map<String, String[]> known = new HashMap<>();
        // format: { displayName, defaultApn, user, password, mmsApn }
        known.put("25001", new String[]{"MTS Internet", "internet.mts.ru", "mts", "mts", "mms.mts.ru"});
        known.put("25002", new String[]{"MegaFon Internet", "internet", "", "", "mms"});
        known.put("25011", new String[]{"YOTA Internet", "internet.yota", "", "", ""});
        known.put("25020", new String[]{"Tele2 Internet", "internet.tele2.ru", "", "", ""});
        known.put("25099", new String[]{"Beeline Internet", "internet.beeline.ru", "beeline", "beeline", "mms.beeline.ru"});
        known.put("25039", new String[]{"Rostelecom Internet", "internet.rtk.ru", "", "", ""});
        known.put("25050", new String[]{"SberMobile", "sberbank", "", "", ""});
        known.put("25062", new String[]{"T-Mobile RU", "m.tinkoff", "", "", ""});
        known.put("25027", new String[]{"Letai Internet", "internet.letai.ru", "", "", ""});
        known.put("25035", new String[]{"Motiv Internet", "inet.ycc.ru", "", "", ""});
        known.put("25017", new String[]{"Tele2 Utel", "internet.tele2.ru", "", "", ""});
        known.put("40101", new String[]{"Beeline KZ", "internet.beeline.kz", "", "", ""});
        known.put("40102", new String[]{"Kcell KZ", "internet", "", "", ""});
        known.put("40177", new String[]{"Tele2 KZ", "internet.tele2.kz", "", "", ""});
        known.put("25701", new String[]{"A1 BY", "vmi.velcom.by", "", "", ""});
        known.put("25702", new String[]{"MTS BY", "mts", "mts", "mts", ""});
        known.put("25704", new String[]{"life:) BY", "internet.life.com.by", "", "", ""});

        String[] entry = known.get(mccMnc);
        ApnRow def = new ApnRow();
        if (entry != null) {
            def.name = entry[0];
            def.apn = entry[1];
            def.user = entry[2];
            def.password = entry[3];
            def.type = "default,supl";
            def.protocol = "IPV4V6";
            def.roamingProtocol = "IPV4V6";
            out.add(def);
            if (!entry[4].isEmpty()) {
                ApnRow mms = new ApnRow();
                mms.name = entry[0] + " MMS";
                mms.apn = entry[4];
                mms.user = entry[2];
                mms.password = entry[3];
                mms.type = "mms";
                mms.protocol = "IP";
                mms.roamingProtocol = "IP";
                out.add(mms);
            }
        } else {
            def.name = "Carrier Internet (" + mccMnc + ")";
            def.apn = "internet";
            def.type = "default,supl";
            def.protocol = "IPV4V6";
            def.roamingProtocol = "IPV4V6";
            out.add(def);
        }

        ApnRow ims = new ApnRow();
        ims.name = "IMS";
        ims.apn = "ims";
        ims.type = "ims";
        ims.protocol = "IPV4V6";
        ims.roamingProtocol = "IPV4V6";
        out.add(ims);
        return out;
    }

    private static String deleteTaggedRows(String slotTag) {
        return execContent(Arrays.asList(
                "delete",
                "--uri", "content://telephony/carriers",
                "--where", "name LIKE '%" + slotTag + "'"
        ));
    }

    private static boolean insertApnRow(
            ApnRow row,
            String taggedName,
            int subId,
            String spoofNumeric,
            String spoofMcc,
            String spoofMnc,
            String iccidPrefix
    ) {
        List<String> fullArgs = buildInsertArgs(row, taggedName, subId, spoofNumeric, spoofMcc, spoofMnc, iccidPrefix, true);
        String out = execContent(fullArgs);
        if (!looksLikeError(out)) {
            return true;
        }
        // Fallback without optional columns (edited / user_visible / sub_id / bearer_bitmask) on strict ROMs
        List<String> minimalArgs = buildInsertArgs(row, taggedName, subId, spoofNumeric, spoofMcc, spoofMnc, iccidPrefix, false);
        String retryOut = execContent(minimalArgs);
        return !looksLikeError(retryOut);
    }

    private static List<String> buildInsertArgs(
            ApnRow row,
            String taggedName,
            int subId,
            String spoofNumeric,
            String spoofMcc,
            String spoofMnc,
            String iccidPrefix,
            boolean includeExtendedColumns
    ) {
        List<String> args = new ArrayList<>();
        args.add("insert");
        args.add("--uri");
        args.add("content://telephony/carriers");
        bindString(args, "name", taggedName);
        bindString(args, "numeric", spoofNumeric);
        bindString(args, "mcc", spoofMcc);
        bindString(args, "mnc", spoofMnc);
        bindString(args, "apn", row.apn);
        bindString(args, "type", row.type);
        bindString(args, "protocol", nonEmpty(row.protocol, "IPV4V6"));
        bindString(args, "roaming_protocol", nonEmpty(row.roamingProtocol, "IPV4V6"));
        bindInt(args, "carrier_enabled", 1);

        if (iccidPrefix != null && !iccidPrefix.isEmpty()) {
            bindString(args, "mvno_type", "iccid");
            bindString(args, "mvno_match_data", iccidPrefix);
        }
        if (!row.user.isEmpty()) bindString(args, "user", row.user);
        if (!row.password.isEmpty()) bindString(args, "password", row.password);
        if (!row.proxy.isEmpty()) bindString(args, "proxy", row.proxy);
        if (!row.port.isEmpty()) bindString(args, "port", row.port);
        if (!row.mmsc.isEmpty()) bindString(args, "mmsc", row.mmsc);
        if (!row.mmsProxy.isEmpty()) bindString(args, "mmsproxy", row.mmsProxy);
        if (!row.mmsPort.isEmpty()) bindString(args, "mmsport", row.mmsPort);
        if (!row.server.isEmpty()) bindString(args, "server", row.server);
        if (row.authType >= 0) bindInt(args, "authtype", row.authType);

        if (includeExtendedColumns) {
            bindInt(args, "sub_id", subId);
            bindInt(args, "edited", 1);
            bindInt(args, "user_visible", row.isIms() ? 0 : 1);
            if (row.bearerBitmask > 0) {
                bindInt(args, "bearer_bitmask", row.bearerBitmask);
            }
        }
        return args;
    }

    private static long queryInsertedRowId(String spoofNumeric, String taggedName) {
        String escapedName = taggedName.replace("'", "''");
        String out = execContent(Arrays.asList(
                "query",
                "--uri", "content://telephony/carriers",
                "--projection", "_id",
                "--where", "numeric='" + spoofNumeric + "' AND name='" + escapedName + "'"
        ));
        Matcher m = ROW_ID_PATTERN.matcher(out);
        long lastId = -1L;
        while (m.find()) {
            try {
                lastId = Long.parseLong(m.group(1));
            } catch (Throwable ignored) {
            }
        }
        return lastId;
    }

    private static void setPreferredApn(int subId, long apnId) {
        execContent(Arrays.asList(
                "update",
                "--uri", "content://telephony/carriers/preferapn/subId/" + subId,
                "--bind", "apn_id:l:" + apnId
        ));
    }

    private static void bindString(List<String> args, String key, String value) {
        args.add("--bind");
        args.add(key + ":s:" + (value == null ? "" : value));
    }

    private static void bindInt(List<String> args, String key, int value) {
        args.add("--bind");
        args.add(key + ":i:" + value);
    }

    private static boolean looksLikeError(String output) {
        if (output == null) return false;
        String lower = output.toLowerCase(Locale.ROOT);
        return lower.contains("error while accessing provider")
                || lower.contains("exception")
                || lower.contains("failed")
                || lower.startsWith("error:");
    }

    private static String execContent(List<String> contentArgs) {
        List<String> cmd = new ArrayList<>(contentArgs.size() + 1);
        cmd.add("/system/bin/content");
        cmd.addAll(contentArgs);
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            Process process = pb.start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(line);
                }
            }
            int code = process.waitFor();
            if (code != 0 && sb.length() == 0) {
                return "ERROR: content exited with code " + code;
            }
            return sb.toString();
        } catch (Throwable t) {
            return "ERROR: " + t.getClass().getSimpleName() + ": " + t.getMessage();
        }
    }

    private static void copyFile(File src, File dst) throws Exception {
        try (FileInputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        }
    }

    private static String getStringCol(Cursor c, String column, String fallback) {
        int idx = c.getColumnIndex(column);
        if (idx < 0 || c.isNull(idx)) return fallback;
        String v = c.getString(idx);
        return v == null ? fallback : v;
    }

    private static int getIntCol(Cursor c, String column, int fallback) {
        int idx = c.getColumnIndex(column);
        if (idx < 0 || c.isNull(idx)) return fallback;
        try {
            return c.getInt(idx);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static String nonEmpty(String value, String fallback) {
        return (value == null || value.trim().isEmpty()) ? fallback : value.trim();
    }

    private static String normalizeMccMnc(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.matches("[0-9]{5,6}") ? trimmed : null;
    }
}
