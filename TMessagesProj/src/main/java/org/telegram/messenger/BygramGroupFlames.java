package org.telegram.messenger;

import android.os.SystemClock;
import android.util.LongSparseArray;
import android.util.SparseArray;

import org.telegram.tgnet.TLRPC;

import java.util.LinkedHashSet;

public final class BygramGroupFlames {
    private static final SparseArray<BygramGroupFlames> instances = new SparseArray<>();
    private final LongSparseArray<BygramFlame> openChats = new LongSparseArray<>();
    private final LinkedHashSet<Long> pending = new LinkedHashSet<>();
    private final LinkedHashSet<Long> backgroundChecks = new LinkedHashSet<>();
    private final LongSparseArray<Integer> lastLocalSweep = new LongSparseArray<>();
    private final int account;
    private final long userId;
    private boolean scheduled;
    private final LinkedHashSet<Long> recentEvents = new LinkedHashSet<>();
    private final Runnable nextCheck = this::checkNext;
    private boolean checking;
    private long lastSweep = -60_000;

    static BygramGroupFlames get(int account) {
        long userId = UserConfig.getInstance(account).getClientUserId();
        BygramGroupFlames instance = instances.get(account);
        if (instance == null || instance.userId != userId) {
            instance = new BygramGroupFlames(account, userId);
            instances.put(account, instance);
        }
        return instance;
    }

    private BygramGroupFlames(int account, long userId) {
        this.account = account;
        this.userId = userId;
    }

    void opened(BygramFlame flame, long dialogId) {
        openChats.put(dialogId, flame);
    }

    void closed(BygramFlame flame, long dialogId) {
        if (openChats.get(dialogId) == flame) openChats.remove(dialogId);
    }

    private static boolean hasSharedState(long userId, long dialogId) {
        return BygramFlame.groupPreferences().contains(userId + "_" + dialogId + "_shared");
    }

    public static void onTelegramMessage(int account, long dialogId, TLRPC.Message message) {
        if (dialogId == 0 || !(message instanceof TLRPC.TL_message)
                || message.id <= 0 || message.date < BygramFlame.startOfDay(BygramFlame.today(account))) return;
        onActivity(account, dialogId);
    }

    public static void onActivity(int account, long dialogId) {
        BygramGroupFlames groups = get(account);
        BygramFlame open = groups.openChats.get(dialogId);
        if (open != null) {
            open.messagesChanged();
        } else if (groups.canCheck(dialogId) && !groups.countedToday(dialogId) && groups.recentEvents.add(dialogId)) {
            groups.pending.remove(dialogId);
            if (!groups.checking && groups.recentEvents.size() == 1) {
                groups.scheduled = true;
                AndroidUtilities.cancelRunOnUIThread(groups.nextCheck);
                AndroidUtilities.runOnUIThread(groups.nextCheck, 150);
            }
        }
    }

    public static void checkRecent(int account) {
        BygramGroupFlames groups = get(account);
        long now = SystemClock.elapsedRealtime();
        if (now - groups.lastSweep < 60_000) return;
        MessagesController messages = MessagesController.getInstance(account);
        if (messages.getAllDialogs().isEmpty()) return;
        groups.lastSweep = now;
        int start = BygramFlame.startOfDay(BygramFlame.today(account) - 1);
        boolean signedIn = !BygramAccountService.accountToken(groups.userId).isEmpty();
        for (TLRPC.Dialog dialog : messages.getAllDialogs()) {
            if (dialog.id == 0) continue;
            boolean sync = signedIn && hasSharedState(groups.userId, dialog.id);
            if (sync) {
                groups.enqueue(dialog.id, true);
            } else if (dialog.last_message_date >= start
                    && !Integer.valueOf(dialog.last_message_date).equals(groups.lastLocalSweep.get(dialog.id))) {
                groups.lastLocalSweep.put(dialog.id, dialog.last_message_date);
                groups.enqueue(dialog.id, false);
            }
        }
    }

    boolean canCheck(long dialogId) {
        MessagesController messages = MessagesController.getInstance(account);
        return userId > 0 && openChats.get(dialogId) == null
                && (dialogId < 0 ? BygramFlame.supportsGroup(messages.getChat(-dialogId))
                : BygramFlame.supportsPeer(messages.getUser(dialogId)));
    }

    private void enqueue(long dialogId, boolean syncEvents) {
        if (!canCheck(dialogId) || pending.contains(dialogId) || recentEvents.contains(dialogId)) return;
        if (!syncEvents && countedToday(dialogId)) return;
        pending.add(dialogId);
        if (!scheduled) {
            scheduled = true;
            AndroidUtilities.runOnUIThread(nextCheck, 800);
        }
    }

    void requestCatchUp(long dialogId) {
        enqueue(dialogId, true);
    }

    boolean beginBackgroundCheck(long dialogId) {
        return canCheck(dialogId) && backgroundChecks.add(dialogId);
    }

    void endBackgroundCheck(long dialogId) {
        backgroundChecks.remove(dialogId);
    }

    private boolean countedToday(long dialogId) {
        String key = userId + "_" + dialogId;
        int today = BygramFlame.today(account);
        if (hasSharedState(userId, dialogId) && !BygramAccountService.accountToken(userId).isEmpty()) {
            return (BygramFlame.groupPreferences().getLong(key + "_shared", 0) >>> 32) >= today;
        }
        org.json.JSONObject local = BygramFlame.localGroupState(userId, dialogId);
        return local.optBoolean("history_complete") && local.optInt("last_day") >= today;
    }

    private void checkNext() {
        if (UserConfig.getInstance(account).getClientUserId() != userId) {
            recentEvents.clear();
            pending.clear();
            scheduled = false;
            return;
        }
        while (!recentEvents.isEmpty() || !pending.isEmpty()) {
            boolean priority = !recentEvents.isEmpty();
            LinkedHashSet<Long> queue = priority ? recentEvents : pending;
            long dialogId = queue.iterator().next();
            queue.remove(dialogId);
            if (priority && countedToday(dialogId)) continue;
            if (!beginBackgroundCheck(dialogId)) continue;
            BygramFlameNotices notices = new BygramFlameNotices(account, dialogId);
            BygramFlame check = new BygramFlame(account, dialogId, (days, activeDay, lostDays, restores, confirmation) -> {});
            checking = true;
            check.checkInBackground(notices, () -> {
                endBackgroundCheck(dialogId);
                checking = false;
                AndroidUtilities.runOnUIThread(nextCheck, recentEvents.isEmpty() ? 2500 : 150);
            });
            return;
        }
        scheduled = false;
    }
}
