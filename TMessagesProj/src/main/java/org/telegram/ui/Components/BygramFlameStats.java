package org.telegram.ui.Components;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.graphics.ColorUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.BygramChatPrivacy;
import org.telegram.messenger.BygramFlame;
import org.telegram.messenger.BygramYearReview;
import org.telegram.messenger.BygramFlameNotices;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.json.JSONObject;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.TextCell;
import org.telegram.ui.Cells.TextDetailCell;
import org.telegram.ui.ChatActivity;

public final class BygramFlameStats extends BaseFragment {
    private static final int SETTINGS = 1;
    private final long dialogId;
    private final int days;
    private final boolean active;
    private boolean lost;
    private boolean dormant;
    private final String preferenceKey;
    private final Theme.ResourcesProvider resourcesProvider;
    private ActionBarMenuItem settingsItem;
    private TextView name;
    private LinearLayout nameButton;
    private ImageView pencil;
    private BygramFlamePet pet;
    private View evolution;
    private ProgressBar progress;
    private TextCell wardrobe;
    private boolean petEnabled;
    private JSONObject outfit;
    private int textColor;
    private String petName = "";
    private final Runnable refreshPetName = this::loadPetName;
    private boolean savingName;
    private int nameRequest;

    public static void show(BaseFragment fragment, int account, long dialogId, int days,
                            boolean active, boolean lost, boolean dormant,
                            Theme.ResourcesProvider resourcesProvider) {
        if (days <= 0 || dialogId == 0 || fragment.getParentActivity() == null) return;
        Runnable open = () -> fragment.presentFragment(
                new BygramFlameStats(account, dialogId, days, active, lost, dormant, resourcesProvider));
        if (fragment instanceof ChatActivity) {
            open.run();
            return;
        }
        Runnable openAfterAuthorization = () -> {
            BygramChatPrivacy.consumeAllowed(account, dialogId);
            BygramChatPrivacy.consumeHiddenAllowed(account, dialogId);
            open.run();
        };
        if (!ChatActivity.requireBygramPassword(account, dialogId, fragment.getParentActivity(), openAfterAuthorization)) {
            openAfterAuthorization.run();
        }
    }

    public static void showGroupSettings(BaseFragment fragment, int account, long dialogId) {
        if (dialogId >= 0 || !BygramFlame.canManagePet(account, dialogId) || fragment.getParentActivity() == null) return;
        AlertDialog loading = new AlertDialog(fragment.getParentActivity(), AlertDialog.ALERT_TYPE_SPINNER,
                fragment.getResourceProvider());
        fragment.showDialog(loading);
        BygramFlame.requestPetName(account, dialogId, null, response -> {
            if (!loading.isShowing()) return;
            loading.dismiss();
            Context context = fragment.getParentActivity();
            if (context == null) return;
            if (response == null || !response.optBoolean("ok")) {
                showPetError(fragment, response);
                return;
            }
            boolean enabled = response.optBoolean("pet_enabled");
            int days = response.optInt("days");
            int lostDays = response.optInt("lost_days");
            AlertDialog.Builder dialog = new AlertDialog.Builder(context, fragment.getResourceProvider())
                    .setTitle(getString(R.string.BygramFlamePet))
                    .setMessage(getString(enabled ? R.string.BygramPetGroupEnabled
                            : days > 0 ? R.string.BygramPetGroupDisabled : R.string.BygramPetNeedsFlame))
                    .setNegativeButton(getString(R.string.Close), null);
            if (enabled && (days > 0 || lostDays > 0)) {
                dialog.setNeutralButton(getString(R.string.BygramFlameStats), (d, which) ->
                        show(fragment, account, dialogId, days > 0 ? days : lostDays,
                                days > 0 && response.optInt("last_day") == response.optInt("day"),
                                days <= 0, response.optInt("remaining", -1) == 0, fragment.getResourceProvider()));
            }
            if (enabled || days > 0) {
                dialog.setPositiveButton(getString(enabled ? R.string.BygramPetDisable : R.string.BygramPetEnable),
                        (d, which) -> BygramFlame.setPetEnabled(account, dialogId, !enabled, result -> {
                            if (fragment.getParentActivity() == null || fragment.isPaused()) return;
                            if (result != null && result.optBoolean("ok")) showGroupSettings(fragment, account, dialogId);
                            else showPetError(fragment, result);
                        }));
            }
            fragment.showDialog(dialog.create());
        });
    }

    static void showPetError(BaseFragment fragment, JSONObject response) {
        Context context = fragment.getParentActivity();
        if (context == null) return;
        int message = R.string.ErrorOccurred;
        if (response != null) {
            if (response.optBoolean("needs_registration")) message = R.string.BygramFlameEnableMessage;
            if (response.optBoolean("pet_admin_required")) message = R.string.BygramPetAdminRequired;
            if (response.optBoolean("pet_unavailable")) message = R.string.BygramPetUnavailable;
        }
        fragment.showDialog(new AlertDialog.Builder(context, fragment.getResourceProvider())
                .setMessage(getString(message)).setPositiveButton(getString(R.string.OK), null).create());
    }

    private BygramFlameStats(int account, long dialogId, int days, boolean active, boolean lost,
                             boolean dormant, Theme.ResourcesProvider resourcesProvider) {
        currentAccount = account;
        this.dialogId = dialogId;
        this.days = days;
        this.active = active;
        this.lost = lost;
        this.dormant = dormant;
        petEnabled = dialogId > 0;
        this.resourcesProvider = resourcesProvider;
        preferenceKey = key(account, dialogId);
        petName = new BygramFlameNotices(account, dialogId).latestPetName();
    }

    private static SharedPreferences preferences() {
        return ApplicationLoader.applicationContext.getSharedPreferences("bygram_flame_pet", Context.MODE_PRIVATE);
    }

    private static String key(int account, long dialogId) {
        return UserConfig.getInstance(account).getClientUserId() + "_" + dialogId;
    }

    public static boolean isPetHidden(int account, long dialogId) {
        return preferences().getBoolean(key(account, dialogId) + "_hidden", false);
    }

    @Override
    public Theme.ResourcesProvider getResourceProvider() {
        return resourcesProvider;
    }

    @Override
    public View createView(Context context) {
        boolean dark = BygramFlameArt.isDark(resourcesProvider);
        int surface = getThemedColor(Theme.key_windowBackgroundWhite);
        int base = getThemedColor(Theme.key_windowBackgroundGray);
        int accent = BygramFlameArt.color(days, true, dark);
        int top = ColorUtils.blendARGB(base, accent, dark ? .24f : .38f);
        textColor = getThemedColor(Theme.key_windowBackgroundWhiteBlackText);

        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setTitle(getString(R.string.BygramFlameStats));
        actionBar.setBackgroundColor(top);
        actionBar.setTitleColor(textColor);
        actionBar.setItemsColor(textColor, false);
        actionBar.setItemsBackgroundColor(ColorUtils.setAlphaComponent(textColor, 28), false);
        settingsItem = actionBar.createMenu().addItem(SETTINGS, R.drawable.msg_settings, resourcesProvider);
        settingsItem.setContentDescription(getString(R.string.Settings));
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) finishFragment();
                if (id == SETTINGS) showPetSettings();
            }
        });

        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{top, ColorUtils.blendARGB(base, accent, .13f), base}));
        LinearLayout rows = new LinearLayout(context);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(dp(16), dp(8), dp(16), dp(20));
        scroll.addView(rows, new ScrollView.LayoutParams(-1, -2));
        fragmentView = scroll;

        nameButton = new LinearLayout(context);
        nameButton.setGravity(Gravity.CENTER);
        nameButton.setPadding(dp(16), 0, dp(16), 0);
        nameButton.setBackground(Theme.createRoundRectDrawable(dp(22), ColorUtils.setAlphaComponent(textColor, 22)));
        name = label(context, "", 17, true);
        name.setMaxWidth(dp(230));
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        nameButton.addView(name);
        pencil = new ImageView(context);
        pencil.setImageResource(R.drawable.msg_edit);
        pencil.setColorFilter(textColor);
        nameButton.addView(pencil, LayoutHelper.createLinear(19, 19, 8, 0, 0, 0));
        nameButton.setOnClickListener(v -> renamePet());
        rows.addView(nameButton, LayoutHelper.createLinear(-2, 44, Gravity.CENTER_HORIZONTAL));

        rows.addView(label(context, getString(R.string.BygramFlameStatsDays), 15, false),
                LayoutHelper.createLinear(-1, -2, 8, 16, 8, 0));
        rows.addView(label(context, LocaleController.formatNumber(days, ','), 52, true),
                LayoutHelper.createLinear(-1, -2, 8, 0, 8, 0));
        pet = new BygramFlamePet(context, dialogId < 0, days, active, lost, dormant, 226, true);
        rows.addView(pet, LayoutHelper.createLinear(-1, Math.max(230, pet.getOutfitHeight())));

        int next = BygramFlameArt.nextTransformation(days);
        if (next > 0) {
            progress = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
            progress.setProgressTintList(ColorStateList.valueOf(accent));
            progress.setProgressBackgroundTintList(ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 55)));
            progress.setMax(next);
            progress.setProgress(days);
            rows.addView(progress, LayoutHelper.createLinear(-1, 12, 22, 0, 22, 0));
        }
        TextView evolutionLabel = label(context, next == 0 ? getString(R.string.BygramFlamePetFinalStage)
                : LocaleController.formatString(R.string.BygramFlamePetNextStage,
                        LocaleController.formatPluralString("Days", next - days)), 15, true);
        evolutionLabel.setGravity(Gravity.CENTER);
        evolution = evolutionLabel;
        rows.addView(evolution, LayoutHelper.createLinear(-1, -2, 8, 8, 8, 16));
        wardrobe = new TextCell(context, resourcesProvider);
        wardrobe.setText(getString(R.string.BygramPetWardrobe), false);
        wardrobe.setBackground(Theme.createRoundRectDrawable(dp(20), surface));
        wardrobe.setOnClickListener(v -> showWardrobe());
        rows.addView(wardrobe, LayoutHelper.createLinear(-1, -2, 0, 0, 0, 12));
        updatePet();

        LinearLayout stats = new LinearLayout(context);
        stats.setOrientation(LinearLayout.VERTICAL);
        stats.setPadding(0, dp(14), 0, dp(6));
        stats.setBackground(Theme.createRoundRectDrawable(dp(20), surface));
        rows.addView(stats, LayoutHelper.createLinear(-1, -2));
        stats.addView(label(context, getString(R.string.BygramFlameChatStats), 18, true),
                LayoutHelper.createLinear(-1, -2, 17, 0, 17, 8));
        TextDetailCell messages = new TextDetailCell(context, resourcesProvider);
        String messageLabel = getString(R.string.BygramFlameStatsMessages);
        messages.setTextAndValue(getString(R.string.Loading), messageLabel, false);
        stats.addView(messages, LayoutHelper.createLinear(-1, -2));
        loadMessageCount(messages, messageLabel);
        addSentCount(stats, true);
        addSentCount(stats, false);
        return fragmentView;
    }

    private TextView label(Context context, String value, int size, boolean bold) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(textColor);
        if (bold) view.setTypeface(AndroidUtilities.bold());
        return view;
    }

    private void updatePet() {
        if (name == null) return;
        int visibility = petEnabled ? View.VISIBLE : View.GONE;
        boolean editable = petEnabled && BygramFlame.canManagePet(currentAccount, dialogId);
        name.setText(petName.isEmpty() ? getString(R.string.BygramFlamePet) : petName);
        nameButton.setContentDescription(editable ? name.getText() + ", " + getString(R.string.EditName) : name.getText());
        nameButton.setClickable(editable);
        nameButton.setVisibility(visibility);
        pencil.setVisibility(editable ? View.VISIBLE : View.GONE);
        pet.setVisibility(visibility);
        pet.setOutfit(outfit);
        evolution.setVisibility(visibility);
        if (progress != null) progress.setVisibility(visibility);
        wardrobe.setVisibility(editable ? View.VISIBLE : View.GONE);
        settingsItem.setVisibility(visibility);
    }

    private void applyPet(JSONObject response) {
        petName = response.optString("pet_name");
        petEnabled = dialogId > 0 || response.optBoolean("pet_enabled");
        // The list badge contains days only. Resolve the pet pose from the full state.
        boolean lostNow = response.optInt("days") == 0 && response.optInt("lost_days") == days;
        boolean dormantNow = lostNow && response.optInt("remaining", -1) == 0;
        if (pet != null && (lostNow || response.optInt("days") == days)
                && (lost != lostNow || dormant != dormantNow)) {
            lost = lostNow;
            dormant = dormantNow;
            android.view.ViewGroup parent = (android.view.ViewGroup) pet.getParent();
            int index = parent.indexOfChild(pet);
            parent.removeView(pet);
            pet = new BygramFlamePet(parent.getContext(), dialogId < 0, days, active, lost, dormant, 226, true);
            parent.addView(pet, index, LayoutHelper.createLinear(-1, Math.max(230, pet.getOutfitHeight())));
        }
        outfit = response.optJSONObject("pet_outfit");
        updatePet();
    }

    private void showWardrobe() {
        if (!petEnabled || savingName || !BygramFlame.canManagePet(currentAccount, dialogId)) return;
        presentFragment(new BygramPetWardrobe(currentAccount, dialogId, days, outfit, resourcesProvider));
    }

    private void finishPetSave(JSONObject response) {
        savingName = false;
        if (isFinished) return;
        if (response != null && response.optBoolean("ok")) {
            applyPet(response);
        } else if (!isPaused) {
            AndroidUtilities.runOnUIThread(() -> {
                if (!isFinished && !isPaused) showPetError(this, response);
            });
        }
        AndroidUtilities.cancelRunOnUIThread(refreshPetName);
        if (!isPaused) AndroidUtilities.runOnUIThread(refreshPetName, 60_000);
    }

    @Override
    public void onResume() {
        super.onResume();
        loadPetName();
    }

    @Override
    public void onPause() {
        super.onPause();
        AndroidUtilities.cancelRunOnUIThread(refreshPetName);
    }

    private void loadPetName() {
        AndroidUtilities.cancelRunOnUIThread(refreshPetName);
        if (isPaused || isFinished || savingName) return;
        int request = ++nameRequest;
        BygramFlame.requestPetName(currentAccount, dialogId, null, response -> {
            if (isFinished || isPaused || request != nameRequest) return;
            if (response != null && response.optBoolean("ok")) {
                applyPet(response);
            }
            AndroidUtilities.runOnUIThread(refreshPetName, 60_000);
        });
    }

    private void renamePet() {
        Context context = getParentActivity();
        if (context == null || savingName || !petEnabled || !BygramFlame.canManagePet(currentAccount, dialogId)) return;
        EditTextBoldCursor input = new EditTextBoldCursor(context);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setTextColor(textColor);
        input.setHintTextColor(getThemedColor(Theme.key_windowBackgroundWhiteHintText));
        input.setHint(getString(R.string.BygramFlamePet));
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(32)});
        input.setText(petName.isEmpty() ? preferences().getString(preferenceKey, "") : petName);
        input.setSelection(input.length());
        FrameLayout field = new FrameLayout(context);
        field.addView(input, LayoutHelper.createFrame(-1, 48, Gravity.TOP, 22, 8, 22, 0));
        AlertDialog dialog = new AlertDialog.Builder(context, resourcesProvider)
                .setTitle(getString(R.string.EditName))
                .setView(field)
                .setNegativeButton(getString(R.string.Cancel), null)
                .setPositiveButton(getString(R.string.Save), (d, which) -> {
                    String value = input.getText().toString().trim();
                    savingName = true;
                    nameRequest++;
                    BygramFlame.requestPetName(currentAccount, dialogId, value, response -> {
                        if (response != null && response.optBoolean("ok")) {
                            preferences().edit().remove(preferenceKey).apply();
                        }
                        finishPetSave(response);
                    });
                }).create();
        input.requestFocus();
        dialog.setOnShowListener(d -> AndroidUtilities.showKeyboard(input));
        showDialog(dialog);
    }

    private void showPetSettings() {
        Context context = getParentActivity();
        if (context == null) return;
        String hiddenKey = preferenceKey + "_hidden";
        boolean hidden = preferences().getBoolean(hiddenKey, false);
        showDialog(new AlertDialog.Builder(context, resourcesProvider)
                .setTitle(getString(hidden ? R.string.BygramFlamePetShow : R.string.BygramFlamePetHide))
                .setMessage(getString(hidden ? R.string.BygramFlamePetShowMessage : R.string.BygramFlamePetHideMessage))
                .setNegativeButton(getString(R.string.Cancel), null)
                .setPositiveButton(getString(hidden ? R.string.Show : R.string.Hide),
                        (d, which) -> preferences().edit().putBoolean(hiddenKey, !hidden).apply())
                .create());
    }

    private void addSentCount(LinearLayout stats, boolean annual) {
        TextDetailCell cell = new TextDetailCell(stats.getContext(), resourcesProvider);
        String label = getString(annual ? R.string.BygramSentYear : R.string.BygramSentTotal);
        cell.setTextAndValue(getString(R.string.Loading), label, false);
        stats.addView(cell, LayoutHelper.createLinear(-1, -2));
        BygramYearReview.countSent(getConnectionsManager(), classGuid, getMessagesController().getInputPeer(dialogId), annual, count -> {
            if (isFinished) return;
            String value = count == null ? getString(R.string.ErrorOccurred)
                    : (count.approximate() ? "≈ " : "") + LocaleController.formatNumber(count.messages(), ',');
            cell.setTextAndValue(value, label, false);
        });
    }

    private void loadMessageCount(TextDetailCell messages, String label) {
        TLRPC.TL_messages_getHistory request = new TLRPC.TL_messages_getHistory();
        request.peer = getMessagesController().getInputPeer(dialogId);
        if (request.peer == null || request.peer instanceof TLRPC.TL_inputPeerEmpty) {
            messages.setTextAndValue(getString(R.string.ErrorOccurred), label, false);
            return;
        }
        request.limit = 1;
        ConnectionsManager manager = getConnectionsManager();
        int requestId = manager.sendRequest(request, (result, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (isFinished) return;
            String value = getString(R.string.ErrorOccurred);
            if (result instanceof TLRPC.messages_Messages history && !(history instanceof TLRPC.TL_messages_messagesNotModified)) {
                value = LocaleController.formatNumber(Math.max(history.count, history.messages.size()), ',');
                if (history.inexact) value = "≈ " + value;
            }
            messages.setTextAndValue(value, label, false);
        }));
        manager.bindRequestToGuid(requestId, classGuid);
    }
}
