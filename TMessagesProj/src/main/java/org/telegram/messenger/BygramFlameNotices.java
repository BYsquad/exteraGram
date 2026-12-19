package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class BygramFlameNotices {
    private static final int RECOVERY_WARNING = -2;

    public record Notice(int lostDay, int date, int messageId, long restoredBy, int remaining,
                         long renameId, long renamedBy, String petName, boolean outfitChanged, boolean clothingFitted) implements TimelineNotice {
        public Notice(int lostDay, int date, int messageId, long restoredBy, int remaining) {
            this(lostDay, date, messageId, restoredBy, remaining, 0, 0, "", false, false);
        }

        public boolean isRestoration() {
            return restoredBy > 0;
        }

        public boolean isPermanentLoss() {
            return remaining == -1;
        }

        public boolean isRecoveryWarning() {
            return remaining == RECOVERY_WARNING;
        }

        public String text(int account, long userId) {
            if (renameId > 0) {
                String author = DialogObject.getName(account, renamedBy);
                if (outfitChanged) {
                    if (author.isEmpty()) author = Long.toString(renamedBy);
                    return LocaleController.formatString(clothingFitted
                            ? R.string.BygramFlamePetClothingFitted : R.string.BygramFlamePetOutfitChanged, author);
                }
                return petName.isEmpty()
                        ? LocaleController.formatString(R.string.BygramFlamePetNameReset, author)
                        : LocaleController.formatString(R.string.BygramFlamePetRenamed, author, petName);
            }
            if (isRestoration()) {
                return restoredBy == userId
                        ? LocaleController.formatString(R.string.BygramFlameRestoredByYou, remaining)
                        : LocaleController.formatString(R.string.BygramFlameRestoredByPeer,
                                DialogObject.getName(account, restoredBy), remaining);
            }
            if (isRecoveryWarning()) return LocaleController.getString(R.string.BygramFlameRecoveryWarning);
            return LocaleController.getString(isPermanentLoss() ? R.string.BygramFlameBurnedInChat : R.string.BygramFlameLostInChat);
        }

        public long stableId() {
            if (renameId > 0) return Long.MIN_VALUE + (1L << 40) + renameId;
            if (isPermanentLoss()) return Long.MIN_VALUE + (1L << 38) + lostDay;
            return Long.MIN_VALUE + 2L * lostDay + (isRestoration() ? 1 : 0);
        }
    }

    public interface TimelineNotice {
        int date();
        int messageId();
        long stableId();

        default int insertionIndex(List<MessageObject> messages, boolean hasNewer, boolean hasOlder, boolean reversed) {
            int count = messages.size();
            int firstOlder = -1;
            boolean hasNewerMessage = false;
            for (int i = 0; i < count; i++) {
                int index = reversed ? count - 1 - i : i;
                MessageObject message = messages.get(index);
                if (message.isSponsored() || message.messageOwner.date <= 0) continue;
                int id = message.getId();
                int time = message.messageOwner.date;
                if (time > date() || time == date() && id > messageId()) {
                    if (id != 0) hasNewerMessage = true;
                    continue;
                }
                if (id == 0) continue;
                firstOlder = index;
                long groupId = message.getGroupId();
                int newer = index + (reversed ? 1 : -1);
                while (groupId != 0 && newer >= 0 && newer < count && messages.get(newer).getGroupId() == groupId) {
                    firstOlder = newer;
                    newer += reversed ? 1 : -1;
                }
                break;
            }
            if (firstOlder < 0) return hasOlder ? -1 : reversed ? 0 : count;
            if (!hasNewerMessage && hasNewer) return -1;
            return reversed ? firstOlder + 1 : firstOlder;
        }
    }

    private static final Comparator<Notice> ORDER = Comparator.comparingInt(Notice::date).reversed()
            .thenComparing(Comparator.comparingInt(Notice::messageId).reversed())
            .thenComparing(Comparator.comparingLong(Notice::stableId).reversed());

    private final int account;
    private final long userId;
    private final long dialogId;
    private Notice latest;
    private final SharedPreferences preferences;
    private final String key;
    private final ArrayList<Notice> notices = new ArrayList<>();
    private long renameCursor;
    private long restoreCursor;

    public BygramFlameNotices(int account, long dialogId) {
        this.account = account;
        this.userId = UserConfig.getInstance(account).getClientUserId();
        this.dialogId = dialogId;
        preferences = preferences();
        key = userId + "_" + dialogId;
        restoreCursor = preferences.getLong(key + "_restore_cursor", 0);
        try {
            JSONArray data = new JSONArray(preferences.getString(key, "[]"));
            for (int i = 0; i < data.length(); i++) {
                JSONArray row = data.getJSONArray(i);
                long renameId = row.optLong(5);
                Notice notice = new Notice(row.getInt(0), row.getInt(1), row.getInt(2), row.getLong(3), row.getInt(4),
                        renameId, row.optLong(6), row.optString(7), row.optBoolean(8), row.optBoolean(9));
                if (notice.renameId() > 0 || notice.isRestoration() || notice.isPermanentLoss() || notice.isRecoveryWarning()) {
                    notices.add(notice);
                }
                renameCursor = Math.max(renameCursor, renameId);
            }
        } catch (JSONException error) {
            FileLog.e(error);
        }
        latest = notices.stream().min(ORDER).orElse(null);
    }

    private static SharedPreferences preferences() {
        return ApplicationLoader.applicationContext.getSharedPreferences("bygram_flame_notices", Context.MODE_PRIVATE);
    }

    static int outfitDate(long userId, long dialogId) {
        return preferences().getInt(userId + "_" + dialogId + "_outfit_date", 0);
    }

    Notice latest() {
        return latest;
    }

    public List<Notice> entries() {
        return notices;
    }

    public long renameCursor() {
        return renameCursor;
    }

    public String latestPetName() {
        Notice latestName = null;
        for (Notice notice : notices) {
            if (notice.renameId() > 0 && !notice.outfitChanged()
                    && (latestName == null || notice.renameId() > latestName.renameId())) {
                latestName = notice;
            }
        }
        return latestName == null ? "" : latestName.petName();
    }

    public long restoreCursor() {
        return restoreCursor;
    }

    public boolean addRestores(JSONArray events, JSONObject legacy) {
        long previous = restoreCursor;
        boolean restored = legacy != null && legacy.optLong("id") == 0 && appendRestore(legacy);
        boolean burned = false;
        if (events != null) {
            for (int i = 0; i < events.length(); i++) {
                JSONObject event = events.optJSONObject(i);
                if (event == null || event.optLong("id") <= restoreCursor) continue;
                int burnedDay = event.optInt("burned_day");
                if (burnedDay != 0) {
                    burned |= appendPermanentLoss(burnedDay);
                } else {
                    restored |= appendRestore(event);
                }
                restoreCursor = event.optLong("id");
            }
        }
        if (restored || burned || previous != restoreCursor) save();
        return restored;
    }

    private boolean appendRestore(JSONObject event) {
        int day = event.optInt("day");
        int lostDay = event.optInt("lost_day");
        long author = event.optLong("user_id");
        if (day <= 0 || lostDay <= 0 || author <= 0) return false;
        int date = event.optInt("date", Math.min((int) (System.currentTimeMillis() / 1000),
                BygramFlame.startOfDay(day + 1) - 1));
        return append(new Notice(lostDay, date, Integer.MAX_VALUE, author, event.optInt("remaining")));
    }

    public boolean addRenames(JSONArray events) {
        if (events == null) return false;
        long previous = renameCursor;
        Notice newestOutfit = null;
        for (int i = 0; i < events.length(); i++) {
            JSONObject event = events.optJSONObject(i);
            if (event == null) continue;
            long id = event.optLong("id");
            int date = event.optInt("date");
            long author = event.optLong("user_id");
            if (id <= renameCursor || date <= 0 || author <= 0) continue;
            boolean outfitChanged = "outfit".equals(event.optString("kind"));
            if (!outfitChanged && !event.has("name")) continue;
            Notice notice = new Notice(0, date, Integer.MAX_VALUE, 0, 0, id, author,
                    event.optString("name"), outfitChanged, outfitChanged && event.optBoolean("clothing_fitted"));
            notices.add(notice);
            if (outfitChanged && author != userId && (newestOutfit == null || ORDER.compare(notice, newestOutfit) < 0)) {
                newestOutfit = notice;
            }
            renameCursor = id;
        }
        if (previous == renameCursor) return false;
        save();
        if (newestOutfit != null) {
            BygramSystemNotices.outfitChanged(account, userId, dialogId, newestOutfit);
        }
        return true;
    }

    public boolean addRecoveryWarning(int lostDay) {
        if (lostDay <= 0 || notices.stream().anyMatch(entry -> entry.lostDay() == lostDay
                && (entry.isRestoration() || entry.isPermanentLoss()))) {
            return false;
        }
        Notice warning = new Notice(lostDay, BygramFlame.startOfDay(lostDay + 2), 0, 0, RECOVERY_WARNING);
        if (!append(warning)) return false;
        save();
        if (latest != warning) {
            BygramSystemNotices.changed(account, dialogId, warning.date(), warning.text(account, userId), true);
        }
        return true;
    }

    public boolean addPermanentLoss(int burnedDay) {
        if (!appendPermanentLoss(burnedDay)) return false;
        save();
        return true;
    }

    private boolean appendPermanentLoss(int burnedDay) {
        if (burnedDay <= 0 || notices.stream().anyMatch(entry -> entry.lostDay() == burnedDay && entry.isRestoration())) {
            return false;
        }
        return append(new Notice(burnedDay, BygramFlame.startOfDay(burnedDay + 3), 0, 0, -1));
    }

    private boolean append(Notice notice) {
        if (notice.lostDay <= 0) return false;
        for (Notice entry : notices) {
            if (entry.stableId() == notice.stableId()) return false;
        }
        notices.add(notice);
        return true;
    }

    private void save() {
        notices.sort(ORDER);
        JSONArray data = new JSONArray();
        int outfitDate = 0;
        for (Notice entry : notices) {
            if (outfitDate == 0 && entry.outfitChanged()) outfitDate = entry.date();
            data.put(new JSONArray().put(entry.lostDay).put(entry.date).put(entry.messageId)
                    .put(entry.restoredBy).put(entry.remaining).put(entry.renameId).put(entry.renamedBy)
                    .put(entry.petName).put(entry.outfitChanged).put(entry.clothingFitted));
        }
        preferences.edit().putString(key, data.toString()).putLong(key + "_restore_cursor", restoreCursor)
                .putInt(key + "_outfit_date", outfitDate).apply();
        if (!notices.isEmpty() && latest != notices.get(0)) {
            latest = notices.get(0);
            BygramSystemNotices.flameChanged(account, userId, dialogId, latest);
        }
    }
}
