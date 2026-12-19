package org.telegram.ui;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.formatPluralString;
import static org.telegram.messenger.LocaleController.formatString;
import static org.telegram.messenger.LocaleController.getString;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.exteragram.messenger.regdate.RegDateController;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BygramYearReview;
import org.telegram.messenger.BygramYearReview.Totals;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MediaController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserObject;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.LayoutHelper;

import java.io.File;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

public final class BygramYearReviewActivity extends BaseFragment {
    private static final int SHARE_REVIEW = 1;
    private static final int NIGHT = 0xff121b2e;
    private static final int ICE = 0xff9bf4dd;
    private static final int WHITE = 0xfff2f8ff;
    private static final int MIST = 0xffbfcde7;
    private static final int PANEL = 0xff1b2941;
    private static final int TILE = 0xff243751;
    private static final int BORDER = 0xff344a65;

    private final long peer;
    private final boolean self;
    private final BygramYearReview statistics;
    private final Runnable render = this::render;
    private final Runnable onChange = this::onStatisticsChanged;
    private final Runnable refreshSpy = this::refreshSpy;
    private ScrollView scroll;
    private LinearLayout rows;
    private View spySection;
    private ActionBarMenuItem shareItem;
    private boolean excludePrivate;
    private List<TLRPC.InputPeer> sentPeers;
    private long allTimeSent;
    private boolean approximateSent, countingSent;
    private int sentIndex, sentGeneration;
    private TextView sentProgress;
    private final Runnable nextSent = this::countNextChat;
    private TextView heroCount, heroCaption;
    private android.widget.ProgressBar progress;
    private TextView progressPercent;
    private WinterLandscape landscape;
    private boolean topExpanded, spyExpanded, resumed;
    private boolean hadConversation;
    private BygramYearReview.Review displayedReview;
    private long[] spyCounts;
    private String accountAge;

    public BygramYearReviewActivity(int account, long peer) {
        currentAccount = account;
        this.peer = peer;
        self = peer == getUserConfig().getClientUserId();
        statistics = BygramYearReview.get(account);
    }

    @Override
    public boolean isLightStatusBar() {
        return false;
    }

    @Override
    public int getNavigationBarColor() {
        return NIGHT;
    }

    @Override
    public View createView(Context context) {
        actionBar.setTitle(getString(R.string.BygramYearReview));
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setBackgroundColor(NIGHT);
        actionBar.setTitleColor(WHITE);
        actionBar.setItemsColor(WHITE, false);
        actionBar.setItemsBackgroundColor(BORDER, false);
        actionBar.setCastShadows(false);
        shareItem = actionBar.createMenu().addItemWithWidth(SHARE_REVIEW, R.drawable.msg_shareout, dp(48), getString(R.string.ShareFile));
        actionBar.createMenu().addItemWithWidth(2, R.drawable.msg_settings, dp(48), getString(R.string.Settings));
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) finishFragment();
                else if (id == SHARE_REVIEW) showShareOptions();
                else if (id == 2) {
                    AlertDialog.Builder options = new AlertDialog.Builder(getContext(), getResourceProvider())
                            .setTitle(getString(R.string.BygramYearReview))
                            .setPositiveButton(getString(statistics.isPaused() ? R.string.BygramResumeReview : R.string.BygramPauseReview),
                                    (dialog, which) -> statistics.setPaused(!statistics.isPaused()))
                            .setNegativeButton(getString(R.string.Cancel), null);
                    if (self) options.setNeutralButton(getString(excludePrivate ? R.string.BygramIncludePrivate : R.string.BygramExcludePrivate),
                            (dialog, which) -> {
                                excludePrivate = !excludePrivate;
                                stopCounting();
                                sentPeers = null;
                                render();
                            });
                    showDialog(options.create());
                }
            }
        });
        scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(NIGHT);
        scroll.setClipToPadding(false);
        LinearLayout page = new LinearLayout(context);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(16), dp(12), dp(16), dp(24));
        scroll.addView(page);

        FrameLayout hero = new FrameLayout(context);
        hero.setBackground(surface(PANEL, 26, BORDER));
        hero.setClipToOutline(true);
        landscape = new WinterLandscape(context);
        hero.addView(landscape, LayoutHelper.createFrame(-1, -1));
        scroll.setOnScrollChangeListener((view, x, y, oldX, oldY) -> landscape.invalidate());
        LinearLayout heroText = new LinearLayout(context);
        heroText.setOrientation(LinearLayout.VERTICAL);
        heroText.setGravity(Gravity.CENTER);
        heroText.setMinimumHeight(dp(218));
        heroText.setPadding(dp(20), dp(28), dp(20), dp(36));
        TextView year = label(context, "2026", 17, ICE, true);
        year.setLetterSpacing(0.28f);
        heroText.addView(year, LayoutHelper.createLinear(-2, -2));
        heroCount = label(context, "", 48, WHITE, true);
        heroCount.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        heroCount.setGravity(Gravity.CENTER);
        heroText.addView(heroCount, LayoutHelper.createLinear(-1, -2));
        heroCaption = label(context, "", 16, WHITE, false);
        heroCaption.setGravity(Gravity.CENTER);
        heroText.addView(heroCaption, LayoutHelper.createLinear(-1, -2, 0, 10, 0, 0));
        progress = new android.widget.ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(10_000);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(ICE));
        progress.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(ICE));
        progress.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(BORDER));
        progress.setContentDescription(getString(R.string.BygramYearCalculating));
        heroText.addView(progress, LayoutHelper.createLinear(-1, 8, 0, 12, 0, 0));
        progressPercent = label(context, "", 13, ICE, true);
        progressPercent.setGravity(Gravity.CENTER);
        heroText.addView(progressPercent, LayoutHelper.createLinear(-1, -2, 0, 4, 0, 0));
        hero.addView(heroText, LayoutHelper.createFrame(-1, -2));
        page.addView(hero, LayoutHelper.createLinear(-1, -2));

        rows = new LinearLayout(context);
        rows.setOrientation(LinearLayout.VERTICAL);
        page.addView(rows, LayoutHelper.createLinear(-1, -2));
        fragmentView = scroll;
        if (self) {
            RegDateController.getInstance(currentAccount).fetchLocalRegistrationDate(peer, date -> {
                if (date != null) {
                    LocalDate created = Instant.ofEpochSecond(date.getTimestamp()).atZone(ZoneId.systemDefault()).toLocalDate();
                    Period age = Period.between(created, LocalDate.now());
                    if (!age.isNegative()) {
                        ArrayList<String> parts = new ArrayList<>();
                        if (age.getYears() > 0) parts.add(formatPluralString("Years", age.getYears()));
                        if (age.getMonths() > 0) parts.add(formatPluralString("Months", age.getMonths()));
                        if (parts.isEmpty()) parts.add(formatPluralString("Days", age.getDays()));
                        accountAge = formatString(R.string.BygramYearApproximateAge, String.join(" ", parts));
                    }
                }
                scheduleRender();
            });
        }
        render();
        return scroll;
    }

    private void showShareOptions() {
        if (getContext() == null || shareItem.getVisibility() != View.VISIBLE) return;
        showDialog(new AlertDialog.Builder(getContext(), getResourceProvider())
                .setTitle(getString(R.string.BygramYearReview))
                .setMessage(getString(self ? R.string.BygramYearShareAccount : R.string.BygramYearShareChat))
                .setPositiveButton(getString(R.string.ShareFile), (dialog, which) -> exportReview(false))
                .setNeutralButton(getString(R.string.SaveToGallery), (dialog, which) -> exportReview(true))
                .setNegativeButton(getString(R.string.Cancel), null)
                .create());
    }

    private void exportReview(boolean save) {
        if (getParentActivity() == null) return;
        View page = scroll.getChildAt(0);
        int width = page.getWidth();
        int height = spySection == null ? page.getHeight() : rows.getTop() + spySection.getTop();
        if (width <= 0 || height <= 0) return;
        float scale = Math.min(1f, Math.min(1440f / width, 4096f / height));
        Bitmap image = Bitmap.createBitmap(Math.max(1, Math.round(width * scale)), Math.max(1, Math.round(height * scale)), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(image);
        canvas.drawColor(NIGHT);
        canvas.scale(scale, scale);
        page.draw(canvas);

        Utilities.globalQueue.postRunnable(() -> {
            String fileName = "BYgram-2026-" + UUID.randomUUID() + ".png";
            Uri uri = AndroidUtilities.getBitmapShareUri(image, fileName, Bitmap.CompressFormat.PNG);
            image.recycle();
            AndroidUtilities.runOnUIThread(() -> {
                if (getParentActivity() == null) return;
                if (uri == null) {
                    showDialog(new AlertDialog.Builder(getContext()).setMessage(getString(R.string.ErrorOccurred))
                            .setPositiveButton(getString(R.string.OK), null).create());
                } else if (save) {
                    File file = new File(AndroidUtilities.getCacheDir(), fileName);
                    MediaController.saveFile(file.getAbsolutePath(), getParentActivity(), 0, fileName, "image/png");
                } else {
                    Intent intent = new Intent(Intent.ACTION_SEND).setType("image/png")
                            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    intent.setClipData(android.content.ClipData.newRawUri(fileName, uri));
                    try {
                        getParentActivity().startActivity(Intent.createChooser(intent, getString(R.string.ShareFile)));
                    } catch (android.content.ActivityNotFoundException error) {
                        FileLog.e(error);
                    }
                }
            });
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        resumed = true;
        if (landscape != null) landscape.invalidate();
        statistics.addListener(onChange);
        if (self) statistics.watchAccount(true);
        else statistics.prioritize(peer);
        render();
        if (spyExpanded) refreshSpy();
    }

    @Override
    public void onPause() {
        resumed = false;
        stopCounting();
        statistics.removeListener(onChange);
        if (self) statistics.watchAccount(false);
        else statistics.releasePriority(peer);
        AndroidUtilities.cancelRunOnUIThread(render);
        AndroidUtilities.cancelRunOnUIThread(refreshSpy);
        super.onPause();
    }

    private void scheduleRender() {
        if (!resumed) return;
        AndroidUtilities.cancelRunOnUIThread(render);
        AndroidUtilities.runOnUIThread(render, 120);
    }

    private void onStatisticsChanged() {
        if (self || displayedReview == null || statistics.getReview(peer) != displayedReview || statistics.hasConversation(peer) != hadConversation) {
            scheduleRender();
        }
    }

    private void render() {
        if (rows == null) return;
        int scrollY = scroll.getScrollY();
        rows.removeAllViews();
        spySection = null;
        if (self) {
            BygramYearReview.AccountReview review = statistics.getAccountReview(excludePrivate);
            if (review == null) {
                updateHero(null, R.string.BygramYearCalculating);
            } else {
                updateHero(review.sent().messages, R.string.BygramSentYear);
                renderAccount(review);
            }
        } else {
            displayedReview = statistics.getReview(peer);
            hadConversation = statistics.hasConversation(peer);
            if (displayedReview != null) {
                updateHero(displayedReview.sent().messages + displayedReview.received().messages, R.string.BygramYearMessages);
                renderConversation(displayedReview);
            } else {
                updateHero(null, hadConversation || statistics.isWaitingForHistory(peer)
                        ? R.string.BygramYearCalculating : R.string.BygramYearNoHistory);
            }
        }
        if (scrollY != 0) scroll.post(() -> scroll.scrollTo(0, scrollY));
    }

    private void updateHero(Long count, int caption) {
        boolean reveal = count != null && (heroCount.getVisibility() != View.VISIBLE || heroCount.getText().length() == 0);
        heroCount.setVisibility(count == null ? View.GONE : View.VISIBLE);
        if (count != null) heroCount.setText(number(count));
        boolean calculating = caption == R.string.BygramYearCalculating;
        heroCaption.setText(calculating ? statistics.getProgressStatus(peer) : getString(caption));
        shareItem.setVisibility(count == null ? View.GONE : View.VISIBLE);
        progress.setVisibility(calculating ? View.VISIBLE : View.GONE);
        int percent = calculating ? statistics.getProgressBasisPoints(peer) : -1;
        progressPercent.setVisibility(percent >= 0 ? View.VISIBLE : View.GONE);
        if (calculating) {
            progress.setIndeterminate(percent < 0);
            if (percent >= 0) {
                progress.setProgress(percent);
                progressPercent.setText(String.format(Locale.US, "%.2f%%", percent / 100.0));
            }
        }
        if (reveal && animationsEnabled()) {
            heroCount.setAlpha(0f);
            heroCount.setTranslationY(dp(12));
            heroCount.animate().alpha(1f).translationY(0f).setDuration(350).start();
        }
    }

    private void stopCounting() {
        sentGeneration++;
        countingSent = false;
        AndroidUtilities.cancelRunOnUIThread(nextSent);
    }

    private void countNextChat() {
        if (!countingSent || !resumed) return;
        int generation = sentGeneration;
        BygramYearReview.countSent(getConnectionsManager(), classGuid, sentPeers.get(sentIndex), false, count -> {
            if (generation != sentGeneration || !resumed) return;
            if (count == null) {
                countingSent = false;
            } else {
                allTimeSent += count.messages();
                approximateSent |= count.approximate();
                countingSent = ++sentIndex < sentPeers.size();
                if (countingSent) AndroidUtilities.runOnUIThread(nextSent, 500);
            }
            if (countingSent && sentProgress != null) {
                sentProgress.setText(sentIndex + " / " + sentPeers.size());
            } else {
                scheduleRender();
            }
        });
    }

    private void renderSentTotal(LinearLayout summary) {
        sentProgress = null;
        if (sentPeers != null && sentIndex == sentPeers.size()) {
            row(summary, getString(R.string.BygramSentTotal), (approximateSent ? "≈ " : "") + number(allTimeSent));
        } else if (countingSent) {
            sentProgress = row(summary, getString(R.string.BygramSentTotal), sentIndex + " / " + sentPeers.size());
        } else {
            if (sentPeers != null) {
                row(summary, getString(R.string.BygramSentTotal), sentIndex + " / " + sentPeers.size());
            }
            button(summary, sentPeers == null ? R.string.BygramCountSent : R.string.Retry, () -> {
                if (countingSent) return;
                if (sentPeers == null) {
                    sentPeers = self ? statistics.messagePeers(excludePrivate)
                            : java.util.Collections.singletonList(getMessagesController().getInputPeer(peer));
                    allTimeSent = sentIndex = 0;
                    approximateSent = false;
                }
                countingSent = sentIndex < sentPeers.size();
                render();
                countNextChat();
            });
        }
    }

    private void renderAccount(BygramYearReview.AccountReview review) {
        Totals sent = review.sent();
        LinearLayout summary = section(getString(R.string.BygramYearYourActivity));
        metrics(summary, new int[]{R.string.BygramYearAccountAge, R.string.BygramYearVoices,
                        R.string.BygramYearPhotos, R.string.BygramYearVideos, R.string.BygramYearStickers},
                accountAge == null ? getString(R.string.BygramYearUnavailable) : accountAge,
                voice(sent), number(sent.photos), number(sent.videos), number(sent.stickers));
        metrics(summary, new int[]{R.string.BygramYearGiftsSent, R.string.BygramYearGiftsReceived},
                number(sent.gifts), number(review.giftsReceived()));
        renderSentTotal(summary);

        LinearLayout top = section(getString(R.string.BygramYearTopContacts));
        int limit = Math.min(topExpanded ? 10 : 5, review.contacts().size());
        for (int i = 0; i < limit; i++) {
            BygramYearReview.Contact contact = review.contacts().get(i);
            String name = UserObject.getUserName(getMessagesController().getUser(contact.id()));
            row(top, (i + 1) + ". " + name, formatString(R.string.BygramYearMessageCount, number(contact.messages())));
        }
        if (limit == 0) note(top, R.string.BygramYearNoContacts);
        if (review.contacts().size() > 5) {
            button(top, topExpanded ? R.string.ShowLess : R.string.BygramYearShowTopTen, () -> {
                topExpanded = !topExpanded;
                render();
            });
        }
    }

    private void renderConversation(BygramYearReview.Review review) {
        Totals sent = review.sent();
        Totals received = review.received();
        String name = UserObject.getUserName(getMessagesController().getUser(peer));
        LinearLayout summary = section(getString(R.string.BygramYearTogether));
        metrics(summary, new int[]{R.string.BygramYearVoices, R.string.BygramYearPhotos,
                        R.string.BygramYearVideos, R.string.BygramYearStickers},
                voice(sent.voices + received.voices, sent.voiceSeconds + received.voiceSeconds),
                number(sent.photos + received.photos), number(sent.videos + received.videos),
                number(sent.stickers + received.stickers));
        renderParticipant(getString(R.string.BygramYearYou), sent);
        renderParticipant(name, received);
        renderSentTotal(section(null));

        LinearLayout spy = section(null);
        spySection = spy;
        button(spy, spyExpanded ? R.string.BygramYearHideSpy : R.string.BygramYearSpy, () -> {
            spyExpanded = !spyExpanded;
            render();
            if (spyExpanded) refreshSpy();
            else AndroidUtilities.cancelRunOnUIThread(refreshSpy);
        });
        if (spyExpanded) {
            if (spyCounts != null) {
                row(spy, getString(R.string.BygramYearYou), formatString(R.string.BygramYearDeletedCount, number(spyCounts[0])));
                row(spy, name, formatString(R.string.BygramYearDeletedCount, number(spyCounts[1])));
            } else {
                note(spy, R.string.BygramYearUnavailable);
            }
            note(spy, R.string.BygramYearSpyInfo);
        }
    }

    private void renderParticipant(String title, Totals totals) {
        LinearLayout participant = section(title);
        metrics(participant, new int[]{R.string.BygramYearMessages, R.string.BygramYearVoices,
                        R.string.BygramYearPhotos, R.string.BygramYearVideos, R.string.BygramYearGiftsSent},
                number(totals.messages), voice(totals), number(totals.photos), number(totals.videos), number(totals.gifts));
    }

    private void refreshSpy() {
        if (!resumed || !spyExpanded) return;
        AndroidUtilities.cancelRunOnUIThread(refreshSpy);
        statistics.getSpyCounts(peer, counts -> {
            if (!resumed || !spyExpanded) return;
            if (!Arrays.equals(spyCounts, counts)) {
                spyCounts = counts;
                scheduleRender();
            }
            AndroidUtilities.runOnUIThread(refreshSpy, 3000);
        });
    }

    private String number(long count) {
        return LocaleController.formatNumber(count, ' ');
    }

    private String voice(Totals totals) {
        return voice(totals.voices, totals.voiceSeconds);
    }

    private String voice(long count, double seconds) {
        return formatString(R.string.BygramYearVoiceCount, number(count),
                LocaleController.formatDuration((int) Math.min(Math.round(seconds), Integer.MAX_VALUE)));
    }

    private LinearLayout section(String title) {
        Context context = rows.getContext();
        LinearLayout section = new LinearLayout(context);
        section.setOrientation(LinearLayout.VERTICAL);
        section.setBackground(surface(PANEL, 22, BORDER));
        section.setPadding(dp(12), dp(12), dp(12), dp(12));
        rows.addView(section, LayoutHelper.createLinear(-1, -2, 0, 14, 0, 0));
        if (title != null) {
            TextView header = label(context, title, 18, WHITE, true);
            if (Build.VERSION.SDK_INT >= 28) header.setAccessibilityHeading(true);
            section.addView(header, LayoutHelper.createLinear(-1, -2, 4, 2, 4, 10));
        }
        return section;
    }

    private TextView row(LinearLayout section, String title, String value) {
        Context context = section.getContext();
        LinearLayout cell = new LinearLayout(context);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setPadding(dp(10), dp(9), dp(10), dp(9));
        cell.addView(label(context, title, 16, WHITE, true));
        TextView detail = label(context, value, 13, MIST, false);
        cell.addView(detail);
        section.addView(cell, LayoutHelper.createLinear(-1, -2));
        return detail;
    }

    private void metrics(LinearLayout section, int[] captions, String... values) {
        Context context = section.getContext();
        boolean singleColumn = context.getResources().getConfiguration().fontScale >= 1.3f;
        int columns = singleColumn ? 1 : 2;
        for (int i = 0; i < captions.length; i += columns) {
            LinearLayout line = new LinearLayout(context);
            section.addView(line, LayoutHelper.createLinear(-1, -2, 0, i == 0 && section.getChildCount() == 1 ? 0 : 8, 0, 0));
            for (int j = i; j < Math.min(i + columns, captions.length); j++) {
                LinearLayout tile = new LinearLayout(context);
                tile.setOrientation(LinearLayout.VERTICAL);
                tile.setGravity(Gravity.CENTER_VERTICAL);
                tile.setPadding(dp(12), dp(10), dp(12), dp(10));
                tile.setMinimumHeight(dp(72));
                tile.setBackground(surface(TILE, 15, 0));
                tile.addView(label(context, values[j], 19, ICE, true), LayoutHelper.createLinear(-1, -2));
                tile.addView(label(context, getString(captions[j]), 13, MIST, false),
                        LayoutHelper.createLinear(-1, -2, 0, 4, 0, 0));
                LinearLayout.LayoutParams params = LayoutHelper.createLinear(0, -1, 1f);
                if (j != i) params.setMarginStart(dp(8));
                line.addView(tile, params);
            }
        }
    }

    private void button(LinearLayout section, int label, Runnable click) {
        TextView cell = label(section.getContext(), getString(label), 15, NIGHT, true);
        cell.setGravity(Gravity.CENTER);
        cell.setMinimumHeight(dp(48));
        cell.setPadding(dp(12), dp(8), dp(12), dp(8));
        cell.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x350f1a2e), surface(ICE, 14, 0), null));
        cell.setOnClickListener(v -> click.run());
        section.addView(cell, LayoutHelper.createLinear(-1, -2));
    }

    private void note(LinearLayout parent, int label) {
        TextView text = label(parent.getContext(), getString(label), 14, MIST, false);
        text.setPadding(dp(10), dp(12), dp(10), dp(8));
        parent.addView(text, LayoutHelper.createLinear(-1, -2));
    }

    private static TextView label(Context context, String text, int size, int color, boolean bold) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(AndroidUtilities.bold());
        return view;
    }

    private static GradientDrawable surface(int color, int radius, int border) {
        GradientDrawable result = new GradientDrawable();
        result.setColor(color);
        result.setCornerRadius(dp(radius));
        if (border != 0) result.setStroke(dp(1), border);
        return result;
    }

    private static boolean animationsEnabled() {
        return Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled();
    }

    private final class WinterLandscape extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path shape = new Path();
        private final android.graphics.Rect visible = new android.graphics.Rect();
        private LinearGradient sky, aurora;

        WinterLandscape(Context context) {
            super(context);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            if (w == 0 || h == 0) return;
            sky = new LinearGradient(0, 0, w, h, 0xff162b4b, 0xff1d405d, Shader.TileMode.CLAMP);
            aurora = new LinearGradient(0, 0, w, 0, new int[]{0x0084f4d5, 0x4984f4d5, 0x529090ff, 0x009090ff},
                    null, Shader.TileMode.CLAMP);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            boolean animate = animationsEnabled();
            long now = animate ? SystemClock.uptimeMillis() : 0;
            float sway = (float) Math.sin((now % 12000) * Math.PI / 6000) * dp(12);
            paint.setShader(sky);
            canvas.drawRect(0, 0, w, h, paint);
            paint.setShader(aurora);
            shape.reset();
            shape.moveTo(0, h * .37f);
            shape.cubicTo(w * .3f, h * .38f + sway, w * .62f, h * .03f - sway, w, h * .14f);
            shape.cubicTo(w * .73f, h * .12f, w * .39f, h * .57f + sway, 0, h * .48f);
            shape.close();
            canvas.drawPath(shape, paint);
            paint.setShader(null);

            paint.setColor(0xff416985);
            shape.reset();
            shape.moveTo(0, h * .85f);
            shape.lineTo(w * .16f, h * .71f);
            shape.lineTo(w * .35f, h * .88f);
            shape.lineTo(w * .67f, h * .78f);
            shape.lineTo(w * .84f, h * .65f);
            shape.lineTo(w, h * .78f);
            shape.lineTo(w, h);
            shape.lineTo(0, h);
            shape.close();
            canvas.drawPath(shape, paint);

            paint.setColor(0xffbdddec);
            shape.reset();
            shape.moveTo(0, h * .96f);
            shape.cubicTo(w * .34f, h * .8f, w * .65f, h * 1.03f, w, h * .89f);
            shape.lineTo(w, h);
            shape.lineTo(0, h);
            shape.close();
            canvas.drawPath(shape, paint);

            for (int i = 0; i < 26; i++) {
                float x = ((i * 59 + 19) % 101) * w / 101f + sway * (.3f + .15f * (i % 4));
                float y = (((i * 83 + 11) % 107) / 107f + now % (7000 + i * 500) / (7000f + i * 500f)) % 1f;
                paint.setColor(i % 4 == 0 ? 0xaaffffff : 0x60e8f9ff);
                canvas.drawCircle(x, h * y, dp(1) * (i % 4 == 0 ? 1.5f : .55f), paint);
            }
            if (animate && resumed && isShown() && getLocalVisibleRect(visible)) {
                postInvalidateDelayed(42);
            }
        }
    }
}
