package org.telegram.messenger;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import androidx.core.app.NotificationCompat;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.SQLite.SQLiteCursor;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.LaunchActivity;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;

public final class BygramFlameReminderJob extends JobService {
    private static final int JOB_ID = 0x4259464c;
    private static final String CHANNEL = "bygram_flame_reminders";
    private JobParameters running;

    public static void schedule(Context context) {
        JobScheduler jobs = context.getSystemService(JobScheduler.class);
        if (jobs != null && jobs.getPendingJob(JOB_ID) == null) {
            jobs.schedule(new JobInfo.Builder(JOB_ID, new ComponentName(context, BygramFlameReminderJob.class))
                    .setPeriodic(60 * 60_000L).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true).build());
        }
    }

    private static long slot() {
        ZonedDateTime now = ZonedDateTime.now(ZoneId.of("Europe/Moscow"));
        return now.getHour() < 12 ? 0 : now.toLocalDate().toEpochDay() * 2 + (now.getHour() >= 20 ? 1 : 0);
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        long slot = slot();
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager == null) return false;
        ApplicationLoader.postInitApplication();
        running = params;
        AndroidUtilities.runOnUIThread(() -> checkAccount(params, slot, 0));
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        if (running == params) running = null;
        return false;
    }

    private void checkAccount(JobParameters params, long slot, int account) {
        if (running != params) return;
        if (account >= UserConfig.MAX_ACCOUNT_COUNT) {
            running = null;
            jobFinished(params, false);
            return;
        }
        long userId = UserConfig.getInstance(account).getClientUserId();
        if (userId == 0) {
            checkAccount(params, slot, account + 1);
            return;
        }
        if (BygramAccountService.accountToken(userId).isEmpty()) {
            collectPeers(params, slot, account, userId, null);
        } else {
            BygramAccountService.flameRequest(userId, BygramAccountService.json("action", "flame_list", "user_id", userId),
                    response -> collectPeers(params, slot, account, userId,
                            response != null && response.optBoolean("ok") ? response.optJSONObject("flames") : null));
        }
    }

    private void collectPeers(JobParameters params, long slot, int account, long userId, JSONObject shared) {
        if (running != params) return;
        int today = BygramFlame.today(account);
        LinkedHashSet<Long> peers = new LinkedHashSet<>();
        if (shared != null) {
            shared.keys().forEachRemaining(key -> {
                JSONArray badge = shared.optJSONArray(key);
                if (badge != null && badge.optInt(0) > 0 && badge.optInt(1) == today - 1) {
                    long peer = Utilities.parseLong(key);
                    if (peer > 0) peers.add(peer);
                }
            });
        }
        SharedPreferences flames = BygramFlame.groupPreferences();
        String prefix = userId + "_";
        boolean signedIn = !BygramAccountService.accountToken(userId).isEmpty();
        for (String key : flames.getAll().keySet()) {
            if (!key.startsWith(prefix) || key.endsWith("_shared")) continue;
            long peer = Utilities.parseLong(key.substring(prefix.length()));
            if (peer <= 0 || signedIn && flames.contains(key + "_shared")) continue;
            JSONObject local = BygramFlame.localGroupState(userId, peer);
            if (local.optInt("days") > 0 && local.optInt("last_day") == today - 1) peers.add(peer);
        }

        MessagesStorage storage = MessagesStorage.getInstance(account);
        LinkedHashMap<Long, Boolean> flameChats = new LinkedHashMap<>();
        for (String key : flames.getAll().keySet()) {
            if (!key.startsWith(prefix)) continue;
            boolean fromServer = key.endsWith("_shared");
            if (fromServer && (!signedIn || flames.getLong(key, 0) >>> 32 == 0)) continue;
            long dialogId = Utilities.parseLong(key.substring(prefix.length(), fromServer ? key.length() - "_shared".length() : key.length()));
            if (dialogId != 0) flameChats.merge(dialogId, fromServer, (a, b) -> a || b);
        }
        if (shared != null) {
            shared.keys().forEachRemaining(key -> {
                long dialogId = Utilities.parseLong(key);
                if (dialogId > 0) flameChats.put(dialogId, true);
            });
        }
        storage.getStorageQueue().postRunnable(() -> {
            LinkedHashSet<TLRPC.User> users = new LinkedHashSet<>();
            for (long peer : peers) {
                TLRPC.User user = storage.getUser(peer);
                if (BygramFlame.supportsPeer(user)) users.add(user);
            }
            LinkedHashMap<Long, TLRPC.User> knownUsers = new LinkedHashMap<>();
            ArrayList<TLRPC.Chat> knownGroups = new ArrayList<>();
            ArrayList<Long> yearPeers = new ArrayList<>();
            for (long dialogId : flameChats.keySet()) {
                if (dialogId > 0) {
                    TLRPC.User user = storage.getUser(dialogId);
                    if (BygramFlame.supportsPeer(user)) knownUsers.put(dialogId, user);
                } else if (DialogObject.isChatDialog(dialogId)) {
                    TLRPC.Chat chat = storage.getChat(-dialogId);
                    if (BygramFlame.supportsGroup(chat)) knownGroups.add(chat);
                }
            }
            if (signedIn) {
                SQLiteCursor cursor = null;
                try {
                    cursor = storage.getDatabase().queryFinalized("SELECT did FROM dialogs WHERE did > 0 AND date >= ? ORDER BY date DESC",
                            BygramYearReview.yearStart(2026));
                    while (cursor.next()) {
                        long dialogId = cursor.longValue(0);
                        if (!DialogObject.isUserDialog(dialogId) || dialogId == userId
                                || BygramYearReview.savedNoticeDate(userId, dialogId) != 0) continue;
                        TLRPC.User user = knownUsers.get(dialogId);
                        if (user == null) user = storage.getUser(dialogId);
                        if (BygramFlame.supportsPeer(user)) {
                            knownUsers.put(dialogId, user);
                            yearPeers.add(dialogId);
                        }
                    }
                } catch (Exception error) {
                    FileLog.e(error);
                } finally {
                    if (cursor != null) cursor.dispose();
                }
            }
            AndroidUtilities.runOnUIThread(() -> {
                if (running != params) return;
                Runnable nextAccount = () -> checkAccount(params, slot, account + 1);
                if (UserConfig.getInstance(account).getClientUserId() != userId) {
                    nextAccount.run();
                    return;
                }
                if (slot != 0 && slot == slot()) {
                    for (TLRPC.User user : users) notifyPeer(account, userId, user, slot, today);
                }
                MessagesController controller = MessagesController.getInstance(account);
                controller.putUsers(new ArrayList<>(knownUsers.values()), true);
                controller.putChats(knownGroups, true);
                checkFlames(params, account, userId, flameChats.entrySet().iterator(), () -> {
                    if (yearPeers.isEmpty() || UserConfig.getInstance(account).getClientUserId() != userId) {
                        nextAccount.run();
                    } else {
                        BygramYearReview.get(account).checkSharedNotices(yearPeers.iterator(),
                                () -> running == params, nextAccount);
                    }
                });
            });
        });
    }

    private void checkFlames(JobParameters params, int account, long userId,
                             Iterator<Map.Entry<Long, Boolean>> chats, Runnable done) {
        if (running != params) return;
        if (!chats.hasNext() || UserConfig.getInstance(account).getClientUserId() != userId) {
            done.run();
            return;
        }
        Map.Entry<Long, Boolean> entry = chats.next();
        long dialogId = entry.getKey();
        BygramGroupFlames groups = BygramGroupFlames.get(account);
        if (!groups.beginBackgroundCheck(dialogId)) {
            AndroidUtilities.runOnUIThread(() -> checkFlames(params, account, userId, chats, done));
            return;
        }
        BygramFlame flame = new BygramFlame(account, dialogId, (days, active, lost, restores, confirmation) -> {});
        flame.checkNoticesInBackground(entry.getValue(), () -> running == params, () -> {
            groups.endBackgroundCheck(dialogId);
            if (running == params) {
                AndroidUtilities.runOnUIThread(() -> checkFlames(params, account, userId, chats, done), 1500);
            }
        });
    }

    private void notifyPeer(int account, long userId, TLRPC.User user, long slot, int today) {
        long peer = user.id;
        String key = userId + "_" + peer;
        if (BygramChatPrivacy.hidesNotification(account, peer)
                || MessagesController.getInstance(account).isDialogMuted(peer, 0)) return;
        SharedPreferences flames = BygramFlame.groupPreferences();
        if (flames.getLong(key + "_shared", 0) >>> 32 >= today
                || BygramFlame.localGroupState(userId, peer).optInt("last_day") >= today) return;
        SharedPreferences reminders = getSharedPreferences(CHANNEL, MODE_PRIVATE);
        if (reminders.getLong(key, 0) >= slot) return;

        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager == null || !manager.areNotificationsEnabled()) return;
        String title = LocaleController.getString(R.string.BygramFlameReminders);
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, title, NotificationManager.IMPORTANCE_DEFAULT));
            if (manager.getNotificationChannel(CHANNEL).getImportance() == NotificationManager.IMPORTANCE_NONE) return;
        }
        Intent intent = new Intent(this, LaunchActivity.class).setAction("com.tmessages.openchat.bygram_flame_" + key)
                .putExtra("currentAccount", account).putExtra("userId", peer);
        PendingIntent pending = PendingIntent.getActivity(this, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String message = LocaleController.formatString(R.string.BygramFlameReminderText, UserObject.getUserName(user));
        try {
            manager.notify(CHANNEL + "_" + key, 1, new NotificationCompat.Builder(this, CHANNEL)
                    .setSmallIcon(R.drawable.notification).setContentTitle(title).setContentText(message)
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(message))
                    .setContentIntent(pending).setAutoCancel(true).build());
            reminders.edit().putLong(key, slot).apply();
        } catch (SecurityException error) {
            FileLog.w("BYgram flame reminder: Android blocked notification");
        }
    }
}
