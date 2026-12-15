package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashSet;

public final class BygramDeviceReporter {
    private static final String STATISTICS = "usage_statistics";
    private static final long REPORT_INTERVAL_MS = 24 * 60 * 60 * 1000L;
    private static final long RETRY_DELAY_MS = 60_000;
    private static final java.util.Map<Long, Integer> failures = new java.util.HashMap<>();
    private static final HashSet<Long> pendingAccounts = new HashSet<>();

    private BygramDeviceReporter() {}

    public static boolean isEnabled(int account) {
        return BygramPreferences.getBoolean(account, STATISTICS, true);
    }

    public static void setEnabled(int account, boolean enabled) {
        BygramPreferences.setBoolean(account, STATISTICS, enabled);
        reportAccount(UserConfig.getInstance(account).getClientUserId());
    }

    static void report() {
        for (int account = 0; account < UserConfig.MAX_ACCOUNT_COUNT; account++) {
            reportAccount(UserConfig.getInstance(account).getClientUserId());
        }
    }

    private static boolean accountEnabled(long userId) {
        return BygramPreferences.getUserBoolean(userId, STATISTICS, true);
    }

    static void reportAccount(long userId) {
        if (userId <= 0 || BygramAccountService.accountToken(userId).isEmpty()) return;
        SharedPreferences preferences = ApplicationLoader.applicationContext.getSharedPreferences(
                "bygram_device_metrics", Context.MODE_PRIVATE);
        boolean enabled = accountEnabled(userId);
        String enabledKey = "account_enabled_" + userId;
        String versionKey = "account_settings_version_" + userId;
        String timeKey = "account_report_time_" + userId;
        boolean preferenceChanged = BygramPreferences.hasUserSetting(userId, STATISTICS)
                && preferences.getBoolean(enabledKey, !enabled) != enabled;
        int settingsVersion = BygramUpdates.RELEASE_NUMBER;
        long now = System.currentTimeMillis();
        long last = preferences.getLong(timeKey, 0);
        boolean versionDue = enabled && (preferenceChanged || preferences.getInt(versionKey, 0) != settingsVersion
                || now < last || now - last >= REPORT_INTERVAL_MS);
        if ((!preferenceChanged && !versionDue) || !pendingAccounts.add(userId)) return;
        BygramAccountService.reportStatistics(userId, preferenceChanged ? enabled : null,
                versionDue ? settingsVersion : null, ok -> {
            if (!ok) {
                if (preferenceChanged) preferences.edit().remove(enabledKey).apply();
                AndroidUtilities.runOnUIThread(() -> {
                    pendingAccounts.remove(userId);
                    reportAccount(userId);
                }, (RETRY_DELAY_MS << Math.min(5, failures.merge(userId, 1, Integer::sum) - 1))
                        + java.util.concurrent.ThreadLocalRandom.current().nextInt(5000));
                return;
            }
            pendingAccounts.remove(userId);
            failures.remove(userId);
            SharedPreferences.Editor saved = preferences.edit();
            if (preferenceChanged) saved.putBoolean(enabledKey, enabled);
            if (!enabled) saved.remove(versionKey).remove(timeKey);
            if (versionDue) saved.putInt(versionKey, settingsVersion).putLong(timeKey, now);
            saved.apply();
            if (enabled != accountEnabled(userId)) reportAccount(userId);
        });
    }
}
