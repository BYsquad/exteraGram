package org.telegram.ui.Components;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.text.Layout;
import android.text.SpannableString;
import android.text.SpannableStringBuilder;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.Spanned;
import android.text.style.ReplacementSpan;
import android.view.View;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.ui.ActionBar.Theme;

public final class BygramFlameBadge extends ReplacementSpan {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Drawable flame;
    private final String count;
    private final int width;
    private final int days;
    private final boolean active;
    private final Theme.ResourcesProvider resourcesProvider;
    private final View animationHost;

    public BygramFlameBadge(Context context, int days, boolean active, Theme.ResourcesProvider resourcesProvider) {
        this(context, days, active, resourcesProvider, null);
    }

    public BygramFlameBadge(Context context, int days, boolean active, Theme.ResourcesProvider resourcesProvider, View animationHost) {
        this.days = days;
        this.active = active;
        this.resourcesProvider = resourcesProvider;
        this.animationHost = animationHost;
        flame = context.getDrawable(BygramFlameArt.icon(days, active)).mutate();
        flame.setBounds(0, 0, dp(12), dp(12));
        count = LocaleController.formatNumber(days, ',');
        paint.setTypeface(AndroidUtilities.bold());
        paint.setTextSize(dp(11));
        width = dp(23) + (int) Math.ceil(paint.measureText(count));
        paint.setStrokeWidth(dp(1));
    }

    public CharSequence text() {
        SpannableString text = new SpannableString("🔥 " + count);
        text.setSpan(this, 0, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return text;
    }

    public static BygramFlameBadge find(CharSequence text) {
        if (!(text instanceof Spanned)) return null;
        BygramFlameBadge[] badges = ((Spanned) text).getSpans(0, text.length(), BygramFlameBadge.class);
        return badges.length == 0 ? null : badges[0];
    }

    public CharSequence fitAfterName(Spanned text, TextPaint paint, int width) {
        int start = text.getSpanStart(this) - 1;
        if (start < 0 || Layout.getDesiredWidth(text, paint) <= width) return text;
        CharSequence suffix = text.subSequence(start, text.length());
        float nameWidth = width - Layout.getDesiredWidth(suffix, paint);
        if (nameWidth <= 0) return TextUtils.ellipsize(text.subSequence(0, start), paint, Math.max(0, width), TextUtils.TruncateAt.END);
        return new SpannableStringBuilder(TextUtils.ellipsize(text.subSequence(0, start), paint, nameWidth, TextUtils.TruncateAt.END))
                .append(suffix);
    }

    public boolean contains(Layout layout, float x, float y) {
        if (layout == null || !(layout.getText() instanceof Spanned)) return false;
        Spanned text = (Spanned) layout.getText();
        int start = text.getSpanStart(this);
        if (start < 0) return false;
        int line = layout.getLineForOffset(start);
        if (layout.getEllipsisCount(line) > 0 && start >= layout.getLineStart(line) + layout.getEllipsisStart(line)) return false;
        if (y < layout.getLineTop(line) - dp(4) || y > layout.getLineBottom(line) + dp(4)) return false;
        Path selection = new Path();
        layout.getSelectionPath(start, text.getSpanEnd(this), selection);
        RectF bounds = new RectF();
        selection.computeBounds(bounds, true);
        return x >= bounds.left && x <= bounds.right;
    }

    public int width() {
        return width;
    }

    public void draw(Canvas canvas, float left, float centerY) {
        paint.setColor(BygramFlameArt.color(days, active, BygramFlameArt.isDark(resourcesProvider)));
        float halfStroke = paint.getStrokeWidth() / 2f;
        paint.setStyle(Paint.Style.STROKE);
        canvas.drawRoundRect(left + halfStroke, centerY - dp(8) + halfStroke,
                left + width - halfStroke, centerY + dp(8) - halfStroke, dp(8), dp(8), paint);
        paint.setStyle(Paint.Style.FILL);
        canvas.save();
        canvas.translate(left + dp(5), centerY - dp(6));
        if (animationHost != null && animationHost.isShown() && BygramFlameArt.animationsEnabled()) {
            float phase = (SystemClock.uptimeMillis() % 2300) * (float) (2 * Math.PI / 2300);
            float wave = (float) Math.sin(phase);
            canvas.rotate(wave * 7, dp(6), dp(10));
            canvas.scale(1 - wave * 0.04f, 1 + wave * 0.07f, dp(6), dp(10));
            animationHost.postInvalidateDelayed(42);
        }
        flame.draw(canvas);
        canvas.restore();
        canvas.drawText(count, left + dp(18), centerY - (paint.ascent() + paint.descent()) / 2f, paint);
    }

    @Override
    public int getSize(Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
        return width;
    }

    @Override
    public void draw(Canvas canvas, CharSequence text, int start, int end, float x, int top, int y, int bottom, Paint paint) {
        draw(canvas, x, y + (paint.ascent() + paint.descent()) / 2f);
    }
}
