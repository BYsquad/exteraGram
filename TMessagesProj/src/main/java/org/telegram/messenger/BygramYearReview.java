package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.RequestDelegate;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

/** An account-scoped summary of the cloud history available in Telegram. */
public final class BygramYearReview extends BaseController implements NotificationCenter.NotificationCenterDelegate {
    private static final BygramYearReview[] instances = new BygramYearReview[UserConfig.MAX_ACCOUNT_COUNT];
    private static final int PAGE = 100;
    private static final long PAGE_DELAY = 300;
    private static final long REQUEST_TIMEOUT = 45_000;
    private static final long CHECKPOINT_MAX_AGE = 24 * 60 * 60 * 1000L;
    private static final int CHECKPOINT_PAGES = 16;
    private static final long RETRY_DELAY = 20_000;
    private static final long SYNC_RETRY_DELAY = 30_000;
    private static final int SYNC_BATCH = 20;
    private static final int[] EVENTS = {
            NotificationCenter.didReceiveNewMessages, NotificationCenter.messageReceivedByServer,
            NotificationCenter.messagesDeleted, NotificationCenter.replaceMessagesObjects,
            NotificationCenter.removeAllMessagesFromDialog, NotificationCenter.appDidLogout
    };

    public static BygramYearReview get(int account) {
        BygramYearReview instance = instances[account];
        if (instance == null || instance.selfId != UserConfig.getInstance(account).getClientUserId()) {
            if (instance != null) instance.close();
            instances[account] = instance = new BygramYearReview(account);
        }
        return instance;
    }

    public static void setForeground(int account, boolean foreground) {
        if (foreground && UserConfig.getInstance(account).isClientActivated()) {
            get(account).setRunning(true);
        } else if (instances[account] != null) {
            instances[account].setRunning(false);
        }
    }

    public static final class Totals {
        public long messages, voices, photos, videos, stickers, gifts;
        public double voiceSeconds;

        private Totals() {}

        private Totals(Totals source) {
            add(source);
        }

        private void add(Totals other) {
            messages += other.messages;
            voices += other.voices;
            voiceSeconds += other.voiceSeconds;
            photos += other.photos;
            videos += other.videos;
            stickers += other.stickers;
            gifts += other.gifts;
        }

        private void add(TLRPC.Message message) {
            if (!(message instanceof TLRPC.TL_message)) return;
            if (message.media instanceof TLRPC.TL_messageMediaWebPage) return;
            if (message.media instanceof TLRPC.TL_messageMediaPhoto) {
                photos++;
            } else if (MessageObject.isVoiceMessage(message)) {
                voices++;
                TLRPC.Document document = MessageObject.getDocument(message);
                if (document != null) {
                    for (TLRPC.DocumentAttribute attribute : document.attributes) {
                        if (attribute instanceof TLRPC.TL_documentAttributeAudio && attribute.voice) {
                            voiceSeconds += Math.max(0, attribute.duration);
                            break;
                        }
                    }
                }
            } else if (MessageObject.isVideoMessage(message) || MessageObject.isRoundVideoMessage(message)) {
                videos++;
            } else if (MessageObject.isStickerMessage(message) || MessageObject.isAnimatedStickerMessage(message)) {
                stickers++;
            }
        }

        private void write(JSONArray snapshot) throws JSONException {
            snapshot.put(messages).put(voices).put(photos).put(videos).put(stickers).put(gifts).put(voiceSeconds);
        }

        private static Totals read(JSONArray snapshot, int offset) throws JSONException {
            Totals totals = new Totals();
            totals.messages = snapshot.getLong(offset);
            totals.voices = snapshot.getLong(offset + 1);
            totals.photos = snapshot.getLong(offset + 2);
            totals.videos = snapshot.getLong(offset + 3);
            totals.stickers = snapshot.getLong(offset + 4);
            totals.gifts = snapshot.getLong(offset + 5);
            totals.voiceSeconds = snapshot.getDouble(offset + 6);
            return totals;
        }
    }

    public record Review(Totals sent, Totals received, int firstId, int lastId) {
        private boolean hasActivity() {
            return sent.messages + received.messages + sent.gifts + received.gifts > 0;
        }
    }
    private record SharedReview(int date, Review review) {
        static SharedReview read(JSONArray entry) throws JSONException {
            JSONArray data = entry.getJSONArray(2);
            if (data.optInt(14) != 2) return null;
            Totals sent = Totals.read(data, 0), received = Totals.read(data, 7);
            Review review = entry.getBoolean(1) ? new Review(received, sent, 0, 0) : new Review(sent, received, 0, 0);
            return new SharedReview(entry.getInt(0), review);
        }
    }
    public record Contact(long id, long messages) {}
    public record AccountReview(Totals sent, long giftsReceived, List<Contact> contacts) {}

    private static boolean isGift(TLRPC.MessageAction action) {
        if (action instanceof TLRPC.TL_messageActionStarGift gift) {
            return !gift.refunded && !gift.auction_acquired && gift.gift_msg_id == 0;
        }
        if (action instanceof TLRPC.TL_messageActionStarGiftUnique gift) {
            return gift.transferred && !gift.upgrade && !gift.refunded && !gift.craft && !gift.from_offer;
        }
        return action instanceof TLRPC.TL_messageActionGiftPremium
                || action instanceof TLRPC.TL_messageActionGiftStars
                || action instanceof TLRPC.TL_messageActionGiftTon;
    }

    static int yearStart(int year) {
        Calendar date = Calendar.getInstance(TimeZone.getTimeZone("Europe/Moscow"));
        date.clear();
        date.set(year, Calendar.JANUARY, 1);
        return (int) (date.getTimeInMillis() / 1000);
    }

    private static final class Scan {
        final Totals sent, received;
        final int afterId;
        int offset, firstId, lastId, newestDate, oldestDate, pages;
        boolean invalidated, newerMessages, hasHistory;

        Scan(Review previous) {
            this(previous, previous == null ? 0 : previous.lastId());
        }

        Scan(Review previous, int afterId) {
            this.afterId = afterId;
            hasHistory = previous != null && previous.lastId() != 0;
            firstId = previous == null ? Integer.MAX_VALUE : previous.firstId();
            lastId = previous == null ? 0 : previous.lastId();
            sent = previous == null ? new Totals() : new Totals(previous.sent());
            received = previous == null ? new Totals() : new Totals(previous.received());
        }
    }

    private static final class Conversation {
        final long id;
        TLRPC.InputPeer peer;
        Boolean exists;
        Review review;
        SharedReview sharedReview;
        Scan scan;
        boolean channel, listed, needsFullScan = true;
        long retryAt;

        Conversation(long id) {
            this.id = id;
        }
    }

    private final long selfId;
    private final SharedPreferences sharedReviews, checkpoints;
    private final int from = yearStart(2026), until = yearStart(2027);
    private final Map<Long, Conversation> conversations = new HashMap<>();
    private final LinkedHashSet<Conversation> pending = new LinkedHashSet<>();
    private final LinkedHashSet<Runnable> listeners = new LinkedHashSet<>();
    private final Runnable nextPage = this::runNext;
    private final Runnable sync = this::syncReviews;
    private final LinkedHashMap<Conversation, Review> syncPending = new LinkedHashMap<>();
    private boolean foreground, closed, busy, dialogsDone, ready, accountReviewOpen;
    private boolean syncing, syncScheduled;
    private long openChat;
    private long syncRetryAt, nextLookupAt;
    private int folder, dialogOffsetId, dialogOffsetDate;
    private long dialogsRetryAt, floodWaitUntil, scheduledAt = Long.MAX_VALUE;
    private Runnable requestTimeout;
    private int requestId;
    private long priorityId, scanningDialogId;
    private TLRPC.InputPeer dialogOffsetPeer = new TLRPC.TL_inputPeerEmpty();

    private BygramYearReview(int account) {
        super(account);
        selfId = getUserConfig().getClientUserId();
        sharedReviews = preferences(selfId);
        long now = SystemClock.elapsedRealtime();
        long savedAt = sharedReviews.getLong("limit_elapsed", -1);
        long wait = sharedReviews.getLong("limit_ms", 0);
        long boot = System.currentTimeMillis() - now;
        boolean sameBoot = Math.abs(boot - (sharedReviews.getLong("limit_wall", 0) - savedAt)) < 60_000;
        long elapsed = sameBoot && savedAt >= 0 && now >= savedAt ? now - savedAt
                : Math.max(0, System.currentTimeMillis() - sharedReviews.getLong("limit_wall", 0));
        if (elapsed < wait) floodWaitUntil = now + wait - elapsed;
        paused = sharedReviews.getBoolean("paused", false);
        pageInterval = sharedReviews.getLong("interval", PAGE_DELAY);
        checkpoints = ApplicationLoader.applicationContext.getSharedPreferences("bygram_year_2026_progress_" + selfId, Context.MODE_PRIVATE);
        for (int event : EVENTS) getNotificationCenter().addObserver(this, event);
    }

    private void close() {
        closed = true;
        setRunning(false);
        checkpoints.edit().clear().apply();
        for (int event : EVENTS) getNotificationCenter().removeObserver(this, event);
        listeners.clear();
        if (instances[currentAccount] == this) instances[currentAccount] = null;
    }

    private void setRunning(boolean running) {
        foreground = running;
        AndroidUtilities.cancelRunOnUIThread(nextPage);
        AndroidUtilities.cancelRunOnUIThread(sync);
        syncScheduled = false;
        scheduledAt = Long.MAX_VALUE;
        if (running) {
            schedule(PAGE_DELAY);
            scheduleSync();
        } else {
            cancelScanRequest();
        }
    }

    private void cancelScanRequest() {
        if (requestTimeout == null) return;
        AndroidUtilities.cancelRunOnUIThread(requestTimeout);
        requestTimeout = null;
        getConnectionsManager().cancelRequest(requestId, true);
        busy = false;
        setScanningDialog(0);
    }

    public void watchAccount(boolean watching) {
        accountReviewOpen = watching;
        if (!watching && (priorityId == 0 || scanningDialogId != priorityId)) {
            cancelScanRequest();
        }
        schedule(0);
    }

    public void releasePriority(long id) {
        if (priorityId != id) return;
        priorityId = 0;
        if (!accountReviewOpen) cancelScanRequest();
    }

    public void addListener(Runnable listener) {
        listeners.add(listener);
    }

    public void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    private void publish() {
        for (Runnable listener : new ArrayList<>(listeners)) listener.run();
    }

    public boolean hasConversation(long id) {
        Conversation conversation = conversations.get(id);
        return conversation != null && Boolean.TRUE.equals(conversation.exists);
    }

    public void prioritize(long id) {
        if (id == selfId) return;
        if (!DialogObject.isUserDialog(id)) return;
        if (!accountReviewOpen && scanningDialogId != id) cancelScanRequest();
        priorityId = id;
        Conversation conversation = conversation(id);
        if (conversation.exists == null || conversation.review == null && Boolean.TRUE.equals(conversation.exists)) {
            pending.add(conversation);
        }
        if (conversation.sharedReview == null && canShare(id)) {
            syncPending.putIfAbsent(conversation, null);
            scheduleSync();
        }
        schedule(0);
    }

    public Review getReview(long id) {
        Conversation conversation = conversations.get(id);
        if (conversation == null || Boolean.FALSE.equals(conversation.exists)) return null;
        if (conversation.sharedReview != null && (conversation.review == null || !conversation.review.hasActivity()) && canShare(id)) {
            return conversation.sharedReview.review();
        }
        return conversation.review;
    }

    public int getNoticeDate(long id) {
        Conversation conversation = conversations.get(id);
        if (conversation == null || Boolean.FALSE.equals(conversation.exists) || !canShare(id)) return 0;
        return rememberNotice(conversation);
    }

    private static SharedPreferences preferences(long userId) {
        return ApplicationLoader.applicationContext.getSharedPreferences("bygram_chat_year_2026_" + userId, Context.MODE_PRIVATE);
    }

    static int savedNoticeDate(long userId, long dialogId) {
        return preferences(userId).getInt("notice_" + dialogId, 0);
    }

    private int rememberNotice(Conversation conversation) {
        String key = "notice_" + conversation.id;
        int date = sharedReviews.getInt(key, 0);
        if (date != 0) return date;
        if (conversation.sharedReview != null) {
            date = conversation.sharedReview.date();
        } else if (conversation.review != null && conversation.review.hasActivity()) {
            date = getConnectionsManager().getCurrentTime();
        }
        if (date > 0) {
            sharedReviews.edit().putInt(key, date).apply();
            BygramSystemNotices.changed(currentAccount, conversation.id, date,
                    LocaleController.getString(R.string.BygramYearReadyPreview), true);
        }
        return date;
    }

    public boolean isWaitingForHistory(long id) {
        Conversation conversation = conversations.get(id);
        return conversation == null || conversation.exists == null;
    }

    public int getProgressBasisPoints(long id) {
        if (id == selfId) {
            if (!dialogsDone) return -1;
            int total = 0;
            long progress = 0;
            for (Conversation conversation : conversations.values()) {
                if (!conversation.listed) continue;
                total++;
                progress += conversation.review != null ? 10_000 : Math.max(0, historyProgress(conversation.scan));
            }
            return ready ? 10_000 : total == 0 ? -1 : (int) Math.min(9_999, progress / total);
        }
        Conversation conversation = conversations.get(id);
        return historyProgress(conversation == null ? null : conversation.scan);
    }

    private boolean paused;
    private long pageInterval;

    public boolean isPaused() { return paused; }

    public void setPaused(boolean value) {
        paused = value;
        sharedReviews.edit().putBoolean("paused", value).apply();
        if (paused) {
            AndroidUtilities.cancelRunOnUIThread(nextPage);
            scheduledAt = Long.MAX_VALUE;
            cancelScanRequest();
        } else {
            schedule(0);
        }
        publish();
    }

    public String getProgressStatus(long id) {
        if (paused) return LocaleController.getString(R.string.BygramReviewPaused);
        if (floodWaitUntil > SystemClock.elapsedRealtime()) {
            return LocaleController.getString(R.string.BygramYearRateLimited) + " · " +
                    android.text.format.DateFormat.getTimeFormat(ApplicationLoader.applicationContext)
                            .format(new java.util.Date(System.currentTimeMillis() + floodWaitUntil - SystemClock.elapsedRealtime()));
        }
        if (scanningDialogId != 0 && (id == selfId || id == scanningDialogId)) {
            String name = BygramChatPrivacy.hidesNotification(currentAccount, scanningDialogId)
                    ? "" : DialogObject.getName(currentAccount, scanningDialogId);
            if (!name.isEmpty()) return LocaleController.formatString(R.string.BygramYearScanningChat, name);
            return LocaleController.getString(R.string.BygramYearScanningHistory);
        }
        if (id == selfId && !dialogsDone) {
            return LocaleController.getString(folder == 0
                    ? R.string.BygramYearListingDialogs : R.string.BygramYearListingArchive);
        }
        return LocaleController.getString(R.string.BygramYearWaitingForHistory);
    }

    private int historyProgress(Scan scan) {
        if (scan == null || scan.newestDate <= from) return -1;
        int start = Math.min(until, scan.newestDate);
        return (int) Math.min(9_999, 10_000L * (start - Math.min(start, scan.oldestDate)) / (start - from));
    }

    public void watchChat(long id, boolean watching) {
        if (watching) {
            openChat = id;
            prioritize(id);
        } else if (openChat == id) {
            openChat = 0;
            releasePriority(id);
        }
    }

    private boolean canShare(long id) {
        return id != selfId && DialogObject.isUserDialog(id)
                && BygramFlame.supportsPeer(getMessagesController().getUser(id))
                && !UserObject.isService(id)
                && !BygramChatPrivacy.hidesNotification(currentAccount, id);
    }

    void checkSharedNotices(java.util.Iterator<Long> peers, java.util.function.BooleanSupplier running, Runnable done) {
        if (closed || !running.getAsBoolean()) return;
        JSONArray batch = new JSONArray();
        while (peers.hasNext() && batch.length() < SYNC_BATCH) {
            long peer = peers.next();
            if (canShare(peer) && savedNoticeDate(selfId, peer) == 0) {
                batch.put(new JSONArray().put(peer).put(JSONObject.NULL));
            }
        }
        if (batch.length() == 0) {
            done.run();
            return;
        }
        BygramAccountService.yearReviewRequest(selfId, batch, response -> {
            if (closed || !running.getAsBoolean()) return;
            JSONObject results = response == null || !response.optBoolean("ok") ? null : response.optJSONObject("reviews");
            if (results == null) {
                done.run();
                return;
            }
            boolean changed = false;
            for (int i = 0; i < batch.length(); i++) {
                long peer = batch.optJSONArray(i).optLong(0);
                JSONArray row = results.optJSONArray(Long.toString(peer));
                if (row == null || !canShare(peer)) continue;
                try {
                    SharedReview review = SharedReview.read(row);
                    if (review == null) continue;
                    Conversation conversation = conversation(peer);
                    conversation.sharedReview = review;
                    sharedReviews.edit().putString(Long.toString(peer), row.toString()).apply();
                    rememberNotice(conversation);
                    changed = true;
                } catch (JSONException error) {
                    FileLog.e(error);
                }
            }
            if (changed) publish();
            AndroidUtilities.runOnUIThread(() -> checkSharedNotices(peers, running, done), 1100);
        });
    }

    private void scheduleSync() {
        if (closed || !foreground || syncing || syncScheduled) return;
        long at = syncRetryAt;
        if (syncPending.isEmpty()) {
            Conversation active = conversations.get(openChat);
            if (active == null || active.sharedReview != null || !canShare(openChat)) return;
            at = Math.max(at, nextLookupAt);
        }
        syncScheduled = true;
        AndroidUtilities.runOnUIThread(sync, Math.max(750, at - SystemClock.elapsedRealtime()));
    }

    private void syncReviews() {
        syncScheduled = false;
        if (closed || !foreground || syncing) return;
        JSONArray data = new JSONArray();
        LinkedHashMap<Conversation, Review> batch = new LinkedHashMap<>();
        if (canShare(openChat)) {
            Conversation active = conversation(openChat);
            if (active.sharedReview == null) batch.put(active, syncPending.get(active));
        }
        syncPending.entrySet().removeIf(entry -> !canShare(entry.getKey().id));
        for (Map.Entry<Conversation, Review> entry : syncPending.entrySet()) {
            if (batch.size() >= SYNC_BATCH) break;
            batch.put(entry.getKey(), entry.getValue());
        }
        if (batch.isEmpty()) return;
        for (Map.Entry<Conversation, Review> entry : batch.entrySet()) {
            Review review = entry.getValue();
            JSONArray row = new JSONArray().put(entry.getKey().id);
            if (review == null) {
                row.put(JSONObject.NULL);
            } else {
                JSONArray snapshot = new JSONArray();
                try {
                    review.sent().write(snapshot);
                    review.received().write(snapshot);
                    snapshot.put(2);
                } catch (JSONException error) {
                    FileLog.e(error);
                    syncPending.remove(entry.getKey(), review);
                    continue;
                }
                row.put(snapshot);
            }
            data.put(row);
        }
        if (data.length() == 0) return;
        syncing = true;
        BygramAccountService.yearReviewRequest(selfId, data, response -> {
            if (closed) return;
            syncing = false;
            JSONObject results = response == null ? null : response.optJSONObject("reviews");
            long now = SystemClock.elapsedRealtime();
            nextLookupAt = now + SYNC_RETRY_DELAY;
            boolean changed = false;
            if (results != null && response.optBoolean("ok")) {
                SharedPreferences.Editor cache = sharedReviews.edit();
                for (Map.Entry<Conversation, Review> entry : batch.entrySet()) {
                    Conversation conversation = entry.getKey();
                    syncPending.remove(conversation, entry.getValue());
                    String key = Long.toString(conversation.id);
                    JSONArray dataRow = results.optJSONArray(key);
                    if (dataRow == null || !canShare(conversation.id)) continue;
                    try {
                        String value = dataRow.toString();
                        if (!value.equals(sharedReviews.getString(key, ""))) {
                            SharedReview review = SharedReview.read(dataRow);
                            if (review != null) {
                                conversation.sharedReview = review;
                                cache.putString(key, value);
                                rememberNotice(conversation);
                                changed = true;
                            }
                        }
                    } catch (JSONException error) {
                        FileLog.e(error);
                    }
                }
                if (changed) cache.apply();
                syncRetryAt = 0;
            } else {
                syncRetryAt = now + SYNC_RETRY_DELAY;
            }
            if (changed) publish();
            scheduleSync();
        });
    }

    public AccountReview getAccountReview() { return getAccountReview(false); }

    public List<TLRPC.InputPeer> messagePeers(boolean excludePrivate) {
        List<TLRPC.InputPeer> peers = new ArrayList<>();
        for (Conversation chat : conversations.values()) {
            if (!chat.listed || excludePrivate && BygramChatPrivacy.hidesNotification(currentAccount, chat.id)) continue;
            peers.add(chat.peer != null ? chat.peer : getMessagesController().getInputPeer(chat.id));
        }
        return peers;
    }

    public record SentCount(int messages, boolean approximate) {}

    public static void countSent(ConnectionsManager manager, int guid, TLRPC.InputPeer peer, boolean annual,
                                 Utilities.Callback<SentCount> callback) {
        if (peer == null || peer instanceof TLRPC.TL_inputPeerEmpty) {
            callback.run(null);
            return;
        }
        TLRPC.TL_messages_search request = new TLRPC.TL_messages_search();
        request.peer = peer;
        request.q = "";
        request.filter = new TLRPC.TL_inputMessagesFilterEmpty();
        request.from_id = new TLRPC.TL_inputPeerSelf();
        request.saved_reaction = null;
        request.limit = 1;
        if (annual) {
            request.min_date = yearStart(2026) - 1;
            request.max_date = yearStart(2027);
        }
        int id = manager.sendRequest(request, (result, error) -> {
            SentCount value = null;
            if (result instanceof TLRPC.messages_Messages history && !(history instanceof TLRPC.TL_messages_messagesNotModified)) {
                value = new SentCount(Math.max(history.count, history.messages.size()), history.inexact);
            }
            SentCount count = value;
            AndroidUtilities.runOnUIThread(() -> callback.run(count));
        });
        manager.bindRequestToGuid(id, guid);
    }

    public AccountReview getAccountReview(boolean excludePrivate) {
        if (!ready) return null;
        Totals sent = new Totals();
        long giftsReceived = 0;
        ArrayList<Contact> top = new ArrayList<>();
        for (Conversation conversation : conversations.values()) {
            Review review = conversation.review;
            if (!conversation.listed || review == null) continue;
            if (excludePrivate && BygramChatPrivacy.hidesNotification(currentAccount, conversation.id)) continue;
            sent.add(review.sent());
            if (conversation.id != selfId) giftsReceived += review.received().gifts;
            TLRPC.User user = DialogObject.isUserDialog(conversation.id) ? getMessagesController().getUser(conversation.id) : null;
            long messages = review.sent().messages + review.received().messages;
            if (messages > 0 && conversation.id != selfId && user != null && !user.bot
                    && !UserObject.isDeleted(user) && !UserObject.isService(user.id)
                    && !BygramChatPrivacy.isHidden(currentAccount, user.id)
                    && !BygramChatPrivacy.isProtected(currentAccount, user.id)) {
                top.add(new Contact(user.id, messages));
            }
        }
        top.sort(Comparator.comparingLong(Contact::messages).reversed().thenComparingLong(Contact::id));
        return new AccountReview(sent, giftsReceived, Collections.unmodifiableList(top.subList(0, Math.min(10, top.size()))));
    }

    public void getSpyCounts(long id, Utilities.Callback<long[]> callback) {
        if (!hasConversation(id) || !BygramSpyMode.isHistoryAllowed(currentAccount, id)) {
            callback.run(null);
            return;
        }
        getMessagesStorage().loadBygramYearDeletedCounts(id, from, until, callback);
    }

    private Conversation conversation(long id) {
        return conversations.computeIfAbsent(id, peer -> {
            Conversation conversation = new Conversation(peer);
            String shared = sharedReviews.getString(Long.toString(peer), "");
            if (!shared.isEmpty()) {
                try {
                    conversation.sharedReview = SharedReview.read(new JSONArray(shared));
                } catch (JSONException error) {
                    FileLog.e(error);
                }
            }
            return conversation;
        });
    }

    private void schedule(long delay) {
        if (!foreground || busy || closed || !accountReviewOpen && priorityId == 0) return;
        long now = SystemClock.elapsedRealtime();
        if (paused) return;
        long at = Math.max(now + (delay == PAGE_DELAY ? pageInterval : delay), floodWaitUntil);
        if (scheduledAt <= at) return;
        AndroidUtilities.cancelRunOnUIThread(nextPage);
        scheduledAt = at;
        AndroidUtilities.runOnUIThread(nextPage, at - now);
    }

    private void sendScanRequest(TLObject request, Conversation conversation, RequestDelegate callback) {
        busy = true;
        Runnable timeout = () -> {
            long retryAt = SystemClock.elapsedRealtime() + RETRY_DELAY;
            if (conversation == null) dialogsRetryAt = retryAt;
            else conversation.retryAt = retryAt;
            cancelScanRequest();
            FileLog.d("BYgram year review timed out: " + request.getClass().getSimpleName());
            schedule(PAGE_DELAY);
        };
        requestTimeout = timeout;
        requestId = getConnectionsManager().sendRequest(request, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (closed || requestTimeout != timeout) return;
            requestTimeout = null;
            AndroidUtilities.cancelRunOnUIThread(timeout);
            busy = false;
            if (error != null && error.code == 420) {
                int seconds = Utilities.parseInt(error.text);
                long elapsed = SystemClock.elapsedRealtime();
                long wait = Math.max(2, seconds) * 1000L;
                floodWaitUntil = elapsed + wait;
                pageInterval = Math.min(8000, pageInterval * 2);
                sharedReviews.edit().putLong("limit_ms", wait).putLong("limit_elapsed", elapsed)
                        .putLong("limit_wall", System.currentTimeMillis()).putLong("interval", pageInterval).apply();
                FileLog.d("BYgram year review paused by Telegram for " + Math.max(2, seconds) + "s");
                publish();
                schedule(PAGE_DELAY);
                return;
            }
            if (error == null && pageInterval > PAGE_DELAY) {
                pageInterval = Math.max(PAGE_DELAY, pageInterval - 50);
                if (pageInterval == PAGE_DELAY) sharedReviews.edit().remove("interval").apply();
            }
            callback.run(response, error);
        }), ConnectionsManager.RequestFlagFailOnServerErrors);
        AndroidUtilities.runOnUIThread(timeout, REQUEST_TIMEOUT);
    }

    private void runNext() {
        scheduledAt = Long.MAX_VALUE;
        if (paused || !foreground || busy || closed) return;
        long now = SystemClock.elapsedRealtime();
        if (now < floodWaitUntil) {
            schedule(0);
            return;
        }
        if (floodWaitUntil != 0) {
            sharedReviews.edit().remove("limit_ms").remove("limit_elapsed").remove("limit_wall").apply();
            floodWaitUntil = 0;
            publish();
        }
        Conversation priority = conversations.get(priorityId);
        if (priority != null && pending.contains(priority) && priority.retryAt <= now) {
            loadHistory(priority);
            return;
        }
        if (!accountReviewOpen) {
            if (priority != null && pending.contains(priority)) {
                schedule(Math.max(PAGE_DELAY, priority.retryAt - now));
            }
            return;
        }
        if (!dialogsDone && dialogsRetryAt <= now) {
            loadDialogs();
            return;
        }
        long retry = dialogsDone ? Long.MAX_VALUE : dialogsRetryAt;
        for (Conversation conversation : pending) {
            if (conversation.retryAt <= now) {
                loadHistory(conversation);
                return;
            }
            retry = Math.min(retry, conversation.retryAt);
        }
        if (!ready && dialogsDone && conversations.values().stream().noneMatch(c -> c.listed && c.review == null)) {
            ready = true;
            publish();
        }
        if (retry != Long.MAX_VALUE) schedule(Math.max(PAGE_DELAY, retry - now));
    }

    private void loadDialogs() {
        setScanningDialog(0);
        TLRPC.TL_messages_getDialogs request = new TLRPC.TL_messages_getDialogs();
        request.flags |= 2;
        request.folder_id = folder;
        request.offset_id = dialogOffsetId;
        request.offset_date = dialogOffsetDate;
        request.offset_peer = dialogOffsetPeer;
        request.exclude_pinned = dialogOffsetId != 0;
        request.limit = PAGE;
        sendScanRequest(request, null, (response, error) -> {
            if (!(response instanceof TLRPC.messages_Dialogs dialogs) || response instanceof TLRPC.TL_messages_dialogsNotModified) {
                dialogsRetryAt = SystemClock.elapsedRealtime() + RETRY_DELAY;
                schedule(PAGE_DELAY);
                return;
            }
            dialogsRetryAt = 0;
            getMessagesController().putUsers(dialogs.users, false);
            getMessagesController().putChats(dialogs.chats, false);

            TLRPC.Dialog last = null;
            Map<Long, TLRPC.Message> topMessages = new HashMap<>();
            for (TLRPC.Message message : dialogs.messages) {
                topMessages.put(MessageObject.getDialogId(message), message);
            }
            for (TLRPC.Dialog dialog : dialogs.dialogs) {
                if (!(dialog instanceof TLRPC.TL_dialog) || dialog.peer == null) continue;
                long id = MessageObject.getPeerId(dialog.peer);
                TLRPC.Message top = topMessages.get(id);
                if (top != null && top.id == dialog.top_message && !dialog.pinned) last = dialog;
                Conversation conversation = conversation(id);
                conversation.peer = getMessagesController().getInputPeer(dialog.peer);
                conversation.channel = dialog.peer.channel_id != 0;
                conversation.listed = true;
                if (top != null && !(top instanceof TLRPC.TL_messageEmpty) && top.id == dialog.top_message
                        && conversation.exists == null) {
                    conversation.exists = true;
                    if (conversation.scan == null && !pending.contains(conversation)) {
                        if (top.date < from) {
                            conversation.review = new Review(new Totals(), new Totals(), Integer.MAX_VALUE, 0);
                        } else {
                            restoreCheckpoint(conversation, top.id);
                        }
                    }
                }
                if (conversation.review == null) pending.add(conversation);
            }
            if (dialogs instanceof TLRPC.TL_messages_dialogsSlice && last != null
                    && (dialogOffsetId != last.top_message || !MessageObject.peersEqual(
                            dialogOffsetPeer, getMessagesController().getInputPeer(last.peer)))) {
                dialogOffsetId = last.top_message;
                dialogOffsetDate = topMessages.get(MessageObject.getPeerId(last.peer)).date;
                dialogOffsetPeer = getMessagesController().getInputPeer(last.peer);
            } else if (folder == 0) {
                folder = 1;
                dialogOffsetId = dialogOffsetDate = 0;
                dialogOffsetPeer = new TLRPC.TL_inputPeerEmpty();
            } else {
                dialogsDone = true;
            }
            publish();
            schedule(PAGE_DELAY);
        });
    }

    private void setScanningDialog(long id) {
        if (scanningDialogId == id) return;
        scanningDialogId = id;
        publish();
    }

    private void loadHistory(Conversation conversation) {
        setScanningDialog(conversation.id);
        if (conversation.scan == null) {
            conversation.scan = new Scan(conversation.needsFullScan ? null : conversation.review);
            conversation.needsFullScan = false;
        }
        Scan scan = conversation.scan;
        TLRPC.TL_messages_getHistory request = new TLRPC.TL_messages_getHistory();
        request.peer = conversation.peer != null ? conversation.peer : getMessagesController().getInputPeer(conversation.id);
        request.limit = PAGE;
        request.offset_id = scan.offset;
        request.min_id = scan.afterId;
        sendScanRequest(request, conversation, (response, error) -> {
            if (scan.invalidated) {
                conversation.scan = null;
            } else if (response instanceof TLRPC.messages_Messages history) {
                applyHistory(conversation, scan, history);
            } else if (error != null && ("CHANNEL_PRIVATE".equals(error.text) || "CHANNEL_INVALID".equals(error.text)
                    || "PEER_ID_INVALID".equals(error.text) || "USER_DEACTIVATED".equals(error.text)
                    || "CHAT_ID_INVALID".equals(error.text))) {
                finish(conversation, new Scan(null), false);
            } else {
                conversation.retryAt = SystemClock.elapsedRealtime() + RETRY_DELAY;
                setScanningDialog(0);
            }
            schedule(PAGE_DELAY);
        });
    }

    private void restoreCheckpoint(Conversation conversation, int topId) {
        String key = Long.toString(conversation.id);
        String value = checkpoints.getString(key, null);
        if (value == null) return;
        try {
            JSONArray saved = new JSONArray(value);
            long age = System.currentTimeMillis() - saved.getLong(20);
            if (saved.getInt(15) == topId && age >= 0 && age < CHECKPOINT_MAX_AGE) {
                Review review = new Review(Totals.read(saved, 0), Totals.read(saved, 7), saved.getInt(14), topId);
                int offset = saved.getInt(16);
                if (offset == 0) {
                    conversation.review = review;
                } else {
                    Scan scan = new Scan(review, 0);
                    scan.offset = offset;
                    scan.newestDate = saved.getInt(17);
                    scan.oldestDate = saved.getInt(18);
                    scan.newerMessages = saved.getBoolean(19);
                    conversation.scan = scan;
                }
                conversation.needsFullScan = false;
                return;
            }
        } catch (JSONException error) {
            FileLog.e(error);
        }
        checkpoints.edit().remove(key).apply();
    }

    private void saveCheckpoint(Conversation conversation, Scan scan, boolean complete) {
        if (!conversation.listed || scan.lastId <= 0 || (!complete && scan.afterId != 0)) return;
        try {
            JSONArray saved = new JSONArray();
            scan.sent.write(saved);
            scan.received.write(saved);
            saved.put(scan.firstId).put(scan.lastId).put(complete ? 0 : scan.offset)
                    .put(scan.newestDate).put(scan.oldestDate).put(scan.newerMessages).put(System.currentTimeMillis());
            checkpoints.edit().putString(Long.toString(conversation.id), saved.toString()).apply();
        } catch (JSONException error) {
            FileLog.e(error);
        }
    }

    private void applyHistory(Conversation conversation, Scan scan, TLRPC.messages_Messages history) {
        int next = Integer.MAX_VALUE;
        boolean reachedStart = false;
        for (TLRPC.Message message : history.messages) {
            if (message.id <= scan.afterId || scan.offset != 0 && message.id >= scan.offset) continue;
            next = Math.min(next, message.id);
            if (message instanceof TLRPC.TL_messageEmpty) continue;
            scan.hasHistory = true;
            scan.newestDate = Math.max(scan.newestDate, message.date);
            scan.oldestDate = scan.oldestDate == 0 ? message.date : Math.min(scan.oldestDate, message.date);
            if (message.date < from) reachedStart = true;
            if (message.date < from || message.date >= until) continue;
            scan.firstId = Math.min(scan.firstId, message.id);
            scan.lastId = Math.max(scan.lastId, message.id);
            boolean outgoing = message.out || conversation.id == selfId || MessageObject.getPeerId(message.from_id) == selfId;
            // Telegram's history total also includes service messages, including gifts.
            (outgoing ? scan.sent : scan.received).messages++;
            if (isGift(message.action)) {
                TLRPC.Peer sender = null;
                TLRPC.Peer recipient = null;
                if (message.action instanceof TLRPC.TL_messageActionStarGift gift) {
                    sender = gift.from_id;
                    recipient = gift.to_id;
                } else if (message.action instanceof TLRPC.TL_messageActionStarGiftUnique gift) {
                    sender = gift.from_id;
                    recipient = gift.peer;
                }
                if (sender != null) outgoing = MessageObject.getPeerId(sender) == selfId;
                if (outgoing && (recipient == null || MessageObject.getPeerId(recipient) != selfId)) {
                    scan.sent.gifts++;
                } else if (!outgoing && (recipient == null ? DialogObject.isUserDialog(conversation.id)
                        : MessageObject.getPeerId(recipient) == selfId)) {
                    scan.received.gifts++;
                }
            } else {
                (outgoing ? scan.sent : scan.received).add(message);
            }
        }
        if (scan.hasHistory && !Boolean.TRUE.equals(conversation.exists)) {
            conversation.exists = true;
        }
        if (reachedStart || next == Integer.MAX_VALUE) {
            finish(conversation, scan, scan.hasHistory);
        } else {
            scan.offset = next;
            if (++scan.pages % CHECKPOINT_PAGES == 0) saveCheckpoint(conversation, scan, false);
            if (!ready || conversation.id == priorityId) publish();
        }
    }

    private void finish(Conversation conversation, Scan scan, boolean exists) {
        scanningDialogId = 0;
        conversation.review = new Review(scan.sent, scan.received, scan.firstId, scan.lastId);
        conversation.exists = exists;
        conversation.scan = null;
        conversation.retryAt = 0;
        if (!scan.newerMessages) pending.remove(conversation);
        saveCheckpoint(conversation, scan, true);
        if (exists && conversation.review.hasActivity() && canShare(conversation.id)) {
            rememberNotice(conversation);
            syncPending.put(conversation, conversation.review);
            scheduleSync();
        } else if (conversation.sharedReview == null) {
            String key = "notice_" + conversation.id;
            if (sharedReviews.contains(key)) {
                sharedReviews.edit().remove(key).apply();
                BygramSystemNotices.changed(currentAccount, conversation.id, 0, "", false);
            }
        }
        publish();
    }

    private void refresh(long peer, boolean full) {
        if (!DialogObject.isUserDialog(peer) && !DialogObject.isChatDialog(peer)) return;
        if (!accountReviewOpen && !dialogsDone && peer != priorityId && !conversations.containsKey(peer)) return;
        Conversation conversation = conversation(peer);
        TLRPC.Chat chat = peer < 0 ? getMessagesController().getChat(-peer) : null;
        if (chat != null) conversation.channel = ChatObject.isChannel(chat);
        conversation.listed = true;
        if (full) {
            checkpoints.edit().remove(Long.toString(peer)).apply();
            conversation.needsFullScan = true;
            if (conversation.scan != null) conversation.scan.invalidated = true;
        } else if (conversation.scan != null) {
            conversation.scan.newerMessages = true;
        }
        pending.add(conversation);
        schedule(PAGE_DELAY);
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.appDidLogout) {
            close();
        } else if (id == NotificationCenter.didReceiveNewMessages) {
            if (!Boolean.TRUE.equals(args[2])) refresh((long) args[0], false);
        } else if (id == NotificationCenter.messageReceivedByServer) {
            if (!Boolean.TRUE.equals(args[6])) refresh((long) args[3], false);
        } else if (id == NotificationCenter.replaceMessagesObjects || id == NotificationCenter.removeAllMessagesFromDialog) {
            long peer = (long) args[0];
            if (id == NotificationCenter.replaceMessagesObjects && args[1] instanceof List<?> messages
                    && messages.stream().noneMatch(item -> item instanceof MessageObject message
                            && message.messageOwner.date >= from && message.messageOwner.date < until)) return;
            if (conversations.containsKey(peer)) refresh(peer, true);
            else checkpoints.edit().remove(Long.toString(peer)).apply();
        } else if (id == NotificationCenter.messagesDeleted && !Boolean.TRUE.equals(args[2])) {
            long channel = (long) args[1];
            if (channel != 0) {
                if (conversations.containsKey(-channel)) refresh(-channel, true);
                else checkpoints.edit().remove(Long.toString(-channel)).apply();
                return;
            }
            List<?> deletedIds = (List<?>) args[0];
            if (deletedIds.isEmpty()) return;
            for (Conversation conversation : conversations.values()) {
                if (conversation.channel) continue;
                Review review = conversation.review;
                Scan scan = conversation.scan;
                for (Object deleted : deletedIds) {
                    int messageId = (int) deleted;
                    if ((scan != null && messageId >= scan.firstId && messageId <= scan.lastId)
                            || (review != null && messageId >= review.firstId() && messageId <= review.lastId())) {
                        refresh(conversation.id, true);
                        break;
                    }
                }
            }
        }
    }
}
