package org.telegram.ui.Components;

import static org.telegram.messenger.LocaleController.getString;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.widget.FrameLayout;
import android.widget.ImageView;

import com.esotericsoftware.spine.android.AndroidSkeletonDrawable;
import com.esotericsoftware.spine.android.SpineController;
import com.esotericsoftware.spine.android.SpineView;

import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.R;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.Utilities;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;

public final class BygramFlamePet extends FrameLayout {
    private final ImageView placeholder;
    private final String placeholderPath;
    private final String model;
    private final int egg;
    private final boolean group;
    private final boolean active;
    private final int level;
    private final boolean lost;
    private final Paint outfitPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF outfitBounds = new RectF();
    private int[] selections = BygramPetOutfit.selections(null);
    private BygramPetOutfit.Placement[] placements = BygramPetOutfit.placements(null);
    private BygramPetOutfit.Item[] outfit = new BygramPetOutfit.Item[selections.length];
    private Bitmap[] textures = new Bitmap[selections.length];
    private boolean hasOutfit;
    private Bitmap portrait;
    private Rect portraitBounds;
    private Bitmap humanoidPortrait;
    private Rect humanoidBounds;
    private SpineController controller;
    private SpineView spineView;
    private int loadId;

    private static final float OUTFIT_TOP = .46f;
    private static final float OUTFIT_BOTTOM = .04f;
    private static final float OUTFIT_LEFT = .01f;
    private static final float OUTFIT_RIGHT = .23f;
    private final int size;
    private final boolean interactive;

    public BygramFlamePet(Context context, boolean group, int days, boolean active, boolean lost,
                          boolean dormant, int size, boolean interactive) {
        super(context);
        this.size = size;
        this.interactive = interactive;
        this.group = group;
        this.active = active;
        this.level = BygramFlameArt.level(days);
        this.lost = lost;
        String chat = group ? "group" : "private";
        String root = "bygram_flame/pet/" + chat + "/";
        String version = group ? "v1" : "v4";
        String levelPath = root + "level-" + level + "/";
        String pose = active ? "normal" : "frozen";
        boolean hatching = !lost && active && days < 3;
        placeholderPath = hatching ? "bygram_flame/pet/" + chat + "/common/egg.png"
                : BygramPetOutfit.classicPortraitPath(group, level, active);
        if (lost) {
            model = !dormant ? levelPath + "widget/" + version + "/fainted/lv" + level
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
        if (hasOutfitSpace()) {
            // Leave room for hats and handheld items without shrinking the pet.
            setPadding(AndroidUtilities.dp(size * OUTFIT_LEFT), AndroidUtilities.dp(size * OUTFIT_TOP),
                    AndroidUtilities.dp(size * OUTFIT_RIGHT), AndroidUtilities.dp(size * OUTFIT_BOTTOM));
            setClipToPadding(false);
        }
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
                if (bitmap != null) {
                    Rect bounds = egg == 0 && !lost && animate ? visibleBounds(bitmap) : null;
                    AndroidUtilities.runOnUIThread(() -> {
                        if (request != loadId) return;
                        portrait = bitmap;
                        portraitBounds = bounds;
                        placeholder.setImageBitmap(bitmap);
                        updateOutfitVisibility();
                        invalidate();
                    });
                }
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
            updateOutfitVisibility();
        });
        spineView = SpineView.loadFromDrawable(pet, getContext(), controller);
        spineView.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(spineView, LayoutHelper.createFrame(size, size, Gravity.CENTER));
        updateOutfitVisibility();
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

    public void setOutfit(JSONObject value) {
        setOutfit(BygramPetOutfit.selections(value), BygramPetOutfit.placements(value));
    }

    void setOutfit(int[] value, BygramPetOutfit.Placement[] positions) {
        if (!Arrays.equals(placements, positions)) {
            placements = positions.clone();
            invalidate();
        }
        if (Arrays.equals(selections, value)) return;
        selections = value.clone();
        BygramPetOutfit.Item[] items = new BygramPetOutfit.Item[selections.length];
        boolean humanoid = selectsHumanoid();
        hasOutfit = false;
        for (BygramPetOutfit.Category category : BygramPetOutfit.Category.values()) {
            if (!active && (category.isClothing() || category == BygramPetOutfit.Category.FORM)) continue;
            int i = category.ordinal();
            BygramPetOutfit.Item item = BygramPetOutfit.find(category, selections[i]);
            if (item != null && (!humanoid || !item.roundClothing())) {
                items[i] = item;
                hasOutfit = true;
            }
        }
        outfit = items;
        textures = new Bitmap[items.length];
        updateOutfitVisibility();
        invalidate();
        if (!wearsOutfit()) return;
        boolean loadHumanoid = selectsHumanoid() && humanoidPortrait == null;
        Utilities.globalQueue.postRunnable(() -> {
            Bitmap[] loaded = new Bitmap[items.length];
            for (int i = 0; i < items.length; i++) {
                if (items[i] != null && items[i].category() != BygramPetOutfit.Category.FORM) {
                    loaded[i] = items[i].load(getContext(), size < 150 ? "widget" : "panel", group && level == 5);
                }
            }
            Bitmap form = loadHumanoid ? BygramPetOutfit.loadForm(getContext(), group, level, true, size < 150 ? 2 : 1) : null;
            Rect formBounds = form != null ? visibleBounds(form) : null;
            AndroidUtilities.runOnUIThread(() -> {
                if (outfit != items) return;
                textures = loaded;
                if (formBounds != null) {
                    humanoidPortrait = form;
                    humanoidBounds = formBounds;
                }
                updateOutfitVisibility();
                invalidate();
            });
        });
    }

    private boolean hasOutfitSpace() {
        return egg == 0 && !lost && BygramFlameArt.animationsEnabled();
    }

    public int getOutfitWidth() {
        return hasOutfitSpace() ? size + (int) Math.ceil(size * (OUTFIT_LEFT + OUTFIT_RIGHT)) + 2 : size;
    }

    public int getOutfitHeight() {
        return hasOutfitSpace() ? size + (int) Math.ceil(size * (OUTFIT_TOP + OUTFIT_BOTTOM)) + 2 : size;
    }

    private boolean wearsOutfit() {
        return egg == 0 && !lost && hasOutfit;
    }

    private void updateOutfitVisibility() {
        if (spineView != null) spineView.setVisibility(drawDressedPortrait() ? INVISIBLE : VISIBLE);
        if (egg == 0) {
            placeholder.setVisibility(showsHumanoid() || controller != null && controller.isInitialized() ? INVISIBLE : VISIBLE);
        }
    }

    float getPlacementUnitsPerPixel() {
        if (drawDressedPortrait()) {
            Bitmap display = showsHumanoid() ? humanoidPortrait : portrait;
            Rect bounds = showsHumanoid() ? humanoidBounds : portraitBounds;
            return 600f / Math.max(1f, display.getWidth() * portraitScale(bounds));
        }
        return 600f / Math.max(1, placeholder.getWidth());
    }

    private boolean selectsHumanoid() {
        return active && selections[BygramPetOutfit.Category.FORM.ordinal()] == BygramPetOutfit.HUMANOID_FORM;
    }

    private boolean showsHumanoid() {
        return wearsOutfit() && selectsHumanoid() && humanoidBounds != null;
    }

    private boolean drawDressedPortrait() {
        return showsHumanoid() || wearsOutfit() && portraitBounds != null && controller != null && controller.isInitialized();
    }

    private float portraitScale(Rect bounds) {
        return Math.min(placeholder.getWidth() / (float) bounds.width(), placeholder.getHeight() / (float) bounds.height());
    }

    static Rect visibleBounds(Bitmap bitmap) {
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        Rect bounds = new Rect(width, height, 0, 0);
        int[] row = new int[width];
        for (int y = 0; y < height; y++) {
            bitmap.getPixels(row, 0, width, 0, y, width, 1);
            for (int x = 0; x < width; x++) {
                if ((row[x] >>> 24) == 0) continue;
                bounds.left = Math.min(bounds.left, x);
                bounds.top = Math.min(bounds.top, y);
                bounds.right = Math.max(bounds.right, x + 1);
                bounds.bottom = y + 1;
            }
        }
        return bounds.isEmpty() ? null : bounds;
    }

    // Anchors in the 600 px portraits, in Headwear, Handheld, Facewear, Buckets order.
    private static final int[][] PRIVATE_Y = {
            {265, 445, 330, 352}, {242, 445, 336, 369}, {236, 435, 343, 375},
            {200, 418, 306, 330}, {195, 418, 288, 314}
    };
    private static final int[][] GROUP_Y = {
            {210, 466, 289, 313}, {190, 460, 318, 346}, {181, 459, 299, 323},
            {160, 468, 318, 338}, {151, 463, 322, 338}
    };

    // In portrait coordinates, keep the neckline below the mouth and the cuffs above the feet.
    private record ClothingFit(int centerX, int neckline, int waist, int cuffs, int topWidth, int bottomWidth) {}

    private static final ClothingFit[] PRIVATE_CLOTHING = {
            new ClothingFit(298, 406, 458, 486, 216, 152),
            new ClothingFit(298, 419, 461, 487, 216, 151),
            new ClothingFit(299, 395, 454, 494, 221, 165),
            new ClothingFit(310, 351, 443, 494, 227, 159),
            new ClothingFit(298, 355, 438, 491, 215, 149)
    };
    private static final ClothingFit[] GROUP_CLOTHING = {
            new ClothingFit(298, 350, 425, 485, 263, 190),
            new ClothingFit(302, 388, 440, 486, 244, 181),
            new ClothingFit(301, 370, 432, 487, 245, 180),
            new ClothingFit(300, 385, 438, 487, 237, 177),
            new ClothingFit(299, 374, 436, 488, 251, 183)
    };

    private record HumanoidFit(ClothingFit clothing, int hatY, int faceY, int handY, int leftHandX, int rightHandX) {}

    private static final HumanoidFit[] PRIVATE_HUMANOID = {
            new HumanoidFit(new ClothingFit(300, 344, 448, 513, 195, 146), 160, 223, 446, 202, 399),
            new HumanoidFit(new ClothingFit(298, 362, 451, 513, 188, 143), 160, 240, 450, 207, 393),
            new HumanoidFit(new ClothingFit(300, 373, 459, 514, 195, 145), 160, 265, 459, 198, 399),
            new HumanoidFit(new ClothingFit(300, 368, 454, 514, 186, 139), 162, 256, 453, 210, 389),
            new HumanoidFit(new ClothingFit(298, 356, 452, 513, 189, 145), 157, 248, 452, 209, 396)
    };
    private static final HumanoidFit[] GROUP_HUMANOID = {
            new HumanoidFit(new ClothingFit(301, 347, 447, 513, 198, 155), 163, 232, 445, 203, 398),
            new HumanoidFit(new ClothingFit(299, 369, 453, 515, 209, 174), 156, 268, 453, 195, 407),
            new HumanoidFit(new ClothingFit(300, 372, 461, 514, 196, 152), 157, 252, 458, 205, 402),
            new HumanoidFit(new ClothingFit(298, 361, 450, 513, 182, 141), 155, 267, 446, 215, 388),
            new HumanoidFit(new ClothingFit(302, 373, 458, 514, 188, 145), 151, 298, 453, 219, 390)
    };

    private HumanoidFit humanoidFit() {
        return showsHumanoid() ? (group ? GROUP_HUMANOID : PRIVATE_HUMANOID)[level - 1] : null;
    }

    private ClothingFit clothingFit(HumanoidFit humanoid) {
        return humanoid != null ? humanoid.clothing() : (group ? GROUP_CLOTHING : PRIVATE_CLOTHING)[level - 1];
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        boolean humanoid = showsHumanoid();
        Bitmap display = humanoid ? humanoidPortrait : portrait;
        if (!wearsOutfit() || display == null) return;
        canvas.save();
        canvas.translate(placeholder.getLeft(), placeholder.getTop());
        boolean fittedPortrait = drawDressedPortrait();
        if (fittedPortrait) {
            // Spine fits the visible setup pose inside the view. Apply the same fit to the portrait and clothes.
            Rect bounds = humanoid ? humanoidBounds : portraitBounds;
            float scale = portraitScale(bounds);
            canvas.translate(placeholder.getWidth() / 2f, placeholder.getHeight() / 2f);
            canvas.scale(scale, scale);
            canvas.translate(-bounds.exactCenterX(), -bounds.exactCenterY());
            canvas.scale(display.getWidth() / 600f, display.getHeight() / 600f);
        } else {
            canvas.scale(placeholder.getWidth() / 600f, placeholder.getHeight() / 600f);
        }
        if (fittedPortrait) {
            outfitBounds.set(0, 0, 600, 600);
            canvas.drawBitmap(display, null, outfitBounds, outfitPaint);
        }
        drawClothing(canvas, BygramPetOutfit.Category.BOTTOMS);
        drawClothing(canvas, BygramPetOutfit.Category.TOPS);
        drawItem(canvas, BygramPetOutfit.Category.BUCKETS);
        drawItem(canvas, BygramPetOutfit.Category.FACEWEAR);
        drawItem(canvas, BygramPetOutfit.Category.HEADWEAR);
        drawItem(canvas, BygramPetOutfit.Category.HANDHELD);
        canvas.restore();
    }

    private void drawClothing(Canvas canvas, BygramPetOutfit.Category category) {
        int i = category.ordinal();
        Bitmap texture = textures[i];
        if (texture == null) return;
        HumanoidFit humanoid = humanoidFit();
        ClothingFit fit = clothingFit(humanoid);
        BygramPetOutfit.Item item = outfit[i];
        boolean top = category == BygramPetOutfit.Category.TOPS;
        boolean roundClothing = item.roundClothing();
        float widthLimit = top ? fit.topWidth() : roundClothing ? fit.topWidth() * .81f : fit.bottomWidth();
        float heightLimit = top ? fit.waist() - fit.neckline() + (humanoid == null ? 28 : 0)
                : fit.cuffs() - fit.waist() + (humanoid == null ? 20 : 10);
        float bitmapScale = Math.min(widthLimit / texture.getWidth(), heightLimit / texture.getHeight()) * item.scale();
        float width = texture.getWidth() * bitmapScale;
        float height = texture.getHeight() * bitmapScale;
        float centerY = top ? fit.waist() - height / 2f
                : Math.min(fit.waist() - 6 + height / 2f, fit.cuffs() - height / 2f);
        BygramPetOutfit.Placement placement = placements[i];
        float scale = placement.scale() / 100f;
        float halfWidth = width * scale / 2f;
        float halfHeight = height * scale / 2f;
        float x = fit.centerX() + placement.x();
        float y = centerY + placement.y();
        outfitBounds.set(x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight);
        canvas.drawBitmap(texture, null, outfitBounds, outfitPaint);
    }

    private void drawItem(Canvas canvas, BygramPetOutfit.Category category) {
        int i = category.ordinal();
        Bitmap texture = textures[i];
        if (texture == null) return;
        BygramPetOutfit.Item item = outfit[i];
        float x = 300;
        HumanoidFit humanoid = humanoidFit();
        float y = humanoid == null ? (group ? GROUP_Y : PRIVATE_Y)[level - 1][i] :
                switch (category) {
                    case HEADWEAR -> humanoid.hatY();
                    case HANDHELD -> humanoid.handY();
                    case FACEWEAR -> humanoid.faceY();
                    case BUCKETS -> humanoid.clothing().waist() - 70;
                    default -> throw new IllegalStateException();
                };
        float width;
        switch (category) {
            case HEADWEAR -> {
                width = 180 * item.scale();
                x += item.x();
                y += item.y() * .65f;
            }
            case HANDHELD -> {
                width = (size < 150 ? 2 : 1) * texture.getWidth() * item.scale() * 1.2f;
                boolean left = item.slot() == 4;
                if (humanoid != null) {
                    x = left ? humanoid.leftHandX() - item.x() : humanoid.rightHandX() + item.x();
                    y += item.y();
                } else {
                    x = (left ? 204 - item.x() : 396 + item.x()) + (group ? (left ? -25 : 25) : 0);
                    y += item.y();
                }
            }
            case FACEWEAR -> {
                width = 235 * item.scale();
                x += item.x();
                y += item.y() * .65f;
            }
            case BUCKETS -> {
                boolean finalBucket = group && level == 5;
                // New containers store normalized opening coordinates and width in the catalog.
                float openingX = switch (item.id()) {
                    case 107, 108 -> .5f;
                    case 109 -> finalBucket ? .464f : .455f;
                    default -> item.x();
                };
                float openingY = switch (item.id()) {
                    case 107 -> finalBucket ? .537f : .562f;
                    case 108 -> finalBucket ? .581f : .586f;
                    case 109 -> finalBucket ? .662f : .651f;
                    default -> item.y();
                };
                float openingWidth = switch (item.id()) {
                    case 107, 108 -> .45f;
                    case 109 -> .49f;
                    default -> item.scale();
                };
                if (item.christmas()) {
                    y = humanoid != null ? humanoid.faceY()
                            : (group ? GROUP_Y : PRIVATE_Y)[level - 1][BygramPetOutfit.Category.FACEWEAR.ordinal()];
                }
                float openingFit = group ? (level >= 4 ? 147 : 134) : 113;
                width = openingFit / openingWidth;
                width = Math.min(width, 390f * texture.getWidth() / texture.getHeight());
                x += (.5f - openingX) * width;
                y += (.5f - openingY) * width * texture.getHeight() / texture.getWidth();
            }
            default -> throw new IllegalStateException();
        }
        BygramPetOutfit.Placement placement = placements[i];
        x += placement.x();
        y += placement.y();
        width *= placement.scale() / 100f;
        float height = width * texture.getHeight() / texture.getWidth();
        outfitBounds.set(x - width / 2, y - height / 2, x + width / 2, y + height / 2);
        canvas.drawBitmap(texture, null, outfitBounds, outfitPaint);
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
