package org.telegram.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;
import org.telegram.messenger.AccountInstance;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MyketBillingController;
import org.telegram.messenger.R;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.HeaderCell;
import org.telegram.ui.Cells.TextInfoPrivacyCell;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;

import java.util.regex.Pattern;

/**
 * Gitbin: buy a pinned ad for a channel. The channel is resolved from its username (avatar + title
 * are shown in a live preview of the pinned message), the user picks a duration and pays through Myket.
 * After a successful payment the server stores the order (see MyketBillingController.buyAd).
 */
public class GitbinAdsActivity extends BaseFragment {

    private static final int MAX_NAME = 64;
    private static final int MAX_DESC = 120;
    private static final Pattern USERNAME = Pattern.compile("^[A-Za-z][A-Za-z0-9_]{3,31}$");

    private final boolean fa = isFaLocale();

    private EditTextBoldCursor usernameField;
    private EditTextBoldCursor nameField;
    private EditTextBoldCursor descField;
    private TextView statusView;
    private TextView descCounter;
    private TextView payButton;

    private AvatarDrawable previewAvatarDrawable;
    private BackupImageView previewAvatar;
    private TextView previewTitle;
    private TextView previewSubtitle;
    private TextView previewPinText;

    private PlanRow[] planRows;
    private int selectedPlan = 0;

    private TLRPC.Chat resolvedChat;
    private String resolvedUsername;
    private String lastQuery;
    private int resolveReqId;
    private Runnable resolveRunnable;
    private boolean nameEditedByUser;
    private boolean settingNameProgrammatically;
    private boolean paying;

    // ------------------------------------------------------------------ helpers

    private static boolean isFaLocale() {
        try {
            LocaleController.LocaleInfo info = LocaleController.getInstance().getCurrentLocaleInfo();
            if (info != null && info.shortName != null) {
                return info.shortName.toLowerCase().startsWith("fa");
            }
            return "fa".equals(LocaleController.getInstance().getCurrentLocale().getLanguage());
        } catch (Exception e) {
            return false;
        }
    }

    private static int dp(float v) {
        return AndroidUtilities.dp(v);
    }

    /** Frame params that hug the start (or end) edge, mirrored automatically for RTL languages. */
    private static FrameLayout.LayoutParams fp(int w, int h, boolean atEnd, boolean center, float anchoredMargin, float top, float oppositeMargin, float bottom) {
        final boolean right = atEnd ? !LocaleController.isRTL : LocaleController.isRTL;
        final int g = (right ? Gravity.RIGHT : Gravity.LEFT) | (center ? Gravity.CENTER_VERTICAL : Gravity.TOP);
        final float l = right ? oppositeMargin : anchoredMargin;
        final float r = right ? anchoredMargin : oppositeMargin;
        return LayoutHelper.createFrame(w, h, g, l, top, r, bottom);
    }

    private int textGravity() {
        return LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT;
    }

    private String t(String faText, String enText) {
        return fa ? faText : enText;
    }

    private TextView makeText(Context context, int sp, int colorKey, boolean bold) {
        TextView tv = new TextView(context);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, sp);
        tv.setTextColor(Theme.getColor(colorKey));
        tv.setGravity(textGravity());
        if (bold) {
            tv.setTypeface(AndroidUtilities.bold());
        }
        return tv;
    }

    private EditTextBoldCursor makeField(Context context, String hint, int maxLen, boolean multiline) {
        EditTextBoldCursor field = new EditTextBoldCursor(context);
        field.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17);
        field.setHintTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteHintText));
        field.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        field.setBackgroundDrawable(null);
        field.setLineColors(getThemedColor(Theme.key_windowBackgroundWhiteInputField), getThemedColor(Theme.key_windowBackgroundWhiteInputFieldActivated), getThemedColor(Theme.key_text_RedRegular));
        field.setMaxLines(multiline ? 4 : 1);
        field.setPadding(0, 0, 0, dp(6));
        field.setGravity(textGravity());
        field.setMinHeight(dp(36));
        field.setHint(hint);
        field.setCursorColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        field.setCursorSize(dp(20));
        field.setCursorWidth(1.5f);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(maxLen)});
        if (multiline) {
            field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            field.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        } else {
            field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            field.setSingleLine(true);
            field.setImeOptions(EditorInfo.IME_ACTION_NEXT | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        }
        return field;
    }

    private LinearLayout makeBox(Context context) {
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Theme.createRoundRectDrawable(dp(12), Theme.getColor(Theme.key_windowBackgroundWhite)));
        return box;
    }

    // ------------------------------------------------------------------ UI

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setTitle(t("تبلیغات", "Ads"));
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });

        final int accent = Theme.getColor(Theme.key_featuredStickers_addButton);

        FrameLayout root = new FrameLayout(context);
        root.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));
        fragmentView = root;

        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        root.addView(scroll, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.TOP, 0, 0, 0, 72));

        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));

        // ---- live preview of the pinned ad
        FrameLayout card = new FrameLayout(context);
        card.setMinimumHeight(dp(156));
        card.setBackground(Theme.createRoundRectDrawable(dp(12), Theme.getColor(Theme.key_windowBackgroundWhite)));
        content.addView(card, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 16, 16, 16, 0));

        TextView cardLabel = makeText(context, 13, Theme.key_windowBackgroundWhiteGrayText8, true);
        cardLabel.setText(t("پیش‌نمایش سنجاق", "Pin preview"));
        card.addView(cardLabel, fp(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, false, false, 16, 12, 16, 0));

        previewAvatarDrawable = new AvatarDrawable();
        previewAvatar = new BackupImageView(context);
        previewAvatar.setRoundRadius(dp(22));
        card.addView(previewAvatar, fp(44, 44, false, false, 16, 36, 0, 0));

        previewTitle = makeText(context, 16, Theme.key_windowBackgroundWhiteBlackText, true);
        previewTitle.setSingleLine(true);
        previewTitle.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(previewTitle, fp(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, false, false, 70, 38, 16, 0));

        previewSubtitle = makeText(context, 13, Theme.key_windowBackgroundWhiteGrayText8, false);
        previewSubtitle.setSingleLine(true);
        previewSubtitle.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(previewSubtitle, fp(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, false, false, 70, 60, 16, 0));

        View divider = new View(context);
        divider.setBackgroundColor(Theme.getColor(Theme.key_divider));
        card.addView(divider, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 1, Gravity.TOP, 0, 90, 0, 0));

        View bar = new View(context);
        bar.setBackground(Theme.createRoundRectDrawable(dp(1), accent));
        card.addView(bar, fp(2, 38, false, false, 16, 102, 0, 0));

        TextView pinTitle = makeText(context, 13, Theme.key_featuredStickers_addButton, true);
        pinTitle.setText(t("پیام سنجاق‌شده", "Pinned message"));
        card.addView(pinTitle, fp(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, false, false, 28, 100, 16, 0));

        previewPinText = makeText(context, 14, Theme.key_windowBackgroundWhiteBlackText, false);
        previewPinText.setSingleLine(true);
        previewPinText.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(previewPinText, fp(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, false, false, 28, 120, 76, 0));

        TextView badge = makeText(context, 11, Theme.key_windowBackgroundWhiteGrayText8, true);
        badge.setText(t("تبلیغ", "Ad"));
        badge.setGravity(Gravity.CENTER);
        badge.setPadding(dp(8), dp(2), dp(8), dp(2));
        badge.setBackground(Theme.createRoundRectDrawable(dp(6), Theme.getColor(Theme.key_windowBackgroundGray)));
        card.addView(badge, fp(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, true, false, 16, 112, 0, 0));

        // ---- ad details
        LinearLayout details = makeBox(context);
        content.addView(details, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 16, 12, 16, 0));

        HeaderCell detailsHeader = new HeaderCell(context);
        detailsHeader.setText(t("اطلاعات تبلیغ", "Ad details"));
        details.addView(detailsHeader, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        usernameField = makeField(context, t("یوزرنیم کانال (بدون @)", "Channel username (without @)"), 33, false);
        usernameField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_URI);
        usernameField.addTextChangedListener(new SimpleWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
                onUsernameChanged(s.toString());
            }
        });
        details.addView(usernameField, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 24, 4, 24, 0));

        statusView = makeText(context, 13, Theme.key_windowBackgroundWhiteGrayText8, false);
        statusView.setVisibility(View.GONE);
        details.addView(statusView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 24, 6, 24, 0));

        nameField = makeField(context, t("اسم کانال", "Channel name"), MAX_NAME, false);
        nameField.addTextChangedListener(new SimpleWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
                if (!settingNameProgrammatically) {
                    nameEditedByUser = s.length() > 0;
                }
                updatePreview();
            }
        });
        details.addView(nameField, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 24, 14, 24, 0));

        FrameLayout descContainer = new FrameLayout(context);
        descField = makeField(context, t("توضیحات تبلیغ", "Ad description"), MAX_DESC, true);
        descField.addTextChangedListener(new SimpleWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
                descCounter.setText(String.valueOf(MAX_DESC - s.length()));
                updatePreview();
            }
        });
        descContainer.addView(descField, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP, 0, 0, 0, 0));
        descCounter = makeText(context, 13, Theme.key_windowBackgroundWhiteGrayText4, false);
        descCounter.setText(String.valueOf(MAX_DESC));
        descContainer.addView(descCounter, fp(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, true, false, 0, 42, 0, 0));
        details.addView(descContainer, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 24, 14, 24, 18));

        // ---- plans
        LinearLayout plansBox = makeBox(context);
        content.addView(plansBox, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 16, 12, 16, 0));

        HeaderCell plansHeader = new HeaderCell(context);
        plansHeader.setText(t("مدت سنجاق", "Pin duration"));
        plansBox.addView(plansHeader, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        final MyketBillingController.AdPlan[] plans = MyketBillingController.AD_PLANS;
        planRows = new PlanRow[plans.length];
        for (int i = 0; i < plans.length; ++i) {
            final int index = i;
            planRows[i] = new PlanRow(context, plans[i]);
            planRows[i].setOnClickListener(v -> selectPlan(index));
            plansBox.addView(planRows[i], LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 60));
        }
        plansBox.addView(new View(context), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 8));

        TextInfoPrivacyCell info = new TextInfoPrivacyCell(context);
        info.setText(t("بعد از پرداخت، تبلیغ شما ثبت می‌شود و پس از بررسی برای مدت انتخاب‌شده در کانال شما سنجاق خواهد شد.",
                "After payment your ad is registered and will be pinned for the selected duration after review."));
        content.addView(info, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 6, 0, 8));

        // ---- pay bar
        FrameLayout payBar = new FrameLayout(context);
        payBar.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        root.addView(payBar, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 72, Gravity.BOTTOM));

        payButton = new TextView(context);
        payButton.setGravity(Gravity.CENTER);
        payButton.setTypeface(AndroidUtilities.bold());
        payButton.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        payButton.setTextColor(Theme.getColor(Theme.key_featuredStickers_buttonText));
        payButton.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(10), accent, Theme.getColor(Theme.key_featuredStickers_addButtonPressed)));
        payButton.setOnClickListener(v -> startPayment());
        payBar.addView(payButton, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 48, Gravity.CENTER, 16, 12, 16, 12));

        selectPlan(0);
        updatePreview();
        return fragmentView;
    }

    private void selectPlan(int index) {
        selectedPlan = index;
        for (int i = 0; i < planRows.length; ++i) {
            planRows[i].setChecked(i == index);
        }
        final MyketBillingController.AdPlan plan = MyketBillingController.AD_PLANS[index];
        payButton.setText(t("پرداخت و ثبت تبلیغ · ", "Pay & place ad · ") + plan.priceText());
    }

    private void updatePreview() {
        if (previewTitle == null) {
            return;
        }
        String name = nameField != null ? nameField.getText().toString().trim() : "";
        if (TextUtils.isEmpty(name) && resolvedChat != null) {
            name = resolvedChat.title;
        }
        previewTitle.setText(TextUtils.isEmpty(name) ? t("اسم کانال", "Channel name") : name);

        if (resolvedChat != null && resolvedUsername != null) {
            previewSubtitle.setText("@" + resolvedUsername);
            previewAvatarDrawable.setInfo(currentAccount, resolvedChat);
            previewAvatar.setForUserOrChat(resolvedChat, previewAvatarDrawable);
        } else {
            previewSubtitle.setText(t("یوزرنیم کانال را وارد کنید", "Enter the channel username"));
            previewAvatar.setImageDrawable(Theme.createCircleDrawable(dp(44), Theme.getColor(Theme.key_windowBackgroundGray)));
        }

        String desc = descField != null ? descField.getText().toString().replace("\n", " ").trim() : "";
        previewPinText.setText(TextUtils.isEmpty(desc) ? t("متن تبلیغ شما اینجا نمایش داده می‌شود", "Your ad text appears here") : desc);
    }

    private void setStatus(String text, int colorKey) {
        if (statusView == null) {
            return;
        }
        if (TextUtils.isEmpty(text)) {
            statusView.setVisibility(View.GONE);
            return;
        }
        statusView.setVisibility(View.VISIBLE);
        statusView.setText(text);
        statusView.setTextColor(Theme.getColor(colorKey));
    }

    // ------------------------------------------------------------------ channel lookup

    private void onUsernameChanged(String raw) {
        String u = raw == null ? "" : raw.trim();
        final int slash = u.lastIndexOf('/');
        if (slash >= 0) {
            u = u.substring(slash + 1);
        }
        if (u.startsWith("@")) {
            u = u.substring(1);
        }
        if (resolveRunnable != null) {
            AndroidUtilities.cancelRunOnUIThread(resolveRunnable);
            resolveRunnable = null;
        }
        if (resolveReqId != 0) {
            ConnectionsManager.getInstance(currentAccount).cancelRequest(resolveReqId, true);
            resolveReqId = 0;
        }
        resolvedChat = null;
        resolvedUsername = null;
        lastQuery = u;
        updatePreview();

        if (u.isEmpty()) {
            setStatus(null, 0);
            return;
        }
        if (!USERNAME.matcher(u).matches()) {
            setStatus(t("یوزرنیم معتبر نیست", "Invalid username"), Theme.key_text_RedRegular);
            return;
        }
        setStatus(t("در حال جستجوی کانال...", "Looking for the channel..."), Theme.key_windowBackgroundWhiteGrayText8);
        final String query = u;
        resolveRunnable = () -> resolveChannel(query);
        AndroidUtilities.runOnUIThread(resolveRunnable, 600);
    }

    private void resolveChannel(final String username) {
        final TLRPC.TL_contacts_resolveUsername req = new TLRPC.TL_contacts_resolveUsername();
        req.username = username;
        resolveReqId = ConnectionsManager.getInstance(currentAccount).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (!username.equals(lastQuery)) {
                return;
            }
            resolveReqId = 0;
            TLRPC.Chat chat = null;
            if (error == null && response instanceof TLRPC.TL_contacts_resolvedPeer) {
                final TLRPC.TL_contacts_resolvedPeer res = (TLRPC.TL_contacts_resolvedPeer) response;
                getMessagesController().putUsers(res.users, false);
                getMessagesController().putChats(res.chats, false);
                if (res.peer instanceof TLRPC.TL_peerChannel) {
                    for (int i = 0; i < res.chats.size(); ++i) {
                        TLRPC.Chat c = res.chats.get(i);
                        if (c != null && c.id == res.peer.channel_id) {
                            chat = c;
                            break;
                        }
                    }
                }
            }
            if (chat == null || !chat.broadcast) {
                setStatus(t("کانالی با این یوزرنیم پیدا نشد", "No channel found with this username"), Theme.key_text_RedRegular);
                updatePreview();
                return;
            }
            resolvedChat = chat;
            resolvedUsername = username;
            setStatus(t("کانال پیدا شد: ", "Channel found: ") + chat.title, Theme.key_windowBackgroundWhiteGreenText);
            if (!nameEditedByUser && nameField != null) {
                settingNameProgrammatically = true;
                nameField.setText(chat.title);
                nameField.setSelection(nameField.length());
                settingNameProgrammatically = false;
            }
            updatePreview();
        }), ConnectionsManager.RequestFlagFailOnServerErrors);
    }

    // ------------------------------------------------------------------ payment

    private void showMessage(String title, String message, Runnable afterOk) {
        if (getParentActivity() == null) {
            return;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(getParentActivity());
        builder.setTitle(title);
        builder.setMessage(message);
        builder.setPositiveButton(LocaleController.getString(R.string.OK), (d, w) -> {
            if (afterOk != null) {
                afterOk.run();
            }
        });
        showDialog(builder.create());
    }

    private void startPayment() {
        if (paying || getParentActivity() == null) {
            return;
        }
        if (resolvedChat == null || resolvedUsername == null) {
            showMessage(t("کانال مشخص نیست", "Channel missing"), t("ابتدا یوزرنیم یک کانال معتبر را وارد کنید.", "Enter a valid channel username first."), null);
            return;
        }
        final String name = nameField.getText().toString().trim();
        final String desc = descField.getText().toString().replace("\n", " ").trim();
        if (name.isEmpty()) {
            showMessage(t("اسم کانال", "Channel name"), t("اسم کانال را وارد کنید.", "Enter the channel name."), null);
            return;
        }
        if (desc.isEmpty()) {
            showMessage(t("توضیحات", "Description"), t("توضیحات تبلیغ را وارد کنید.", "Enter the ad description."), null);
            return;
        }
        final MyketBillingController.AdPlan plan = MyketBillingController.AD_PLANS[selectedPlan];
        final JSONObject meta = new JSONObject();
        try {
            meta.put("username", resolvedUsername);
            meta.put("channel_id", resolvedChat.id);
            meta.put("name", name);
            meta.put("description", desc);
            meta.put("hours", plan.hours);
            meta.put("created_at", System.currentTimeMillis() / 1000L);
        } catch (Exception e) {
            FileLog.e(e);
            return;
        }
        paying = true;
        payButton.setEnabled(false);
        payButton.setAlpha(0.6f);
        MyketBillingController.getInstance().buyAd(getParentActivity(), AccountInstance.getInstance(currentAccount), plan, meta, (success, error) -> {
            paying = false;
            if (payButton != null) {
                payButton.setEnabled(true);
                payButton.setAlpha(1f);
            }
            if (success) {
                showMessage(t("تبلیغ ثبت شد", "Ad registered"),
                        t("پرداخت با موفقیت انجام شد و تبلیغ شما ثبت شد. پس از بررسی در کانال شما سنجاق می‌شود.",
                                "Payment succeeded and your ad is registered. It will be pinned in your channel after review."),
                        this::finishFragment);
            } else if (error != null) {
                String text;
                if (error.startsWith("MYKET_SETUP") || error.startsWith("MYKET_LAUNCH")) {
                    text = t("اتصال به مایکت برقرار نشد. مطمئن شوید برنامه مایکت نصب و به‌روز است.", "Could not connect to Myket. Make sure the Myket app is installed and up to date.");
                } else {
                    text = t("خطا در ثبت پرداخت: ", "Payment error: ") + error;
                }
                showMessage(t("خطا", "Error"), text, null);
            }
        });
    }

    @Override
    public void onFragmentDestroy() {
        super.onFragmentDestroy();
        if (resolveRunnable != null) {
            AndroidUtilities.cancelRunOnUIThread(resolveRunnable);
            resolveRunnable = null;
        }
        if (resolveReqId != 0) {
            ConnectionsManager.getInstance(currentAccount).cancelRequest(resolveReqId, true);
            resolveReqId = 0;
        }
    }

    // ------------------------------------------------------------------ small views

    private abstract static class SimpleWatcher implements TextWatcher {
        @Override
        public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

        @Override
        public void onTextChanged(CharSequence s, int start, int before, int count) {}
    }

    private static class RadioDot extends View {
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean checked;

        RadioDot(Context context) {
            super(context);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(dp(2));
            fill.setStyle(Paint.Style.FILL);
        }

        void setChecked(boolean checked) {
            this.checked = checked;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            final float cx = getWidth() / 2f;
            final float cy = getHeight() / 2f;
            final int accent = Theme.getColor(Theme.key_featuredStickers_addButton);
            ring.setColor(checked ? accent : Theme.getColor(Theme.key_windowBackgroundWhiteGrayText4));
            canvas.drawCircle(cx, cy, dp(10) - dp(1), ring);
            if (checked) {
                fill.setColor(accent);
                canvas.drawCircle(cx, cy, dp(5), fill);
            }
        }
    }

    private class PlanRow extends FrameLayout {
        private final RadioDot dot;

        PlanRow(Context context, MyketBillingController.AdPlan plan) {
            super(context);
            setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector), 2));

            dot = new RadioDot(context);
            addView(dot, fp(22, 22, false, true, 20, 0, 0, 0));

            TextView title = makeText(context, 16, Theme.key_windowBackgroundWhiteBlackText, true);
            title.setSingleLine(true);
            title.setText(t("سنجاق ", "Pinned for ") + plan.title());
            addView(title, fp(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, false, true, 56, 0, 0, 0));

            TextView price = makeText(context, 15, Theme.key_windowBackgroundWhiteGrayText8, false);
            price.setSingleLine(true);
            price.setText(plan.priceText());
            addView(price, fp(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, true, true, 20, 0, 0, 0));
        }

        void setChecked(boolean checked) {
            dot.setChecked(checked);
        }
    }
}
