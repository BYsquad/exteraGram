package org.telegram.ui.Components;

import static org.telegram.messenger.LocaleController.getString;

import android.content.Context;
import android.graphics.BitmapFactory;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.widget.FrameLayout;
import android.widget.ImageView;

import com.esotericsoftware.spine.android.AndroidSkeletonDrawable;
import com.esotericsoftware.spine.android.SpineController;
import com.esotericsoftware.spine.android.SpineView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.R;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.Utilities;

import java.io.IOException;
import java.io.InputStream;

public final class BygramFlamePet extends FrameLayout {
    private final ImageView placeholder;
    private final String placeholderPath;
    private final String model;
    private final int egg;
    private SpineController controller;
    private int loadId;

    private final int size;
    private final boolean interactive;

    public BygramFlamePet(Context context, boolean group, int days, boolean active, boolean lost,
                          boolean canRestore, int size, boolean interactive) {
        super(context);
        this.size = size;
        this.interactive = interactive;
        String chat = group ? "group" : "private";
        int level = BygramFlameArt.level(days);
        String root = "bygram_flame/pet/" + chat + "/";
        String version = group ? "v1" : "v4";
        String levelPath = root + "level-" + level + "/";
        String pose = active ? "normal" : "frozen";
        boolean hatching = !lost && active && days < 3;
        placeholderPath = hatching ? "bygram_flame/pet/" + chat + "/common/egg.png"
                : levelPath + "placeholder/panel/" + version + "/" + pose + ".png";
        if (lost) {
            model = canRestore ? levelPath + "widget/" + version + "/fainted/lv" + level
                    : root + "common/widget/dormant/dormant";
        } else {
            if (active && SharedConfig.getDevicePerformanceClass() == SharedConfig.PERFORMANCE_CLASS_LOW) {
                pose = "normal_downgraded";
            }
            model = levelPath + "panel/" + version + "/" + pose + "/lv" + level;
        }
        egg = !hatching ? 0 : group
                ? (days == 1 ? R.raw.bygram_flame_egg_group_1 : R.raw.bygram_flame_egg_group_2)
                : (days == 1 ? R.raw.bygram_flame_egg_private_1 : R.raw.bygram_flame_egg_private_2);
        placeholder = new ImageView(context);
        placeholder.setScaleType(ImageView.ScaleType.FIT_CENTER);
        placeholder.setImageResource(BygramFlameArt.icon(days, active));
        placeholder.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(placeholder, LayoutHelper.createFrame(size, size, Gravity.CENTER));
        if (egg != 0 && BygramFlameArt.animationsEnabled()) {
            BygramFlameAnimation animation = new BygramFlameAnimation(context, egg, true,
                    () -> placeholder.setVisibility(INVISIBLE), null);
            addView(animation, LayoutHelper.createFrame(size, size, Gravity.CENTER));
        }
        setContentDescription(getString(R.string.BygramFlamePet));
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        boolean animate = BygramFlameArt.animationsEnabled();
        if (controller != null) return;
        int request = ++loadId;
        Utilities.globalQueue.postRunnable(() -> {
            try (InputStream stream = getContext().getAssets().open(placeholderPath)) {
                var bitmap = BitmapFactory.decodeStream(stream);
                AndroidUtilities.runOnUIThread(() -> {
                    if (request == loadId && placeholder.getVisibility() == VISIBLE && bitmap != null) {
                        placeholder.setImageBitmap(bitmap);
                    }
                });
            } catch (IOException error) {
                FileLog.e(error);
            }
            if (!animate || egg != 0) return;
            try {
                AndroidSkeletonDrawable pet = AndroidSkeletonDrawable.fromAsset(
                        model + ".atlas", model + ".json", getContext());
                AndroidUtilities.runOnUIThread(() -> {
                    if (request == loadId && isAttachedToWindow()) showPet(pet);
                });
            } catch (RuntimeException error) {
                FileLog.e(error);
            }
        });
    }

    private void showPet(AndroidSkeletonDrawable pet) {
        controller = new SpineController(ready -> {
            if (!play("first")) ready.getAnimationState().setAnimation(0, "idle", true);
            placeholder.setVisibility(INVISIBLE);
        });
        SpineView view = SpineView.loadFromDrawable(pet, getContext(), controller);
        view.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(view, LayoutHelper.createFrame(size, size, Gravity.CENTER));
        if (!interactive || pet.getSkeletonData().findAnimation("click") == null) return;
        setOnClickListener(v -> play("click"));
        setFocusable(true);
        GestureDetector touch = new GestureDetector(getContext(), new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onSingleTapConfirmed(MotionEvent e) { return performClick(); }
            @Override public boolean onDoubleTap(MotionEvent e) { return play("double_click") || performClick(); }
            @Override public void onLongPress(MotionEvent e) { play("pointing_down"); }
        });
        setOnTouchListener((v, e) -> touch.onTouchEvent(e) || e.getActionMasked() != MotionEvent.ACTION_DOWN);
    }

    private boolean play(String name) {
        if (!controller.isInitialized() || controller.getSkeletonDate().findAnimation(name) == null) return false;
        controller.getAnimationState().setAnimation(0, name, false);
        controller.getAnimationState().addAnimation(0, "idle", true, 0);
        return true;
    }

    @Override
    protected void onDetachedFromWindow() {
        ++loadId;
        if (egg != 0) placeholder.setVisibility(VISIBLE);
        super.onDetachedFromWindow();
    }
}
