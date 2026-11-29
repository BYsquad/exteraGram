package org.telegram.ui.Components;

import android.animation.ValueAnimator;
import android.os.Build;

import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.Theme;

final class BygramFlameArt {
    private static final int[] ACTIVE_ICONS = {
        R.drawable.bygram_flame_light_1, R.drawable.bygram_flame_light_2, R.drawable.bygram_flame_light_3,
        R.drawable.bygram_flame_light_4, R.drawable.bygram_flame_light_5
    };
    private static final int[] PENDING_ICONS = {
        R.drawable.bygram_flame_gray_1, R.drawable.bygram_flame_gray_2, R.drawable.bygram_flame_gray_3,
        R.drawable.bygram_flame_gray_4, R.drawable.bygram_flame_gray_5
    };
    private static final int[][] ACTIVE_COLORS = {
        {0xffff6613, 0xffff480f, 0xffff3054, 0xfffd21f6, 0xffa656ff},
        {0xffff8846, 0xffff7246, 0xffff5a77, 0xffff58f9, 0xffba7cff}
    };
    private static final int[][] CONTINUE = {
        {R.raw.bygram_flame_continue_light_1, R.raw.bygram_flame_continue_light_2, R.raw.bygram_flame_continue_light_3,
            R.raw.bygram_flame_continue_light_4, R.raw.bygram_flame_continue_light_5},
        {R.raw.bygram_flame_continue_dark_1, R.raw.bygram_flame_continue_dark_2, R.raw.bygram_flame_continue_dark_3,
            R.raw.bygram_flame_continue_dark_4, R.raw.bygram_flame_continue_dark_5}
    };
    private static final int[][] RESTORE = {
        {R.raw.bygram_flame_restore_light_1, R.raw.bygram_flame_restore_light_2, R.raw.bygram_flame_restore_light_3,
            R.raw.bygram_flame_restore_light_4, R.raw.bygram_flame_restore_light_5},
        {R.raw.bygram_flame_restore_dark_1, R.raw.bygram_flame_restore_dark_2, R.raw.bygram_flame_restore_dark_3,
            R.raw.bygram_flame_restore_dark_4, R.raw.bygram_flame_restore_dark_5}
    };

    private static final int[] EVOLUTION_DAYS = {3, 10, 30, 100, 200};

    static int level(int days) {
        for (int i = EVOLUTION_DAYS.length - 1; i > 0; i--) {
            if (days >= EVOLUTION_DAYS[i]) return i + 1;
        }
        return 1;
    }

    static int nextTransformation(int days) {
        for (int threshold : EVOLUTION_DAYS) {
            if (days < threshold) return threshold;
        }
        return 0;
    }

    static int icon(int days, boolean active) {
        return (active ? ACTIVE_ICONS : PENDING_ICONS)[level(days) - 1];
    }

    static int color(int days, boolean active, boolean dark) {
        if (!active) return dark ? 0x99ffffff : 0x56000000;
        return ACTIVE_COLORS[dark ? 1 : 0][level(days) - 1];
    }

    static boolean isDark(Theme.ResourcesProvider resourcesProvider) {
        return resourcesProvider != null ? resourcesProvider.isDark() : Theme.isCurrentThemeDark();
    }

    static int transition(int days, boolean restored, boolean dark) {
        if (!restored && days < 3) return dark ? R.raw.bygram_flame_active_dark : R.raw.bygram_flame_active_light;
        return (restored ? RESTORE : CONTINUE)[dark ? 1 : 0][level(days) - 1];
    }

    static boolean animationsEnabled() {
        return Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled();
    }

    private BygramFlameArt() {}
}
