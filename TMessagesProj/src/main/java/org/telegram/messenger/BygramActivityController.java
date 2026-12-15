package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.tgnet.TLRPC;

import java.util.Set;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;

public final class BygramActivityController {
    private static final String ENDPOINT = "https://byxarek.site/TEST-PROJECT/BYgram/api/";
    public static final long ACTIVITY_REFRESH_MS = 7_000L;
    private static final long ACTIVITY_HEARTBEAT_MS = 7_000L;

    public interface Callback { void run(String activity); }
    private interface JsonCallback { void run(JSONObject response); }
    public interface PluginCatalogCallback { void run(JSONObject response); }
    public static void pluginCatalogRequest(int account, String repository, PluginCatalogCallback callback) {
        long userId = UserConfig.getInstance(account).getClientUserId();
        if (userId == 0) { callback.run(null); return; }
        ensureSession(account, ready -> {
            if (!ready || UserConfig.getInstance(account).getClientUserId() != userId) { callback.run(null); return; }
            request(userId, repository == null ? json("action", "plugin_submissions") : json("action", "plugin_submit", "repository", repository),
                    true, response -> { if (UserConfig.getInstance(account).getClientUserId() == userId) callback.run(response); else callback.run(null); });
        });
    }
    private static final int PEER_USER = 1;
    private static final int PEER_BOT = 2;
    private static final int PEER_GROUP = 3;
    private static final int PEER_CHANNEL = 4;
    public static final class ActivityInfo {
        public final int type;
        public final long peerId;
        public final String peerName;
        public final int peerKind;

        ActivityInfo(int type, long peerId, String peerName, int peerKind) {
            this.type = type;
            this.peerId = peerId;
            this.peerName = peerName;
            this.peerKind = peerKind;
        }

        public String text() {
            if (type == BygramActivitySettings.ACTIVITY_DIALOGS) return LocaleController.getString(R.string.BygramActivityDialogs);
            if (type == BygramActivitySettings.ACTIVITY_CHAT && peerKind == PEER_BOT) return LocaleController.formatString(R.string.BygramActivityBot, peerName);
            if (type == BygramActivitySettings.ACTIVITY_CHAT && peerKind == PEER_GROUP) return LocaleController.formatString(R.string.BygramActivityGroup, peerName);
            if (type == BygramActivitySettings.ACTIVITY_PROFILE) return LocaleController.formatString(R.string.BygramActivityProfile, peerName);
            if (peerKind == PEER_CHANNEL) return LocaleController.formatString(R.string.BygramActivityChannel, peerName);
            return LocaleController.formatString(R.string.BygramViewingChat, peerName);
        }
    }
    private static final class OwnActivity {
        final long userId;
        final int type;
        final long peerId;
        final String peerName;
        final int peerKind;
        OwnActivity(long userId, int type, long peerId, String peerName, int peerKind) { this.userId = userId; this.type = type; this.peerId = peerId; this.peerName = peerName; this.peerKind = peerKind; }
    }
    private static final class CachedActivity {
        final ActivityInfo info;
        final long loadedAt;
        CachedActivity(ActivityInfo info) { this.info = info; this.loadedAt = android.os.SystemClock.elapsedRealtime(); }
    }
    private static final OwnActivity[] ownActivities = new OwnActivity[UserConfig.MAX_ACCOUNT_COUNT];
    private static final Map<String, CachedActivity> activityCache = new HashMap<>();
    private static final Map<Long, PendingActivityBatch> pendingActivities = new HashMap<>();
    private static final Map<String, Set<Runnable>> activityCallbacks = new HashMap<>();
    private static final Map<Long, ArrayList<Utilities.Callback<Boolean>>> sessionCallbacks = new HashMap<>();
    private static final Set<Long> viewersSyncing = new HashSet<>();
    private record PendingActivityBatch(int account, Set<Long> ids) {}

    private static boolean activityFlushScheduled;
    private static boolean heartbeatScheduled;
    private static final Runnable heartbeat = new Runnable() {
        @Override public void run() {
            heartbeatScheduled = false;
            boolean active = false;
            for (int account = 0; account < ownActivities.length; account++) {
                if (ownActivities[account] != null) { sendActivity(account); active = true; }
            }
            if (active) scheduleHeartbeat();
        }
    };
    private BygramActivityController() {}

    private static SharedPreferences preferences() {
        return ApplicationLoader.applicationContext.getSharedPreferences("bygram_activity_sessions", Context.MODE_PRIVATE);
    }

    private static String key(String name, long userId) { return name + '_' + userId; }

    private static boolean hasSession(long userId) {
        SharedPreferences preferences = preferences();
        return userId > 0 && !preferences.getString(key("access", userId), "").isEmpty()
                && preferences.getLong(key("access_expires", userId), 0) > System.currentTimeMillis() / 1000 + 30;
    }

    private static void ensureSession(int account, Utilities.Callback<Boolean> callback) {
        long userId = UserConfig.getInstance(account).getClientUserId();
        if (userId <= 0 || hasSession(userId)) {
            callback.run(userId > 0);
            return;
        }
        ArrayList<Utilities.Callback<Boolean>> waiting = sessionCallbacks.computeIfAbsent(userId, id -> new ArrayList<>());
        waiting.add(callback);
        if (waiting.size() != 1) return;
        Utilities.Callback<Boolean> done = ready -> {
            sessionCallbacks.remove(userId);
            boolean sameAccount = UserConfig.getInstance(account).getClientUserId() == userId;
            for (Utilities.Callback<Boolean> waiter : waiting) waiter.run(ready && sameAccount);
        };
        refreshAccess(userId, done);
    }

    private static void authenticate(long userId, Utilities.Callback<Boolean> callback) {
        authenticate(userId, true, callback);
    }

    private static void authenticate(long userId, boolean tryAccount, Utilities.Callback<Boolean> callback) {
        request(userId, json("action", "activity_start", "user_id", userId), false, response -> {
            if (tryAccount && response != null && response.optBoolean("needs_registration")) {
                BygramAccountService.registerAccount(userId, (ok, url) -> {
                    if (ok) authenticate(userId, false, callback);
                    else callback.run(false);
                });
                return;
            }
            if (response == null || !response.optBoolean("ok")) { callback.run(false); return; }
            saveTokens(userId, response);
            callback.run(hasSession(userId));
        });
    }

    private static void refreshAccess(long userId, Utilities.Callback<Boolean> callback) {
        String refresh = preferences().getString(key("refresh", userId), "");
        if (refresh.isEmpty()) { preferences().edit().remove(key("access", userId)).apply(); authenticate(userId, callback); return; }
        request(userId, json("action", "refresh", "refresh_token", refresh), false, response -> {
            if (response == null || response.optInt("_http_status") >= 500 || response.optInt("_http_status") == 429) {
                callback.run(false);
            } else if (!response.optBoolean("ok")) {
                if (response.optInt("_http_status") != 401 && response.optInt("_http_status") != 403) {
                    callback.run(false);
                    return;
                }
                preferences().edit().remove(key("access", userId)).remove(key("refresh", userId)).apply();
                authenticate(userId, callback);
            } else {
                saveTokens(userId, response);
                callback.run(hasSession(userId));
            }
        });
    }

    private static void saveTokens(long userId, JSONObject response) {
        SharedPreferences.Editor editor = preferences().edit().putString(key("access", userId), response.optString("access_token", ""))
                .putLong(key("access_expires", userId), response.optLong("access_expires", 0));
        String refresh = response.optString("refresh_token", "");
        if (!refresh.isEmpty()) editor.putString(key("refresh", userId), refresh);
        editor.apply();
    }

    private static boolean hasAccess(int account, Runnable retry) {
        if (hasSession(UserConfig.getInstance(account).getClientUserId())) return true;
        ensureSession(account, ready -> { if (ready) retry.run(); });
        return false;
    }

    public static void setCurrentActivity(int account, int type, long dialogId, TLRPC.User user, TLRPC.Chat chat) {
        long selfId = UserConfig.getInstance(account).getClientUserId();
        if (selfId <= 0) return;
        if (!BygramActivitySettings.isActivityEnabled(account)) {
            long until = preferences().getLong(key("clear_until", selfId), 0);
            if (until > System.currentTimeMillis() && !clearRetries.containsKey(selfId)) {
                retryClear(account, selfId, Math.min(80_000L, until - System.currentTimeMillis()));
            }
            return;
        }
        if (!BygramActivitySettings.isPublicActivityEnabled(account) && BygramActivitySettings.getActivityPermissions(account).isEmpty()) return;
        if (type != BygramActivitySettings.ACTIVITY_DIALOGS && type != BygramActivitySettings.ACTIVITY_PROFILE && type != BygramActivitySettings.ACTIVITY_CHAT) return;
        if (type != BygramActivitySettings.ACTIVITY_DIALOGS && (dialogId == 0 || dialogId == selfId)) return;
        String username = user != null ? UserObject.getPublicUsername(user) : chat != null ? ChatObject.getPublicUsername(chat) : null;
        String title = username != null && !username.isEmpty() ? "@" + username
                : user != null ? UserObject.getUserName(user) : chat != null ? chat.title : "";
        if (type != BygramActivitySettings.ACTIVITY_DIALOGS && title.isEmpty()) return;
        int peerKind = user != null ? (user.bot ? PEER_BOT : PEER_USER)
                : chat != null ? (ChatObject.isChannelAndNotMegaGroup(chat) ? PEER_CHANNEL : PEER_GROUP) : 0;
        cancelClear(selfId);
        if (preferences().contains(key("clear_until", selfId))) preferences().edit().remove(key("clear_until", selfId)).apply();
        ownActivities[account] = new OwnActivity(selfId, type, dialogId, title, peerKind);
        sendActivity(account);
        scheduleHeartbeat();
    }

    private static void scheduleHeartbeat() {
        if (heartbeatScheduled) return;
        heartbeatScheduled = true;
        AndroidUtilities.runOnUIThread(heartbeat, ACTIVITY_HEARTBEAT_MS);
    }

    private static void sendActivity(int account) {
        OwnActivity activity = ownActivities[account];
        long selfId = UserConfig.getInstance(account).getClientUserId();
        if (activity == null) return;
        if (selfId != activity.userId || !BygramActivitySettings.isActivityEnabled(account)) {
            ownActivities[account] = null;
            return;
        }
        if (viewersDirty(selfId)) { syncViewers(account); return; }
        boolean publicActivity = BygramActivitySettings.isPublicActivityEnabled(account);
        int publicPermissions = BygramActivitySettings.getPublicActivityPermissions(account);
        if (publicActivity ? publicPermissions == 0 : BygramActivitySettings.getActivityPermissions(account).isEmpty()) {
            clear(account);
            return;
        }
        if (!hasAccess(account, () -> sendActivity(account))) return;
        request(selfId, json("action", "update", "activity_type", activity.type,
                "peer_id", activity.peerId, "peer_name", activity.peerName, "peer_kind", activity.peerKind,
                "public_permissions", publicActivity ? publicPermissions : JSONObject.NULL), true, null);
    }

    public static void updateViewers(int account) {
        long userId = UserConfig.getInstance(account).getClientUserId();
        if (userId <= 0) return;
        preferences().edit().putBoolean(key("viewers_dirty", userId), true).apply();
        syncViewers(account);
    }

    private static boolean viewersDirty(long userId) {
        return preferences().getBoolean(key("viewers_dirty", userId), false);
    }

    private static JSONObject viewerPayload(int account) {
        JSONArray viewers = new JSONArray();
        if (BygramActivitySettings.isPublicActivityEnabled(account)) {
            return json("action", "viewers", "viewers", viewers,
                    "public_permissions", BygramActivitySettings.getPublicActivityPermissions(account));
        }
        for (Map.Entry<Long, Integer> viewer : BygramActivitySettings.getActivityPermissions(account).entrySet()) {
            viewers.put(json("user_id", viewer.getKey(), "permissions", viewer.getValue()));
        }
        return json("action", "viewers", "viewers", viewers);
    }

    private static void syncViewers(int account) {
        long userId = UserConfig.getInstance(account).getClientUserId();
        if (userId <= 0) return;
        if (!viewersSyncing.add(userId)) return;
        if (!hasSession(userId)) {
            ensureSession(account, ready -> {
                viewersSyncing.remove(userId);
                if (ready && UserConfig.getInstance(account).getClientUserId() == userId) syncViewers(account);
            });
            return;
        }
        JSONObject payload = viewerPayload(account);
        String sent = payload.toString();
        request(userId, payload, true, response -> {
            viewersSyncing.remove(userId);
            if (UserConfig.getInstance(account).getClientUserId() != userId) return;
            if (response == null || !response.optBoolean("ok")) {
                AndroidUtilities.runOnUIThread(() -> {
                    if (UserConfig.getInstance(account).getClientUserId() == userId && viewersDirty(userId)) syncViewers(account);
                }, ACTIVITY_HEARTBEAT_MS);
                return;
            }
            if (!sent.equals(viewerPayload(account).toString())) {
                syncViewers(account);
                return;
            }
            preferences().edit().putBoolean(key("viewers_dirty", userId), false).apply();
            if (BygramActivitySettings.isActivityEnabled(account)) sendActivity(account);
        });
    }

    private static final java.util.Map<Long, Runnable> clearRetries = new java.util.HashMap<>();

    private static void cancelClear(long userId) {
        Runnable pending = clearRetries.remove(userId);
        if (pending != null) AndroidUtilities.cancelRunOnUIThread(pending);
    }

    public static void clear(int account) {
        ownActivities[account] = null;
        long userId = UserConfig.getInstance(account).getClientUserId();
        if (userId <= 0) return;
        cancelClear(userId);
        if (!hasSession(userId) && preferences().getString(key("refresh", userId), "").isEmpty()) return;
        if (!BygramActivitySettings.isActivityEnabled(account)) {
            preferences().edit().putLong(key("clear_until", userId), System.currentTimeMillis() + 80_000).apply();
        }
        retryClear(account, userId, 80_000);
    }

    private static void retryClear(int account, long userId, long duration) {
        long deadline = android.os.SystemClock.elapsedRealtime() + duration;
        Runnable attempt = new Runnable() {
            int retries;

            boolean current() {
                return clearRetries.get(userId) == this && ownActivities[account] == null
                        && UserConfig.getInstance(account).getClientUserId() == userId;
            }

            void finish(boolean ok) {
                if (!current()) {
                    clearRetries.remove(userId, this);
                    return;
                }
                if (ok || android.os.SystemClock.elapsedRealtime() >= deadline) {
                    if (preferences().contains(key("clear_until", userId))) preferences().edit().remove(key("clear_until", userId)).apply();
                    cancelClear(userId);
                } else {
                    AndroidUtilities.runOnUIThread(this, 1000L << Math.min(++retries, 4));
                }
            }

            @Override public void run() {
                if (!current() || android.os.SystemClock.elapsedRealtime() >= deadline) {
                    clearRetries.remove(userId, this);
                    return;
                }
                ensureSession(account, ready -> {
                    if (!current() || !ready) { finish(false); return; }
                    request(userId, json("action", "clear"), true,
                            response -> finish(response != null && response.optBoolean("ok")));
                });
            }
        };
        clearRetries.put(userId, attempt);
        attempt.run();
    }

    public static void clearCurrentActivity(int account, int type, long peerId) {
        OwnActivity activity = ownActivities[account];
        if (activity != null && activity.type == type && activity.peerId == peerId) clear(account);
    }

    public static void clearSettings() {
        for (int account = 0; account < UserConfig.MAX_ACCOUNT_COUNT; account++) {
            ownActivities[account] = null;
            long userId = UserConfig.getInstance(account).getClientUserId();
            if (userId <= 0 || preferences().getString(key("access", userId), "").isEmpty()
                    || preferences().getLong(key("access_expires", userId), 0) <= System.currentTimeMillis() / 1000) continue;
            request(userId, json("action", "clear"), true, null);
            request(userId, json("action", "viewers", "viewers", new JSONArray()), true, null);
        }
    }

    public static void get(int account, long ownerId, Callback callback) {
        long userId = UserConfig.getInstance(account).getClientUserId();
        if (ownerId <= 0 || userId <= 0) { callback.run(null); return; }
        ensureSession(account, ready -> {
            if (!ready) { callback.run(null); return; }
            request(userId, json("action", "activity_get", "owner_id", ownerId), true, response -> {
                ActivityInfo info = UserConfig.getInstance(account).getClientUserId() == userId
                        && response != null && response.optBoolean("ok") ? parseActivity(response) : null;
                callback.run(info == null ? null : info.text());
            });
        });
    }

    public static ActivityInfo getCachedActivity(int account, long ownerId, Runnable callback) {
        long userId = UserConfig.getInstance(account).getClientUserId();
        if (ownerId <= 0 || userId <= 0) return null;
        String key = userId + ":" + ownerId;
        CachedActivity cached = activityCache.get(key);
        if (cached != null && android.os.SystemClock.elapsedRealtime() - cached.loadedAt < ACTIVITY_REFRESH_MS) return cached.info;
        if (!activityCallbacks.containsKey(key)) {
            pendingActivities.computeIfAbsent(userId, unused -> new PendingActivityBatch(account, new HashSet<>())).ids().add(ownerId);
        }
        Set<Runnable> callbacks = activityCallbacks.computeIfAbsent(key, unused -> new HashSet<>());
        if (callback != null) callbacks.add(callback);
        if (!activityFlushScheduled && !pendingActivities.isEmpty()) {
            activityFlushScheduled = true;
            AndroidUtilities.runOnUIThread(BygramActivityController::flushActivities, 150);
        }
        return cached == null ? null : cached.info;
    }

    private static void flushActivities() {
        activityFlushScheduled = false;
        HashMap<Long, PendingActivityBatch> batches = new HashMap<>(pendingActivities);
        pendingActivities.clear();
        for (Map.Entry<Long, PendingActivityBatch> batch : batches.entrySet()) {
            long userId = batch.getKey();
            int account = batch.getValue().account();
            ArrayList<Long> ids = new ArrayList<>(batch.getValue().ids());
            if (UserConfig.getInstance(account).getClientUserId() != userId) {
                finishActivityBatch(account, userId, ids, null);
                continue;
            }
            ensureSession(account, ready -> {
                if (!ready) {
                    finishActivityBatch(account, userId, ids, null);
                    return;
                }
                request(userId, json("action", "activities", "owner_ids", new JSONArray(ids)), true,
                        response -> finishActivityBatch(account, userId, ids, response));
            });
        }
    }

    private static void finishActivityBatch(int account, long userId, ArrayList<Long> ids, JSONObject response) {
        boolean sameAccount = UserConfig.getInstance(account).getClientUserId() == userId;
        HashMap<Long, ActivityInfo> loaded = new HashMap<>();
        if (sameAccount && response != null && response.optBoolean("ok")) {
            JSONArray values = response.optJSONArray("activities");
            if (values != null) for (int i = 0; i < values.length(); i++) {
                JSONObject value = values.optJSONObject(i);
                ActivityInfo info = parseActivity(value);
                if (value != null && info != null) loaded.put(value.optLong("owner_id"), info);
            }
        }
        for (long id : ids) {
            String key = userId + ":" + id;
            if (sameAccount) activityCache.put(key, new CachedActivity(loaded.get(id)));
            Set<Runnable> callbacks = activityCallbacks.remove(key);
            if (sameAccount && callbacks != null) for (Runnable callback : callbacks) callback.run();
        }
    }

    private static ActivityInfo parseActivity(JSONObject value) {
        if (value == null || !value.optBoolean("ok", true)) return null;
        int type = value.optInt("activity_type");
        String name = value.optString("peer_name", "");
        if (type != BygramActivitySettings.ACTIVITY_DIALOGS && type != BygramActivitySettings.ACTIVITY_PROFILE && type != BygramActivitySettings.ACTIVITY_CHAT) return null;
        if (type != BygramActivitySettings.ACTIVITY_DIALOGS && name.isEmpty()) return null;
        return new ActivityInfo(type, value.optLong("peer_id"), name, value.optInt("peer_kind"));
    }

    private static JSONObject json(Object... values) {
        JSONObject result = new JSONObject();
        try {
            for (int i = 0; i < values.length; i += 2) result.put((String) values[i], values[i + 1]);
        } catch (Exception e) {
            FileLog.e(e);
        }
        return result;
    }

    private static void request(long userId, JSONObject data, boolean authenticated, JsonCallback callback) {
        BygramNetwork.enqueue(BygramNetwork.ACTIVITY, 18_000, remainingMs -> {
            String token = authenticated ? preferences().getString(key("access", userId), "") : "";
            if (authenticated && token.isEmpty()) throw new IllegalStateException("Missing BYgram access token");
            if ("activity_start".equals(data.optString("action"))) {
                token = BygramAccountService.accountToken(userId);
            }
            BygramNetwork.JsonResponse result = BygramNetwork.post(ENDPOINT, data, token, true, 1_000_000, remainingMs);
            if (result == null || result.body() == null) return null;
            JSONObject response = result.body();
            return response.put("_http_status", result.status());
        }, response -> {
            if (callback != null) callback.run(response);
        });
    }

}
