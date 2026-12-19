package org.telegram.ui.Components;

import android.content.Context;
import android.graphics.ImageDecoder;
import android.graphics.drawable.Animatable2;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.ImageView;

import androidx.annotation.RequiresApi;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.Utilities;
import android.widget.TextView;
import org.telegram.messenger.LocaleController;
import org.telegram.ui.ActionBar.Theme;

import java.io.IOException;

public final class BygramFlameEffect extends FrameLayout {
    private final Runnable timeout = this::stop;
    private final Theme.ResourcesProvider resourcesProvider;
    private Runnable stopVideo;
    private boolean stopped;

    public BygramFlameEffect(FrameLayout chat, int days, boolean milestone, boolean restored,
                             Theme.ResourcesProvider resourcesProvider) {
        super(chat.getContext());
        this.resourcesProvider = resourcesProvider;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        setTranslationZ(AndroidUtilities.dp(24));
        chat.addView(this, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        AndroidUtilities.runOnUIThread(timeout, 6000);
        boolean dark = BygramFlameArt.isDark(resourcesProvider);
        if (milestone && !restored && Build.VERSION.SDK_INT >= 28 && hasVideo(days)) {
            loadVideo(days, dark);
        } else {
            showFrames(days, restored, dark, milestone || restored);
        }
    }

    private static boolean hasVideo(int days) {
        return days == 3 || days == 10 || days == 30 || days == 100 || days == 200
                || days >= 300 && days <= 900 && days % 100 == 0;
    }

    @RequiresApi(28)
    private void loadVideo(int days, boolean dark) {
        Context context = getContext().getApplicationContext();
        Utilities.globalQueue.postRunnable(() -> {
            AnimatedImageDrawable decoded = null;
            try {
                Drawable drawable = ImageDecoder.decodeDrawable(ImageDecoder.createSource(
                        context.getAssets(), "bygram_flame/badge/playback/" + days + ".webp"));
                if (drawable instanceof AnimatedImageDrawable) decoded = (AnimatedImageDrawable) drawable;
            } catch (IOException | RuntimeException error) {
                FileLog.e(error);
            }
            AnimatedImageDrawable video = decoded;
            AndroidUtilities.runOnUIThread(() -> {
                if (stopped || getParent() == null) return;
                if (video == null) {
                    showFrames(days, false, dark, true);
                    return;
                }
                ImageView view = new ImageView(getContext());
                view.setScaleType(ImageView.ScaleType.FIT_CENTER);
                view.setImageDrawable(video);
                addView(view, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
                if (days <= 10) {
                    TextView count = addCount(days);
                    view.addOnLayoutChangeListener((v, left, top, right, bottom, ol, ot, or, ob) -> {
                        float height = Math.min(v.getHeight(), v.getWidth() * 448f / 252f);
                        count.setTranslationY(height * 0.09f + AndroidUtilities.dp(28));
                    });
                }
                Animatable2.AnimationCallback callback = new Animatable2.AnimationCallback() {
                    @Override public void onAnimationEnd(Drawable drawable) { AndroidUtilities.runOnUIThread(timeout); }
                };
                video.setRepeatCount(0);
                video.registerAnimationCallback(callback);
                stopVideo = () -> {
                    video.unregisterAnimationCallback(callback);
                    video.stop();
                    view.setImageDrawable(null);
                };
                video.start();
                // Some Android versions do not deliver the end callback for animated WebP.
                AndroidUtilities.cancelRunOnUIThread(timeout);
                AndroidUtilities.runOnUIThread(timeout, 4000);
            });
        });
    }

    private void showFrames(int days, boolean restored, boolean dark, boolean large) {
        int size = large ? 168 : 56;
        BygramFlameAnimation animation = new BygramFlameAnimation(getContext(),
                BygramFlameArt.transition(days, restored, dark), false, restored ? 2200 : 0, null, timeout);
        if (large) {
            addView(animation, LayoutHelper.createFrame(size, size, Gravity.CENTER, 0, 0, 0, 40));
            addCount(days);
        } else {
            addView(animation, LayoutHelper.createFrame(size, size, Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, 48, 0, 0));
        }
    }

    private TextView addCount(int days) {
        TextView count = new TextView(getContext());
        count.setText(LocaleController.formatNumber(days, ','));
        count.setTypeface(AndroidUtilities.bold());
        count.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 36);
        count.setTextColor(0xFFFFFFFF);
        count.setBackground(Theme.createRoundRectDrawable(AndroidUtilities.dp(26), 0xD97C270C));
        count.setPadding(AndroidUtilities.dp(18), 0, AndroidUtilities.dp(18), 0);
        count.setGravity(Gravity.CENTER);
        addView(count, LayoutHelper.createFrame(-2, 52, Gravity.CENTER));
        count.setTranslationY(AndroidUtilities.dp(98));
        return count;
    }

    public void stop() {
        if (getParent() instanceof FrameLayout parent) parent.removeView(this);
        else clearPlayback();
    }

    @Override
    protected void onDetachedFromWindow() {
        clearPlayback();
        super.onDetachedFromWindow();
    }

    private void clearPlayback() {
        stopped = true;
        AndroidUtilities.cancelRunOnUIThread(timeout);
        if (stopVideo != null) {
            stopVideo.run();
            stopVideo = null;
        }
    }
}
