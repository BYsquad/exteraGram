package org.telegram.ui.Components;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.graphics.ColorUtils;

import org.json.JSONException;
import org.json.JSONObject;
import org.telegram.messenger.BygramFlame;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class BygramPetWardrobe extends BaseFragment {
    private static final int SAVE = 1;
    private final long dialogId;
    private final int days;
    private final Theme.ResourcesProvider resourcesProvider;
    private final int[] original;
    private final int[] selected;
    private final BygramPetOutfit.Placement[] originalPlacements;
    private final BygramPetOutfit.Placement[] placements;
    private TextView gestureHint;
    private float startX, startY, startSpan;
    private int firstPointer = -1, secondPointer = -1;
    private BygramPetOutfit.Placement startPlacement;
    // Christmas costumes share the container slot and its placement on the server.
    private record Tab(BygramPetOutfit.Category slot, int label) {
        Tab(BygramPetOutfit.Category slot) {
            this(slot, slot.label);
        }
    }

    private final List<TextView> tabs = new ArrayList<>();
    private boolean christmas;
    private final List<View> tiles = new ArrayList<>();
    private BygramPetOutfit.Category category = BygramPetOutfit.Category.FORM;
    private BygramFlamePet preview;
    private ActionBarMenuItem save;
    private ScrollView scroll;
    private LinearLayout grid;
    private boolean saving;

    BygramPetWardrobe(int account, long dialogId, int days, JSONObject outfit, Theme.ResourcesProvider resourcesProvider) {
        currentAccount = account;
        this.dialogId = dialogId;
        this.days = days;
        this.resourcesProvider = resourcesProvider;
        original = BygramPetOutfit.selections(outfit);
        selected = original.clone();
        originalPlacements = BygramPetOutfit.placements(outfit);
        placements = originalPlacements.clone();
    }

    @Override
    public Theme.ResourcesProvider getResourceProvider() {
        return resourcesProvider;
    }

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setTitle(getString(R.string.BygramPetWardrobe));
        save = actionBar.createMenu().addItem(SAVE, getString(R.string.Save));
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1 && !saving) finishFragment();
                if (id == SAVE) saveOutfit();
            }
        });

        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setBackgroundColor(getThemedColor(Theme.key_windowBackgroundWhite));
        fragmentView = layout;

        int size = context.getResources().getConfiguration().screenHeightDp < 600 ? 112 : 226;
        preview = new BygramFlamePet(context, dialogId < 0, Math.max(days, 3), true, false, false, size, false);
        preview.setOutfit(selected, placements);
        preview.setBackgroundColor(getThemedColor(Theme.key_windowBackgroundGray));
        layout.addView(preview, LayoutHelper.createLinear(-1, preview.getOutfitHeight()));

        HorizontalScrollView categories = new HorizontalScrollView(context);
        categories.setHorizontalScrollBarEnabled(false);
        LinearLayout strip = new LinearLayout(context);
        strip.setPadding(dp(8), dp(6), dp(8), dp(6));
        categories.addView(strip);
        tabs.clear();
        for (Tab entry : List.of(
                new Tab(BygramPetOutfit.Category.FORM), new Tab(BygramPetOutfit.Category.BUCKETS, R.string.BygramPetChristmas),
                new Tab(BygramPetOutfit.Category.TOPS), new Tab(BygramPetOutfit.Category.BOTTOMS), new Tab(BygramPetOutfit.Category.HEADWEAR),
                new Tab(BygramPetOutfit.Category.HANDHELD), new Tab(BygramPetOutfit.Category.FACEWEAR), new Tab(BygramPetOutfit.Category.BUCKETS))) {
            TextView tab = new TextView(context);
            tab.setTag(entry);
            tab.setText(getString(entry.label()));
            tab.setGravity(Gravity.CENTER);
            tab.setTextSize(14);
            tab.setPadding(dp(12), 0, dp(12), 0);
            tab.setOnClickListener(v -> {
                if (tab.isSelected() || saving) return;
                category = entry.slot();
                christmas = entry.label() == R.string.BygramPetChristmas;
                showItems();
                tab.requestRectangleOnScreen(new android.graphics.Rect(0, 0, tab.getWidth(), tab.getHeight()));
            });
            tabs.add(tab);
            strip.addView(tab, LayoutHelper.createLinear(-2, 40, 2, 0, 2, 0));
        }
        layout.addView(categories, LayoutHelper.createLinear(-1, -2));

        gestureHint = new TextView(context);
        gestureHint.setText(R.string.BygramPetGestureHint);
        gestureHint.setTextSize(13);
        gestureHint.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText));
        gestureHint.setGravity(Gravity.CENTER);
        gestureHint.setPadding(dp(12), dp(3), dp(12), dp(6));
        layout.addView(gestureHint, LayoutHelper.createLinear(-1, -2));
        preview.setOnTouchListener((v, event) -> adjustOutfit(event));

        scroll = new ScrollView(context);
        grid = new LinearLayout(context);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(dp(8), dp(4), dp(8), dp(12));
        scroll.addView(grid);
        layout.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        showItems();
        refreshSave();
        return fragmentView;
    }

    private void showItems() {
        grid.removeAllViews();
        tiles.clear();
        List<BygramPetOutfit.Item> options = new ArrayList<>();
        options.add(null);
        boolean humanoidForm = isHumanoidForm();
        for (BygramPetOutfit.Item item : BygramPetOutfit.ITEMS) {
            if (item.category() == category && item.christmas() == christmas && (!humanoidForm || !item.roundClothing())) options.add(item);
        }
        Context context = grid.getContext();
        boolean forms = category == BygramPetOutfit.Category.FORM;
        int columns = forms ? 2 : 4;
        for (int start = 0; start < options.size(); start += columns) {
            LinearLayout row = new LinearLayout(context);
            grid.addView(row, LayoutHelper.createLinear(-1, -2));
            for (int index = start; index < start + columns; index++) {
                View cell;
                if (index >= options.size()) {
                    cell = new View(context);
                } else {
                    BygramPetOutfit.Item item = options.get(index);
                    int id = item == null ? 0 : item.id();
                    ImageView image = new ImageView(context);
                    image.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    image.setPadding(dp(6), dp(6), dp(6), dp(6));
                    if (forms) {
                        boolean humanoid = id == BygramPetOutfit.HUMANOID_FORM;
                        Bitmap thumb = BygramPetOutfit.loadForm(context, dialogId < 0, BygramFlameArt.level(days), humanoid, 4);
                        Rect bounds = thumb == null ? null : BygramFlamePet.visibleBounds(thumb);
                        if (bounds != null) {
                            image.setImageBitmap(Bitmap.createBitmap(thumb, bounds.left, bounds.top, bounds.width(), bounds.height()));
                        }
                        image.setContentDescription(getString(humanoid ? R.string.BygramPetHumanoidForm : R.string.BygramPetClassicForm));
                    } else if (item == null) {
                        image.setImageResource(R.drawable.msg_cancel);
                        image.setColorFilter(getThemedColor(Theme.key_windowBackgroundWhiteGrayText));
                        image.setPadding(dp(25), dp(25), dp(25), dp(25));
                        image.setContentDescription(getString(R.string.BygramPetNoItem));
                    } else {
                        Bitmap thumb = item.load(context, "thumbnails", dialogId < 0 && days >= 200);
                        image.setImageBitmap(thumb);
                        image.setContentDescription(item.label());
                    }
                    image.setTag(id);
                    image.setOnClickListener(v -> {
                        if (saving) return;
                        int slot = category.ordinal();
                        if (selected[slot] == id) return;
                        selected[slot] = id;
                        placements[slot] = id == original[slot] ? originalPlacements[slot] : BygramPetOutfit.DEFAULT_PLACEMENT;
                        preview.setOutfit(selected, placements);
                        updateSelection();
                        refreshSave();
                    });
                    tiles.add(image);
                    cell = image;
                    if (forms) {
                        LinearLayout option = new LinearLayout(context);
                        option.setOrientation(LinearLayout.VERTICAL);
                        option.addView(image, LayoutHelper.createLinear(-1, 82));
                        TextView label = new TextView(context);
                        label.setText(image.getContentDescription());
                        label.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
                        label.setTextSize(13);
                        label.setGravity(Gravity.CENTER);
                        label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                        label.setOnClickListener(v -> image.performClick());
                        option.addView(label, LayoutHelper.createLinear(-1, 26));
                        cell = option;
                    }
                }
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(forms ? 108 : 82), 1f);
                params.setMargins(dp(4), dp(4), dp(4), dp(4));
                row.addView(cell, params);
            }
        }
        updateSelection();
        scroll.scrollTo(0, 0);
    }

    private void startGesture(MotionEvent event, int first, int second) {
        firstPointer = event.getPointerId(first);
        secondPointer = second == -1 ? -1 : event.getPointerId(second);
        startX = event.getX(first);
        startY = event.getY(first);
        startSpan = 0;
        if (second != -1) {
            startX = (startX + event.getX(second)) / 2f;
            startY = (startY + event.getY(second)) / 2f;
            startSpan = Math.max(1f, (float) Math.hypot(event.getX(first) - event.getX(second), event.getY(first) - event.getY(second)));
        }
        startPlacement = placements[category.ordinal()];
    }

    private boolean adjustOutfit(MotionEvent event) {
        int action = event.getActionMasked();
        int slot = category.ordinal();
        if (action == MotionEvent.ACTION_DOWN) {
            if (saving || !canAdjustSelectedItem()) return false;
            startGesture(event, 0, -1);
            preview.getParent().requestDisallowInterceptTouchEvent(true);
            return true;
        }
        if (firstPointer == -1) return false;
        int first = event.findPointerIndex(firstPointer);
        int second = event.findPointerIndex(secondPointer);
        if (action == MotionEvent.ACTION_POINTER_DOWN && first >= 0 && second == -1) {
            startGesture(event, first, event.getActionIndex());
        } else if (action == MotionEvent.ACTION_POINTER_UP) {
            int removed = event.getActionIndex();
            if (removed == first || removed == second) {
                int remaining = removed == first ? second : first;
                if (remaining >= 0) startGesture(event, remaining, -1);
            }
        } else if (action == MotionEvent.ACTION_MOVE && first >= 0 && !saving) {
            float x = event.getX(first);
            float y = event.getY(first);
            float scale = startPlacement.scale();
            if (second >= 0) {
                scale *= (float) Math.hypot(x - event.getX(second), y - event.getY(second)) / startSpan;
                x = (x + event.getX(second)) / 2f;
                y = (y + event.getY(second)) / 2f;
            }
            float units = preview.getPlacementUnitsPerPixel();
            placements[slot] = new BygramPetOutfit.Placement(
                    clamp(startPlacement.x() + Math.round((x - startX) * units), -BygramPetOutfit.MAX_OFFSET, BygramPetOutfit.MAX_OFFSET),
                    clamp(startPlacement.y() + Math.round((y - startY) * units), -BygramPetOutfit.MAX_OFFSET, BygramPetOutfit.MAX_OFFSET),
                    clamp(Math.round(scale), BygramPetOutfit.MIN_SCALE, BygramPetOutfit.MAX_SCALE));
            preview.setOutfit(selected, placements);
            refreshSave();
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            firstPointer = secondPointer = -1;
            preview.getParent().requestDisallowInterceptTouchEvent(false);
        }
        return true;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private boolean canAdjustSelectedItem() {
        return category != BygramPetOutfit.Category.FORM && visibleItemId() != 0;
    }

    private int visibleItemId() {
        int id = selected[category.ordinal()];
        BygramPetOutfit.Item item = BygramPetOutfit.find(category, id);
        if (item != null && item.christmas() != christmas) return 0;
        return isHumanoidForm() && item != null && item.roundClothing() ? 0 : id;
    }

    private boolean isHumanoidForm() {
        return selected[BygramPetOutfit.Category.FORM.ordinal()] == BygramPetOutfit.HUMANOID_FORM;
    }

    private void updateSelection() {
        int accent = getThemedColor(Theme.key_windowBackgroundWhiteBlueText);
        int text = getThemedColor(Theme.key_windowBackgroundWhiteBlackText);
        int highlight = ColorUtils.setAlphaComponent(accent, 35);
        for (TextView tab : tabs) {
            Tab entry = (Tab) tab.getTag();
            boolean active = category == entry.slot() && christmas == (entry.label() == R.string.BygramPetChristmas);
            tab.setSelected(active);
            tab.setTextColor(active ? accent : text);
            tab.setBackground(Theme.createRoundRectDrawable(dp(20), active ? highlight : 0));
        }
        int id = visibleItemId();
        gestureHint.setVisibility(id == 0 || category == BygramPetOutfit.Category.FORM ? View.GONE : View.VISIBLE);
        for (View tile : tiles) {
            boolean active = id == (int) tile.getTag();
            tile.setSelected(active);
            tile.setBackground(Theme.createRoundRectDrawable(dp(14),
                    active ? highlight : getThemedColor(Theme.key_windowBackgroundGray)));
        }
    }

    private void refreshSave() {
        boolean changed = !Arrays.equals(original, selected) || !Arrays.equals(originalPlacements, placements);
        save.setEnabled(changed && !saving);
        save.setAlpha(changed && !saving ? 1f : .5f);
    }

    @Override
    public boolean onBackPressed(boolean invoked) {
        return !saving && super.onBackPressed(invoked);
    }

    private void saveOutfit() {
        if (saving || !save.isEnabled()) return;
        JSONObject changes = new JSONObject();
        try {
            for (BygramPetOutfit.Category slot : BygramPetOutfit.Category.values()) {
                int i = slot.ordinal();
                if (original[i] == selected[i] && originalPlacements[i].equals(placements[i])) continue;
                if (slot == BygramPetOutfit.Category.FORM) {
                    changes.put(slot.key, selected[i]);
                    continue;
                }
                BygramPetOutfit.Placement placement = placements[i];
                changes.put(slot.key, new JSONObject().put("id", selected[i]).put("x", placement.x())
                        .put("y", placement.y()).put("scale", placement.scale()));
            }
        } catch (JSONException error) {
            FileLog.e(error);
            return;
        }
        saving = true;
        refreshSave();
        BygramFlame.setPetOutfit(currentAccount, dialogId, changes, response -> {
            if (isFinished) return;
            saving = false;
            refreshSave();
            if (response != null && response.optBoolean("ok")) finishFragment();
            else if (!isPaused) BygramFlameStats.showPetError(this, response);
        });
    }
}
