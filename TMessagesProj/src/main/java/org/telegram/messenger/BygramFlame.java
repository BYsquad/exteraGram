package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.LongSparseArray;
import android.util.SparseArray;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.RequestDelegate;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_update;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;

public final class BygramFlame {
    private static final ZoneId DAY_ZONE = ZoneId.of("Europe/Moscow");
    private static final long POLL_MS = 25_000;
    private static final long MESSAGE_REFRESH_MS = 120;
    private static final long HISTORY_REQUEST_TIMEOUT_MS = 20_000;
    private static final LongSparseArray<DialogFlames> dialogFlames = new LongSparseArray<>();

    // Keep individual updates that arrive while a bulk request is in flight.
    private static final LongSparseArray<JSONObject> pendingLists = new LongSparseArray<>();

    public static final class Badge {
        public final int days;
        public final boolean active;

        public Badge(int days, boolean active) {
            this.days = days;
            this.active = active;
        }

        public boolean matches(Badge other) {
            return other != null && days == other.days && active == other.active;
        }
    }

    private static final class DialogFlames {
        final JSONObject peers;
        final int day;
        final long midnight;

        DialogFlames(JSONObject peers, JSONObject response) {
            this.peers = peers;
            day = response.optInt("day");
            midnight = nextMidnight(response);
        }
    }

    public static Badge getDialogBadge(int account, long peerId) {
        long userId = UserConfig.getInstance(account).getClientUserId();
        if (peerId == 0 || userId == 0) return null;
        String key = userId + "_" + peerId;
        int today = today(account);
        DialogFlames snapshot = dialogFlames.get(userId);
        JSONArray flame = snapshot == null ? null : snapshot.peers.optJSONArray(Long.toString(peerId));
        if (flame != null) {
            return recentBadge(flame.optInt(0), flame.optInt(1), currentDay(snapshot.day, snapshot.midnight));
        }
        long shared = groupPreferences().getLong(key + "_shared", -1);
        Badge server = shared < 0 ? null : recentBadge((int) shared, (int) (shared >>> 32), today);
        if (server != null) return server;
        JSONObject local = localGroupState(userId, peerId);
        Badge cached = recentBadge(local.optInt("days"), local.optInt("last_day"), today);
        return cached != null ? cached : recentBadge(local.optInt("lost_days"), local.optInt("lost_day"), today);
    }

    private static Badge recentBadge(int days, int lastDay, int today) {
        return days > 0 && lastDay >= today - 2 ? new Badge(days, lastDay == today) : null;
    }

    public static void loadDialogBadges(int account, Runnable onChanged) {
        long userId = UserConfig.getInstance(account).getClientUserId();
        if (userId <= 0) return;
        JSONObject updates = new JSONObject();
        pendingLists.put(userId, updates);
        BygramAccountService.flameRequest(userId, BygramAccountService.json("action", "flame_list", "user_id", userId), response -> {
            if (pendingLists.get(userId) != updates) return;
            pendingLists.remove(userId);
            if (response == null || UserConfig.getInstance(account).getClientUserId() != userId) return;
            JSONObject peers = response.optJSONObject("flames");
            if (response.optBoolean("ok") && peers != null) {
                try {
                    for (var keys = updates.keys(); keys.hasNext();) {
                        String key = keys.next();
                        peers.put(key, updates.optJSONArray(key));
                    }
                } catch (JSONException error) {
                    FileLog.e(error);
                    return;
                }
                dialogFlames.put(userId, new DialogFlames(peers, response));
            } else if (response.optBoolean("needs_registration")) {
                dialogFlames.remove(userId);
            } else {
                return;
            }
            onChanged.run();
        });
    }

    public static boolean supportsPeer(TLRPC.User user) {
        return user != null && user.id > 0 && !user.self && !user.bot && !UserObject.isDeleted(user)
                && !UserObject.isAnonymous(user) && !UserObject.isReplyUser(user) && !MessagesController.isSupportUser(user);
    }

    public static boolean supportsGroup(TLRPC.Chat chat) {
        return chat != null && !ChatObject.isNotInChat(chat) && (!ChatObject.isChannel(chat) || chat.megagroup);
    }

    public boolean isPetEnabled() {
        return peerId > 0 || state != null && state.optBoolean("pet_enabled");
    }

    public JSONObject petOutfit() {
        return state == null ? null : state.optJSONObject("pet_outfit");
    }

    public static boolean canManagePet(int account, long peerId) {
        if (peerId > 0) return true;
        TLRPC.Chat group = MessagesController.getInstance(account).getChat(-peerId);
        return supportsGroup(group) && ChatObject.hasAdminRights(group);
    }

    public JSONObject restoreEvent() {
        return state == null ? null : state.optJSONObject("restore_event");
    }

    public JSONArray renameEvents() {
        return state == null ? null : state.optJSONArray("rename_events");
    }

    public void setRenameCursor(long cursor) {
        renameCursor = cursor;
    }

    public boolean hasConfirmedLossWithoutRestores() {
        return !localGroup && state != null && state.optInt("day") == day()
                && lostDay() > 0 && state.optInt("remaining", -1) == 0;
    }

    public int lostDay() {
        if (state == null) return 0;
        int last = state.optInt("last_day");
        int lost = state.optInt("days") > 0 && last < day() - 1 ? last : state.optInt("lost_day");
        return lost == day() - 2 ? lost : 0;
    }

    public int recoveryWarningDay() {
        return state != null && !busy && state.optInt("day") == day() && state.optInt("remaining") > 0
                ? lostDay() : 0;
    }

    public int burnedDay() {
        if (state == null || busy) return 0;
        int last = state.optInt("last_day");
        int lost = state.optInt("days") > 0 && last < day() - 1 ? last : state.optInt("lost_day");
        return lost > 0 && lost < day() - 2 ? lost : state.optInt("burned_day");
    }

    public static int startOfDay(int day) {
        return (int) LocalDate.ofEpochDay(day).atStartOfDay(DAY_ZONE).toEpochSecond();
    }

    public interface Listener {
        void onFlameChanged(int days, int activeDay, int restorableDays, int remaining, boolean needsConfirmation);
    }

    private final int account;
    private final long userId;
    private final long peerId;
    private final Listener listener;
    private final Runnable poll = this::refresh;
    private JSONObject state;
    private long midnight;
    private boolean active;
    private boolean busy;
    private boolean needsHistory;
    private boolean messageRefreshPending;
    private boolean needsConfirmation;
    private boolean attemptedLogin;
    private boolean localGroup;
    private long renameCursor;
    private long restoreCursor;
    private Runnable backgroundDone;
    private BygramFlameNotices backgroundNotices;
    private boolean groupLoginRequired;
    private boolean moreEvents;
    private Runnable historyTimeout;
    private int historyRequestId;

    public BygramFlame(int account, long peerId, Listener listener) {
        this.account = account;
        this.userId = UserConfig.getInstance(account).getClientUserId();
        this.peerId = peerId;
        this.listener = listener;
    }

    public void resume() {
        active = true;
        BygramGroupFlames.get(account).opened(this, peerId);
        needsHistory = true;
        attemptedLogin = false;
        refresh();
    }

    public void pause() {
        active = false;
        if (backgroundDone == null) BygramGroupFlames.get(account).closed(this, peerId);
        messageRefreshPending = false;
        AndroidUtilities.cancelRunOnUIThread(poll);
        if (cancelHistoryRequest()) {
            needsHistory = true;
            busy = false;
        }
    }

    private boolean cancelHistoryRequest() {
        if (historyTimeout == null) return false;
        AndroidUtilities.cancelRunOnUIThread(historyTimeout);
        historyTimeout = null;
        ConnectionsManager.getInstance(account).cancelRequest(historyRequestId, true);
        return true;
    }

    private void sendHistoryRequest(TLObject request, RequestDelegate callback) {
        Runnable timeout = () -> {
            cancelHistoryRequest();
            needsHistory = true;
            finish();
        };
        historyTimeout = timeout;
        historyRequestId = ConnectionsManager.getInstance(account).sendRequest(request, (result, error) ->
                AndroidUtilities.runOnUIThread(() -> {
                    if (historyTimeout != timeout) return;
                    AndroidUtilities.cancelRunOnUIThread(timeout);
                    historyTimeout = null;
                    callback.run(result, error);
                }), ConnectionsManager.RequestFlagFailOnServerErrors);
        AndroidUtilities.runOnUIThread(timeout, HISTORY_REQUEST_TIMEOUT_MS);
    }

    public void messagesChanged() {
        if (!active || (state != null && state.optInt("last_day") == day())) return;
        needsHistory = true;
        if (!busy && !messageRefreshPending) schedule(MESSAGE_REFRESH_MS);
        messageRefreshPending = true;
    }

    private int day() {
        return currentDay(state.optInt("day"), midnight);
    }

    static int today(int account) {
        return dayOf(ConnectionsManager.getInstance(account).getCurrentTime());
    }

    public boolean needsGroupLogin() {
        return groupLoginRequired;
    }

    static SharedPreferences groupPreferences() {
        return ApplicationLoader.applicationContext.getSharedPreferences("bygram_flame_group_history", Context.MODE_PRIVATE);
    }

    static JSONObject localGroupState(long userId, long peerId) {
        try {
            return new JSONObject(groupPreferences().getString(userId + "_" + peerId, "{}"));
        } catch (JSONException error) {
            FileLog.e(error);
            return new JSONObject();
        }
    }

    void checkInBackground(BygramFlameNotices notices, Runnable done) {
        backgroundNotices = notices;
        setRenameCursor(notices.renameCursor());
        setRestoreCursor(notices.restoreCursor());
        backgroundDone = done;
        active = true;
        needsHistory = true;
        if (!BygramAccountService.accountToken(userId).isEmpty()) refresh();
        else loadLocalGroup();
    }

    void checkNoticesInBackground(boolean shared, java.util.function.BooleanSupplier running, Runnable done) {
        if (!running.getAsBoolean()) return;
        if (!BygramGroupFlames.get(account).canCheck(peerId)) {
            done.run();
            return;
        }
        if (!shared) {
            state = localGroupState(userId, peerId);
            try {
                state.put("day", today(account));
            } catch (JSONException error) {
                FileLog.e(error);
            }
            midnight = Long.MAX_VALUE;
            backgroundNotices = new BygramFlameNotices(account, peerId);
            render();
            backgroundNotices.addPermanentLoss(burnedDay());
            done.run();
            return;
        }
        BygramFlameNotices cursors = new BygramFlameNotices(account, peerId);
        request("flame_get", response -> {
            if (running.getAsBoolean() && BygramGroupFlames.get(account).canCheck(peerId) && accept(response)) {
                backgroundNotices = new BygramFlameNotices(account, peerId);
                backgroundNotices.addRenames(renameEvents());
                backgroundNotices.addRestores(restoreEvents(), restoreEvent());
                render();
                backgroundNotices.addRecoveryWarning(recoveryWarningDay());
                backgroundNotices.addPermanentLoss(burnedDay());
            }
            done.run();
        }, "pet_events", true, "rename_after", cursors.renameCursor(), "restore_after", cursors.restoreCursor());
    }

    private static int currentDay(int day, long midnight) {
        long elapsed = SystemClock.elapsedRealtime() - midnight;
        return elapsed < 0 ? day : day + 1 + (int) (elapsed / 86_400_000);
    }

    private static long nextMidnight(JSONObject response) {
        return SystemClock.elapsedRealtime() + response.optLong("seconds_to_midnight") * 1000;
    }

    public void render() {
        if (needsConfirmation) {
            listener.onFlameChanged(0, 0, 0, 0, true);
            return;
        }
        if (state == null) return;
        int today = day();
        int last = state.optInt("last_day");
        int days = state.optInt("days");
        int lost = lostDay() == 0 ? 0 : days > 0 && last < today - 1 ? days : state.optInt("lost_days");
        listener.onFlameChanged(last >= today - 1 ? days : 0, days > 0 && last == today ? today : 0, lost, state.optInt("remaining"), false);
    }

    public boolean takeMilestone(int days, int activeDay) {
        if (activeDay == 0 || !(days == 1 || days == 3 || days == 5 || days >= 10 && days % 10 == 0)) return false;
        SharedPreferences preferences = ApplicationLoader.applicationContext.getSharedPreferences("bygram_flame", Context.MODE_PRIVATE);
        String key = userId + "_" + peerId;
        long milestone = ((long) activeDay << 32) | days;
        if (preferences.getLong(key, 0) >= milestone) return false;
        preferences.edit().putLong(key, milestone).apply();
        return true;
    }

    private void refresh() {
        if (!active || busy) return;
        boolean checkNow = messageRefreshPending && state != null && !localGroup
                && state.optInt("day") == day() && state.optBoolean("history_complete");
        messageRefreshPending = false;
        busy = true;
        if (checkNow) {
            checkHistory();
            return;
        }
        render();
        request("flame_get", response -> {
            if (response != null && response.optBoolean("needs_registration") && active && !attemptedLogin && backgroundDone == null
                    && UserConfig.getInstance(account).getClientUserId() == userId) {
                attemptedLogin = true;
                BygramAccountService.registerAccount(userId, (registered, url) -> {
                    if (registered) {
                        busy = false;
                        refresh();
                    } else if (active && UserConfig.getInstance(account).getClientUserId() == userId) {
                        groupLoginRequired = true;
                        loadLocalGroup();
                    } else {
                        accept(response);
                        finish();
                    }
                });
                return;
            }
            if (active && UserConfig.getInstance(account).getClientUserId() == userId
                    && (response != null && response.optBoolean("needs_registration")
                        || (response == null || !response.optBoolean("ok")) && (state == null || localGroup))) {
                groupLoginRequired = response != null && response.optBoolean("needs_registration");
                loadLocalGroup();
                return;
            }
            if (accept(response) && active) {
                checkHistory();
            } else {
                finish();
            }
        }, "pet_events", true, "rename_after", renameCursor, "restore_after", restoreCursor);
    }

    private String localGroupKey() {
        return userId + "_" + peerId;
    }

    private void loadLocalGroup() {
        if (!localGroup) {
            state = localGroupState(userId, peerId);
            localGroup = true;
            needsHistory = true;
        }
        ZonedDateTime now = Instant.ofEpochSecond(ConnectionsManager.getInstance(account).getCurrentTime()).atZone(DAY_ZONE);
        int today = (int) now.toLocalDate().toEpochDay();
        needsConfirmation = false;
        needsHistory |= state.optInt("day") != today;
        midnight = SystemClock.elapsedRealtime() + now.toLocalDate().plusDays(1).atStartOfDay(DAY_ZONE)
                .toInstant().toEpochMilli() - now.toInstant().toEpochMilli();
        try {
            state.put("day", today);
        } catch (JSONException error) {
            FileLog.e(error);
        }
        render();
        checkHistory();
    }

    private void checkHistory() {
        boolean backfill = !state.optBoolean("history_complete");
        int today = state.optInt("day");
        if (needsHistory && (backfill || state.optInt("last_day") < today)) {
            needsHistory = false;
            messageRefreshPending = false;
            new History(today, state.optInt("last_day"), state.optInt("revision"), backfill).load(0);
        } else {
            finish();
        }
    }

    private boolean accept(JSONObject response) {
        if (response == null || UserConfig.getInstance(account).getClientUserId() != userId) return false;
        if (response.optBoolean("needs_registration")) {
            state = null;
            needsConfirmation = true;
            if (active) render();
            return false;
        }
        if (!response.optBoolean("ok")) return false;
        needsConfirmation = false;
        if (localGroup || state == null || state.optInt("day") != response.optInt("day")) needsHistory = true;
        localGroup = false;
        groupLoginRequired = false;
        state = response;
        midnight = nextMidnight(response);
        if (response.has("rename_events") || response.has("restore_events")) {
            JSONArray renames = renameEvents();
            JSONArray restores = restoreEvents();
            moreEvents = renames != null && renames.length() == 50 || restores != null && restores.length() == 50;
        }
        rememberSharedGroup(response);
        if (active && backgroundNotices != null && BygramGroupFlames.get(account).canCheck(peerId)) {
            backgroundNotices.addRenames(renameEvents());
            backgroundNotices.addRestores(restoreEvents(), restoreEvent());
            setRenameCursor(backgroundNotices.renameCursor());
            setRestoreCursor(backgroundNotices.restoreCursor());
        }
        if (active) render();
        return true;
    }

    private void finish() {
        busy = false;
        if (active && (recoveryWarningDay() > 0 || burnedDay() > 0)) {
            if (backgroundNotices == null) {
                render();
            } else if (BygramGroupFlames.get(account).canCheck(peerId)) {
                backgroundNotices.addRecoveryWarning(recoveryWarningDay());
                backgroundNotices.addPermanentLoss(burnedDay());
            }
        }
        if (backgroundDone != null) {
            active = false;
            if (moreEvents) BygramGroupFlames.get(account).requestCatchUp(peerId);
            backgroundDone.run();
            return;
        }
        if (!active || needsConfirmation) return;
        if (moreEvents) {
            moreEvents = false;
            schedule(1000);
            return;
        }
        if (messageRefreshPending && (state == null || state.optInt("last_day") < day())) {
            schedule(MESSAGE_REFRESH_MS);
            return;
        }
        messageRefreshPending = false;
        long untilMidnight = midnight - SystemClock.elapsedRealtime();
        schedule(untilMidnight > 0 ? Math.min(POLL_MS, untilMidnight) : POLL_MS);
    }

    private void schedule(long delay) {
        AndroidUtilities.cancelRunOnUIThread(poll);
        AndroidUtilities.runOnUIThread(poll, delay);
    }

    public void restore(Utilities.Callback<Boolean> callback) {
        if (!active || busy || state == null) {
            callback.run(false);
            return;
        }
        int today = day();
        int lost = lostDay();
        if (lost <= 0) {
            callback.run(false);
            return;
        }
        busy = true;
        request("flame_restore", response -> {
            boolean restored = accept(response) && response.optBoolean("restored");
            finish();
            if (active) callback.run(restored);
        }, "day", today, "lost_day", lost, "restore_after", restoreCursor);
    }

    public JSONArray restoreEvents() {
        return state == null ? null : state.optJSONArray("restore_events");
    }

    public void setRestoreCursor(long cursor) {
        restoreCursor = cursor;
    }

    private void rememberSharedGroup(JSONObject response) {
        int days = response.optInt("days");
        int lastDay = response.optInt("last_day");
        if (days == 0) {
            days = response.optInt("lost_days");
            lastDay = response.optInt("lost_day");
        }
        long badge = ((long) lastDay << 32) | days;
        Badge previous = getDialogBadge(account, peerId);
        groupPreferences().edit().putLong(localGroupKey() + "_shared", badge).apply();
        publishBadge(previous, days, lastDay);
    }

    private void publishBadge(Badge previous, int days, int lastDay) {
        String key = Long.toString(peerId);
        JSONArray value = new JSONArray().put(days).put(lastDay);
        DialogFlames snapshot = dialogFlames.get(userId);
        JSONObject pending = pendingLists.get(userId);
        try {
            if (snapshot != null) snapshot.peers.put(key, value);
            if (pending != null) pending.put(key, value);
        } catch (JSONException error) {
            FileLog.e(error);
        }
        Badge next = getDialogBadge(account, peerId);
        if (previous == null ? next != null : !previous.matches(next)) {
            NotificationCenter.getInstance(account).postNotificationName(NotificationCenter.bygramFlameChanged, peerId);
        }
    }

    public void requestAccountLogin(Utilities.Callback<String> callback) {
        BygramAccountService.registerAccount(userId, (registered, url) -> {
            if (active && UserConfig.getInstance(account).getClientUserId() == userId) {
                if (registered) refresh();
                else callback.run(url);
            }
        });
    }

    private void request(String action, Utilities.Callback<JSONObject> callback, Object... fields) {
        request(account, userId, peerId, action, callback, fields);
    }

    public static void requestPetName(int account, long peerId, String name, Utilities.Callback<JSONObject> callback) {
        long userId = UserConfig.getInstance(account).getClientUserId();
        if (name == null) {
            request(account, userId, peerId, "flame_get", callback);
        } else {
            request(account, userId, peerId, "flame_rename", callback, "pet_name", name);
        }
    }

    public static void setPetEnabled(int account, long peerId, boolean enabled, Utilities.Callback<JSONObject> callback) {
        request(account, UserConfig.getInstance(account).getClientUserId(), peerId,
                "flame_pet_toggle", callback, "enabled", enabled);
    }

    public static void setPetOutfit(int account, long peerId, JSONObject outfit, Utilities.Callback<JSONObject> callback) {
        request(account, UserConfig.getInstance(account).getClientUserId(), peerId,
                "flame_pet_style", callback, "outfit", outfit);
    }

    private static void request(int account, long userId, long peerId, String action, Utilities.Callback<JSONObject> callback, Object... fields) {
        TLRPC.Chat group = peerId < 0 ? MessagesController.getInstance(account).getChat(-peerId) : null;
        if (userId <= 0 || UserConfig.getInstance(account).getClientUserId() != userId
                || peerId < 0 && !supportsGroup(group)) {
            callback.run(null);
            return;
        }
        JSONObject data = new JSONObject();
        try {
            data.put("action", action);
            data.put("user_id", userId);
            data.put("peer_id", peerId);
            if (peerId < 0) {
                data.put("supergroup", ChatObject.isChannel(group));
                if (!BygramChatPrivacy.hidesNotification(account, peerId)) {
                    data.put("group_title", group.title);
                }
            }
            for (int i = 0; i < fields.length; i += 2) data.put((String) fields[i], fields[i + 1]);
        } catch (JSONException error) {
            FileLog.e(error);
            callback.run(null);
            return;
        }
        BygramAccountService.flameRequest(userId, data, callback);
    }

    private static int dayOf(int timestamp) {
        return (int) Instant.ofEpochSecond(timestamp).atZone(DAY_ZONE).toLocalDate().toEpochDay();
    }

    static boolean hasSameDayReaction(TLRPC.Message message, long recipientId, int messageDay) {
        if (message.reactions == null || message.reactions.recent_reactions == null) return false;
        for (TLRPC.MessagePeerReaction reaction : message.reactions.recent_reactions) {
            if (reaction.peer_id != null && reaction.peer_id.user_id == recipientId
                    && reaction.date >= message.date && dayOf(reaction.date) == messageDay) {
                return true;
            }
        }
        return false;
    }

    private final class History {
        private final int today;
        private final int checkpoint;
        private int revision;
        private final boolean backfill;
        private int daysPublished;
        private final ArrayList<int[]> completed = new ArrayList<>(2);
        private int cursorDay;
        private int directions;
        private long firstGroupSender;

        private History(int today, int checkpoint, int revision) {
            this(today, checkpoint, revision, false);
        }

        private History(int today, int checkpoint, int revision, boolean backfill) {
            this.today = this.cursorDay = today;
            this.checkpoint = backfill ? 0 : checkpoint;
            this.revision = revision;
            this.backfill = backfill;
            if (backfill) {
                try {
                    JSONObject progress = new JSONObject(groupPreferences().getString(localGroupKey() + "_history", "{}"));
                    if (progress.optInt("day") != today) return;
                    JSONArray ranges = progress.getJSONArray("ranges");
                    for (int i = ranges.length() - 1; i >= 0; i--) {
                        JSONArray range = ranges.getJSONArray(i);
                        completed.add(new int[]{range.getInt(0), range.getInt(1)});
                    }
                    cursorDay = progress.getInt("cursor");
                    daysPublished = progress.optInt("published");
                } catch (JSONException error) {
                    completed.clear();
                    cursorDay = today;
                    FileLog.e(error);
                }
            }
        }

        private void load(int offsetId) {
            if (!active || UserConfig.getInstance(account).getClientUserId() != userId) {
                finish();
                return;
            }
            TLRPC.TL_messages_getHistory request = new TLRPC.TL_messages_getHistory();
            request.peer = MessagesController.getInstance(account).getInputPeer(peerId);
            request.limit = 100;
            if (offsetId != 0) {
                request.offset_id = offsetId;
            } else if (cursorDay != today) {
                request.offset_date = (int) LocalDate.ofEpochDay(cursorDay + 1L).atStartOfDay(DAY_ZONE).toEpochSecond();
            }
            sendHistoryRequest(request, (result, error) -> onPage(result instanceof TLRPC.messages_Messages
                    ? (TLRPC.messages_Messages) result : null, offsetId, false));
        }

        private void onPage(TLRPC.messages_Messages page, int offsetId, boolean fetchedReactions) {
            if (!active || state == null || day() != today || UserConfig.getInstance(account).getClientUserId() != userId
                    || backgroundDone != null && !BygramGroupFlames.get(account).canCheck(peerId)) {
                needsHistory = true;
                finish();
                return;
            }
            if (page == null) {
                needsHistory = true;
                finish();
                return;
            }
            if (peerId < 0) MessagesController.getInstance(account).putUsers(page.users, false);
            if (peerId > 0 && !fetchedReactions && fetchPartialReactions(page, offsetId)) return;
            int oldestId = 0;
            for (TLRPC.Message message : page.messages) {
                if (message.id <= 0) continue;
                oldestId = oldestId == 0 ? message.id : Math.min(oldestId, message.id);
                if (message.date <= 0) continue;
                int messageDay = dayOf(message.date);
                if (messageDay > cursorDay) continue;
                while (cursorDay > messageDay) {
                    if (!completeDay()) {
                        publish();
                        return;
                    }
                }
                if (!(message instanceof TLRPC.TL_message)) continue;
                if (peerId > 0) {
                    if (hasSameDayReaction(message, message.out ? peerId : userId, messageDay)) {
                        directions = 3;
                    } else {
                        directions |= message.out ? 1 : 2;
                    }
                } else if (message.from_id != null && message.from_id.user_id > 0) {
                    long sender = message.from_id.user_id;
                    TLRPC.User author = MessagesController.getInstance(account).getUser(sender);
                    if (author != null && author.bot) continue;
                    if (firstGroupSender == 0) {
                        firstGroupSender = sender;
                        directions = 1;
                    } else if (firstGroupSender != sender) {
                        directions = 3;
                    }
                }
            }
            if (oldestId == 0 || offsetId != 0 && oldestId >= offsetId) {
                completeDay();
                publish();
            } else if (directions == 3) {
                if (completeDay()) {
                    int observed = completedDays();
                    if (backfill && (daysPublished < 2 && observed >= 2 || observed - daysPublished >= 14)) {
                        daysPublished = observed;
                        publish(false);
                    } else {
                        rememberProgress();
                        load(0);
                    }
                }
                else publish();
            } else {
                load(oldestId);
            }
        }

        private boolean fetchPartialReactions(TLRPC.messages_Messages page, int offsetId) {
            TLRPC.TL_messages_getMessagesReactions request = new TLRPC.TL_messages_getMessagesReactions();
            SparseArray<TLRPC.Message> candidates = new SparseArray<>();
            for (TLRPC.Message message : page.messages) {
                if (!(message instanceof TLRPC.TL_message) || message.id <= 0 || message.date <= 0
                        || message.reactions == null || message.reactions.results.isEmpty()
                        || !message.reactions.min && !message.reactions.recent_reactions.isEmpty()
                        || dayOf(message.date) <= checkpoint) {
                    continue;
                }
                request.id.add(message.id);
                candidates.put(message.id, message);
            }
            if (request.id.isEmpty()) return false;
            request.peer = MessagesController.getInstance(account).getInputPeer(peerId);
            sendHistoryRequest(request, (result, error) -> {
                        if (result instanceof TLRPC.Updates updates) {
                            for (TLRPC.Update update : updates.updates) {
                                if (update instanceof TL_update.TL_updateMessageReactions reactionUpdate) {
                                    TLRPC.Message message = candidates.get(reactionUpdate.msg_id);
                                    if (message != null && !reactionUpdate.reactions.recent_reactions.isEmpty()) {
                                        message.reactions = reactionUpdate.reactions;
                                    }
                                }
                            }
                            onPage(page, offsetId, true);
                        } else {
                            onPage(null, offsetId, true);
                        }
                    });
            return true;
        }

        private boolean completeDay() {
            boolean mutual = directions == 3;
            if (mutual) {
                int[] last = completed.isEmpty() ? null : completed.get(completed.size() - 1);
                if (last != null && last[0] == cursorDay + 1) last[0] = cursorDay;
                else completed.add(new int[] {cursorDay, cursorDay});
            }
            directions = 0;
            firstGroupSender = 0;
            return (mutual || cursorDay >= today - 1) && --cursorDay > checkpoint;
        }

        private JSONArray ranges() {
            JSONArray ranges = new JSONArray();
            for (int i = completed.size() - 1; i >= 0; i--) {
                int[] range = completed.get(i);
                ranges.put(new JSONArray().put(range[0]).put(range[1]));
            }
            return ranges;
        }

        private int completedDays() {
            int count = 0;
            for (int[] range : completed) count += range[1] - range[0] + 1;
            return count;
        }

        private void publish() {
            publish(true);
        }

        private void publish(boolean complete) {
            if (completed.isEmpty()) {
                finish();
                return;
            }
            if (localGroup) {
                int previous = state.optInt("last_day");
                int days = state.optInt("days");
                int lostDay = state.optInt("lost_day");
                int lostDays = state.optInt("lost_days");
                for (int i = completed.size() - 1; i >= 0; i--) {
                    int[] range = completed.get(i);
                    if (range[0] <= previous + 1) {
                        days += range[1] - previous + (days == 0 ? 1 : 0);
                    } else {
                        if (days > 0) {
                            lostDay = previous;
                            lostDays = days;
                        }
                        days = range[1] > range[0] ? range[1] - range[0] + 1 : 0;
                    }
                    previous = range[1];
                }
                int[] latest = completed.get(0);
                if (backfill && latest[1] == previous && latest[1] > latest[0]) {
                    days = Math.max(days, latest[1] - latest[0] + 1);
                    if (lostDay >= latest[0] && lostDay <= latest[1]) {
                        lostDay = lostDays = 0;
                    }
                }
                state = BygramAccountService.json("day", today, "days", days, "last_day", previous,
                        "lost_day", lostDay, "lost_days", lostDays, "history_complete", complete && backfill || state.optBoolean("history_complete"));
                Badge before = getDialogBadge(account, peerId);
                groupPreferences().edit().putString(localGroupKey(), state.toString()).apply();
                publishBadge(before, days > 0 ? days : lostDays, days > 0 ? previous : lostDay);
                render();
                continueAfterPublish(complete, true);
                return;
            }
            request("flame_sync", response -> {
                boolean accepted = accept(response) && state.optInt("day") == today;
                if (accepted) revision = state.optInt("revision");
                if (!accepted || state.optInt("last_day") < completed.get(0)[1]
                        || backfill && complete && !state.optBoolean("history_complete")) needsHistory = true;
                continueAfterPublish(complete, accepted);
            }, "day", today, "revision", revision, "ranges", ranges(), "backfill", backfill, "history_complete", complete);
        }

        private void continueAfterPublish(boolean complete, boolean accepted) {
            if (!complete && accepted) {
                rememberProgress();
                load(0);
                return;
            }
            if (backfill && accepted && state.optBoolean("history_complete")) {
                groupPreferences().edit().remove(localGroupKey() + "_history").apply();
            }
            finish();
        }

        private void rememberProgress() {
            if (!backfill || completed.isEmpty()) return;
            JSONObject progress = BygramAccountService.json("day", today, "cursor", cursorDay,
                    "ranges", ranges(), "published", daysPublished);
            groupPreferences().edit().putString(localGroupKey() + "_history", progress.toString()).apply();
        }
    }
}
