package org.telegram.messenger;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.LruCache;

import androidx.core.app.NotificationCompat;

import org.telegram.ui.LaunchActivity;

public final class BygramSystemNotices {
    public static final String SHOW_TIME = "bygram_system_notice_time";
    private static final String CHANNEL = "bygram_chat_events";
    private static final LruCache<String, BygramFlameNotices.Notice> flames = new LruCache<>(256);
    private static final BygramFlameNotices.Notice EMPTY = new BygramFlameNotices.Notice(0, 0, 0, 0, 0);

    private BygramSystemNotices() {}

    public record Preview(int date, int messageId, long id, String text) {}

    public static Preview preview(int account, long dialogId) {
        long userId = UserConfig.getInstance(account).getClientUserId();
        if (userId == 0 || BygramChatPrivacy.hidesNotification(account, dialogId)) return null;
        String key = userId + "_" + dialogId;
        BygramFlameNotices.Notice flame = flames.get(key);
        if (flame == null) {
            flame = new BygramFlameNotices(account, dialogId).latest();
            if (flame == null) flame = EMPTY;
            flames.put(key, flame);
        }
        int yearDate = BygramYearReview.savedNoticeDate(userId, dialogId);
        if (yearDate > 0 && yearDate >= flame.date()) {
            return new Preview(yearDate, Integer.MAX_VALUE, 0, LocaleController.getString(R.string.BygramYearReadyPreview));
        }
        return flame == EMPTY ? null : new Preview(flame.date(), flame.messageId(), flame.stableId(), flame.text(account, userId));
    }

    static void flameChanged(int account, long userId, long dialogId, BygramFlameNotices.Notice latest) {
        flames.put(userId + "_" + dialogId, latest);
        long author = latest.renameId() > 0 ? latest.renamedBy() : latest.restoredBy();
        if (!latest.outfitChanged()) {
            changed(account, dialogId, latest.date(), latest.text(account, userId), author != userId);
        }
    }

    static void outfitChanged(int account, long userId, long dialogId, BygramFlameNotices.Notice notice) {
        if (BygramChatPrivacy.hidesNotification(account, dialogId)) return;
        MessagesController.getInstance(account).sortDialogs(null);
        NotificationCenter.getInstance(account).postNotificationName(NotificationCenter.dialogsNeedReload);
        changed(account, dialogId, notice.date(), notice.text(account, userId), true);
    }

    static void changed(int account, long dialogId, int date, String message, boolean alert) {
        NotificationCenter.getInstance(account).postNotificationName(NotificationCenter.updateInterfaces, MessagesController.UPDATE_MASK_MESSAGE_TEXT);
        MessagesController controller = MessagesController.getInstance(account);
        if (!alert || BygramChatPrivacy.hidesNotification(account, dialogId) || controller.isDialogMuted(dialogId, 0)) return;

        Context context = ApplicationLoader.applicationContext;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null || !manager.areNotificationsEnabled()) return;
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(new NotificationChannel(CHANNEL,
                    LocaleController.getString(R.string.BygramChatEvents), NotificationManager.IMPORTANCE_DEFAULT));
        }
        long userId = UserConfig.getInstance(account).getClientUserId();
        String key = CHANNEL + "_" + userId + "_" + dialogId;
        Intent intent = new Intent(context, LaunchActivity.class)
                .setAction("com.tmessages.openchat." + key)
                .putExtra("currentAccount", account);
        if (dialogId > 0) intent.putExtra("userId", dialogId);
        else intent.putExtra("chatId", -dialogId);
        PendingIntent pending = PendingIntent.getActivity(context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        try {
            manager.notify(key, 1, new NotificationCompat.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.notification).setContentTitle(DialogObject.getName(account, dialogId))
                    .setContentText(message).setStyle(new NotificationCompat.BigTextStyle().bigText(message))
                    .setWhen(date * 1000L).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                    .setSilent(!controller.isDialogNotificationsSoundEnabled(dialogId, 0))
                    .setContentIntent(pending).setAutoCancel(true).build());
        } catch (SecurityException error) {
            FileLog.w("BYgram chat events: Android blocked notification");
        }
    }
}
