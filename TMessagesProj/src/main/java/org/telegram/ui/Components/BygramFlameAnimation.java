package org.telegram.ui.Components;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.view.View;
import android.view.animation.LinearInterpolator;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.Utilities;

final class BygramFlameAnimation extends View {
    private static final int FRAME_SIZE = 144;
    private static final int FRAMES_PER_SECOND = 30;

    private final int resource;
    private final boolean loop;
    private final Runnable onReady;
    private final Runnable onFinish;
    private final long minimumDuration;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect source = new Rect();
    private final Rect destination = new Rect();
    private Bitmap sheet;
    private ValueAnimator animator;
    private int columns;
    private int frame;
    private int loadId;

    BygramFlameAnimation(Context context, int resource, boolean loop, Runnable onReady, Runnable onFinish) {
        this(context, resource, loop, 0, onReady, onFinish);
    }

    BygramFlameAnimation(Context context, int resource, boolean loop, long minimumDuration, Runnable onReady, Runnable onFinish) {
        super(context);
        this.resource = resource;
        this.loop = loop;
        this.onReady = onReady;
        this.onFinish = onFinish;
        this.minimumDuration = minimumDuration;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        int request = ++loadId;
        Utilities.globalQueue.postRunnable(() -> {
            Bitmap decoded = null;
            try {
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inScaled = false;
                decoded = BitmapFactory.decodeResource(getResources(), resource, options);
            } catch (RuntimeException error) {
                FileLog.e(error);
            }
            Bitmap bitmap = decoded;
            AndroidUtilities.runOnUIThread(() -> {
                if (request != loadId || !isAttachedToWindow()) return;
                if (bitmap == null || bitmap.getWidth() % FRAME_SIZE != 0 || bitmap.getHeight() % FRAME_SIZE != 0) {
                    if (onFinish != null) onFinish.run();
                    return;
                }
                start(bitmap);
            });
        });
    }

    private void start(Bitmap bitmap) {
        sheet = bitmap;
        columns = bitmap.getWidth() / FRAME_SIZE;
        int frames = columns * (bitmap.getHeight() / FRAME_SIZE);
        frame = 0;
        invalidate();
        if (onReady != null) onReady.run();
        animator = ValueAnimator.ofInt(0, frames);
        animator.setDuration(Math.max(minimumDuration, frames * 1000L / FRAMES_PER_SECOND));
        animator.setInterpolator(new LinearInterpolator());
        if (loop) animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.addUpdateListener(animation -> {
            int next = Math.min(frames - 1, (int) animation.getAnimatedValue());
            if (frame != next) {
                frame = next;
                invalidate();
            }
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (animator != animation) return;
                animator = null;
                if (onFinish != null) AndroidUtilities.runOnUIThread(onFinish);
            }
        });
        animator.start();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (sheet == null) return;
        int x = (frame % columns) * FRAME_SIZE;
        int y = (frame / columns) * FRAME_SIZE;
        source.set(x, y, x + FRAME_SIZE, y + FRAME_SIZE);
        destination.set(0, 0, getWidth(), getHeight());
        canvas.drawBitmap(sheet, source, destination, paint);
    }

    @Override
    protected void onDetachedFromWindow() {
        ++loadId;
        ValueAnimator previous = animator;
        animator = null;
        if (previous != null) previous.cancel();
        sheet = null;
        super.onDetachedFromWindow();
    }
}
