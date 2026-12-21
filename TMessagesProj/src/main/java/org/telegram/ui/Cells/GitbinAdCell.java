package org.telegram.ui.Cells;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.ImageReceiver;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.GramAdsController;
import org.telegram.ui.LaunchActivity;

/**
 * Pinned ad row shown at the top of the main chat list (Rubika style):
 * avatar, title, description and a small badge ("تبلیغ") - all colors come from the server.
 * A view is counted once the row has been at least half visible for about a second.
 */
public class GitbinAdCell extends View {

    private GramAdsController.Ad ad;
    private final ImageReceiver avatar = new ImageReceiver(this);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Rect visRect = new Rect();
    private boolean attached;
    private boolean counted;
    private boolean touching;
    private float downX, downY;

    private final Runnable checker = new Runnable() {
        @Override
        public void run() {
            if (!attached || ad == null || counted) {
                return;
            }
            if (isVisibleEnough()) {
                counted = true;
                GramAdsController.getInstance(UserConfig.selectedAccount).trackView(ad);
                return;
            }
            AndroidUtilities.runOnUIThread(this, 1000);
        }
    };

    public GitbinAdCell(Context context) {
        super(context);
        avatar.setRoundRadius(dp(26));
        setClickable(true);
    }

    private static Typeface bold() {
        try {
            return AndroidUtilities.bold();
        } catch (Throwable e) {
            return Typeface.DEFAULT_BOLD;
        }
    }

    private static Typeface reg() {
        try {
            Typeface tf = AndroidUtilities.getTypeface("fonts/fontmamad.ttf");
            return tf != null ? tf : Typeface.DEFAULT;
        } catch (Throwable e) {
            return Typeface.DEFAULT;
        }
    }

    public void setAd(GramAdsController.Ad ad) {
        this.ad = ad;
        counted = false;
        if (ad != null && !TextUtils.isEmpty(ad.avatarUrl)) {
            avatar.setImage(ImageLocation.getForPath(ad.avatarUrl), "52_52", null, null, null, 0);
        } else {
            avatar.setImageBitmap((Drawable) null);
        }
        scheduleCheck();
        invalidate();
    }

    private void scheduleCheck() {
        AndroidUtilities.cancelRunOnUIThread(checker);
        if (attached && ad != null && !counted) {
            AndroidUtilities.runOnUIThread(checker, 1000);
        }
    }

    private boolean isVisibleEnough() {
        if (!isShown() || !hasWindowFocus() || getWidth() == 0 || getHeight() == 0) {
            return false;
        }
        if (!getGlobalVisibleRect(visRect)) {
            return false;
        }
        return visRect.height() >= getHeight() * 0.5f && visRect.width() >= getWidth() * 0.5f;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        avatar.onAttachedToWindow();
        scheduleCheck();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        attached = false;
        avatar.onDetachedFromWindow();
        AndroidUtilities.cancelRunOnUIThread(checker);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), dp(SharedConfig.useThreeLinesLayout ? 76 : 70) + 1);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getAction()) {
            case MotionEvent.ACTION_DOWN:
                touching = true;
                downX = e.getX();
                downY = e.getY();
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (touching && (Math.abs(e.getX() - downX) > dp(12) || Math.abs(e.getY() - downY) > dp(12))) {
                    touching = false;
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                boolean tap = touching;
                touching = false;
                invalidate();
                if (tap) {
                    performClick();
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                touching = false;
                invalidate();
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }

    @Override
    public boolean performClick() {
        openAd();
        return super.performClick();
    }

    private static String normalizeLink(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return null;
        }
        if (s.startsWith("@")) {
            return "https://t.me/" + s.substring(1);
        }
        String lower = s.toLowerCase();
        if (lower.startsWith("tg:") || lower.startsWith("http://") || lower.startsWith("https://")) {
            return s;
        }
        if (lower.startsWith("t.me/") || lower.startsWith("telegram.me/") || lower.startsWith("telegram.dog/")) {
            return "https://" + s;
        }
        if (s.matches("[A-Za-z][A-Za-z0-9_]{3,31}")) {
            return "https://t.me/" + s;
        }
        if (s.contains(".")) {
            return "https://" + s;
        }
        return s;
    }

    private void openAd() {
        if (ad == null) {
            return;
        }
        GramAdsController.getInstance(UserConfig.selectedAccount).trackClick(ad);
        String link = normalizeLink(ad.link);
        if (link == null) {
            return;
        }
        try {
            Uri uri = Uri.parse(link);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase();
            boolean internal = "tg".equals(uri.getScheme()) || host.equals("t.me") || host.equals("telegram.me")
                    || host.equals("telegram.dog") || host.endsWith(".t.me");
            Context ctx = getContext();
            if (internal) {
                // channels, groups, bots and invite links open inside the app
                Intent intent = new Intent(Intent.ACTION_VIEW, uri);
                intent.setClass(ctx, LaunchActivity.class);
                if (!(ctx instanceof Activity)) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                }
                ctx.startActivity(intent);
            } else {
                Browser.openUrl(ctx, link);
            }
        } catch (Exception e) {
            FileLog.e(e);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (ad == null) {
            return;
        }
        final int w = getWidth();
        final int cellH = getHeight() - 1;
        final boolean rtl = LocaleController.isRTL;
        final int titleColor = ad.titleColor != 0 ? ad.titleColor : Theme.getColor(Theme.key_chats_name);
        final int descColor = ad.descColor != 0 ? ad.descColor : Theme.getColor(Theme.key_chats_message);

        if (ad.bgColor != 0) {
            fill.setColor(ad.bgColor);
            canvas.drawRect(0, 0, w, cellH, fill);
        }
        if (touching) {
            fill.setColor((titleColor & 0x00FFFFFF) | 0x14000000);
            canvas.drawRect(0, 0, w, cellH, fill);
        }

        // avatar: same size and margin as a normal chat row
        final float size = dp(52);
        final float avL = rtl ? w - dp(11) - size : dp(11);
        final float avT = (cellH - size) / 2f;
        final float cx = avL + size / 2f, cy = avT + size / 2f;
        fill.setColor(0xFF3B82F6);
        canvas.drawCircle(cx, cy, size / 2f, fill);
        if (ad.title.length() > 0) {
            text.setTypeface(bold());
            text.setTextSize(dp(21));
            text.setColor(0xFFFFFFFF);
            text.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(ad.title.substring(0, ad.title.offsetByCodePoints(0, 1)), cx, cy - (text.descent() + text.ascent()) / 2f, text);
        }
        avatar.setImageCoords(avL, avT, size, size);
        avatar.draw(canvas);

        // text area
        final float textStart = rtl ? avL - dp(9.5f) : avL + size + dp(9.5f);
        final float farEdge = rtl ? dp(16) : w - dp(16);
        final float textWidth = Math.abs(textStart - farEdge);
        final float rowCy = cellH / 2f;

        text.setTextAlign(rtl ? Paint.Align.RIGHT : Paint.Align.LEFT);
        text.setTypeface(bold());
        text.setTextSize(dp(17));
        text.setColor(titleColor);
        CharSequence t = TextUtils.ellipsize(ad.title, new android.text.TextPaint(text), textWidth, TextUtils.TruncateAt.END);
        canvas.drawText(t.toString(), textStart, rowCy - dp(4.8f), text);

        // badge (far side, same place as the unread counter)
        float badgeW = 0;
        final float descBase = rowCy + dp(19.5f);
        if (!TextUtils.isEmpty(ad.badgeText)) {
            text.setTypeface(bold());
            text.setTextSize(dp(12));
            badgeW = text.measureText(ad.badgeText) + dp(20);
            float bl = rtl ? farEdge : farEdge - badgeW;
            float bt = rowCy + dp(2.5f);
            rect.set(bl, bt, bl + badgeW, bt + dp(21));
            fill.setColor(ad.badgeColor);
            canvas.drawRoundRect(rect, dp(10.5f), dp(10.5f), fill);
            text.setColor(ad.badgeTextColor);
            text.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(ad.badgeText, rect.centerX(), rect.centerY() - (text.descent() + text.ascent()) / 2f, text);
        }

        // description
        text.setTypeface(reg());
        text.setTextSize(dp(16));
        text.setColor(descColor);
        text.setTextAlign(rtl ? Paint.Align.RIGHT : Paint.Align.LEFT);
        float descWidth = textWidth - (badgeW > 0 ? badgeW + dp(8) : 0);
        CharSequence d = TextUtils.ellipsize(ad.description, new android.text.TextPaint(text), Math.max(descWidth, dp(40)), TextUtils.TruncateAt.END);
        canvas.drawText(d.toString(), textStart, descBase, text);
    }
}
