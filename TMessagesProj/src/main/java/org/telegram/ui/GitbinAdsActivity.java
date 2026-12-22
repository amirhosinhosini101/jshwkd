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
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MyketBillingController;
import org.telegram.messenger.R;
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

import java.util.ArrayList;

/** Gitbin: buy a pinned ad. First pick one of your channels, then fill in the ad and pay through Myket. */
public class GitbinAdsActivity extends BaseFragment implements NotificationCenter.NotificationCenterDelegate {

    private static final int MAX_NAME = 64;
    private static final int MAX_DESC = 120;
    private final boolean fa = isFaLocale();

    private EditTextBoldCursor nameField;
    private EditTextBoldCursor descField;
    private TextView descCounter;
    private TextView payButton;

    private AvatarDrawable previewAvatarDrawable;
    private BackupImageView previewAvatar;
    private TextView previewTitle;
    private TextView previewSubtitle;

    private PlanRow[] planRows;
    private int selectedPlan = 0;

    private final TLRPC.Chat selectedChat; // null = channel list screen
    private LinearLayout channelList;

    private boolean paying;

    public GitbinAdsActivity() {
        this(null);
    }

    private GitbinAdsActivity(TLRPC.Chat chat) {
        selectedChat = chat;
    }

    @Override
    public boolean onFragmentCreate() {
        getNotificationCenter().addObserver(this, NotificationCenter.dialogsNeedReload);
        return super.onFragmentCreate();
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.dialogsNeedReload) {
            fillChannels();
        }
    }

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
        actionBar.setTitle(t("خرید تبلیغات", "Buy Ads"));
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });

        if (selectedChat == null) {
            return createChannelList(context);
        }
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
        card.setMinimumHeight(dp(92));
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

        // ---- ad details
        LinearLayout details = makeBox(context);
        content.addView(details, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 16, 12, 16, 0));

        HeaderCell detailsHeader = new HeaderCell(context);
        detailsHeader.setText(t("اطلاعات تبلیغ", "Ad details"));
        details.addView(detailsHeader, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        nameField = makeField(context, t("اسم کانال", "Channel name"), MAX_NAME, false);
        nameField.addTextChangedListener(new SimpleWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
                updatePreview();
            }
        });
        details.addView(nameField, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 24, 4, 24, 0));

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
        info.setText(t("بعد از پرداخت، تبلیغ شما ثبت می‌شود و پس از بررسی برای مدت انتخاب‌شده سنجاق خواهد شد.",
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
        final String name = nameField != null ? nameField.getText().toString().trim() : "";
        final String desc = descField != null ? descField.getText().toString().replace("\n", " ").trim() : "";
        previewTitle.setText(TextUtils.isEmpty(name) ? t("اسم کانال", "Channel name") : name);
        previewSubtitle.setText(TextUtils.isEmpty(desc) ? t("توضیحات", "Description") : desc);
        previewAvatarDrawable.setInfo(currentAccount, selectedChat);
        previewAvatar.setForUserOrChat(selectedChat, previewAvatarDrawable);
    }

    // ------------------------------------------------------------------ channel list

    private View createChannelList(Context context) {
        FrameLayout root = new FrameLayout(context);
        root.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));
        fragmentView = root;

        ScrollView scroll = new ScrollView(context);
        root.addView(scroll, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        channelList = makeBox(context);
        FrameLayout holder = new FrameLayout(context);
        holder.addView(channelList, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP, 16, 16, 16, 16));
        scroll.addView(holder);

        fillChannels();
        return fragmentView;
    }

    private void fillChannels() {
        if (channelList == null) {
            return;
        }
        final Context context = channelList.getContext();
        channelList.removeAllViews();

        HeaderCell header = new HeaderCell(context);
        header.setText(t("کانال خود را انتخاب کنید", "Choose your channel"));
        channelList.addView(header, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        final ArrayList<TLRPC.Dialog> dialogs = getMessagesController().getAllDialogs();
        int count = 0;
        for (int i = 0; i < dialogs.size(); ++i) {
            final long id = dialogs.get(i).id;
            if (id >= 0) {
                continue;
            }
            final TLRPC.Chat chat = getMessagesController().getChat(-id);
            if (chat == null || chat.left || !ChatObject.isChannelAndNotMegaGroup(chat) || !(chat.creator || chat.admin_rights != null)) {
                continue;
            }
            count++;

            FrameLayout row = new FrameLayout(context);
            row.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector), 2));

            AvatarDrawable drawable = new AvatarDrawable();
            drawable.setInfo(currentAccount, chat);
            BackupImageView avatar = new BackupImageView(context);
            avatar.setRoundRadius(dp(22));
            avatar.setForUserOrChat(chat, drawable);
            row.addView(avatar, fp(44, 44, false, true, 16, 0, 0, 0));

            TextView title = makeText(context, 16, Theme.key_windowBackgroundWhiteBlackText, true);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setText(chat.title);
            row.addView(title, fp(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, false, true, 72, 0, 16, 0));

            row.setOnClickListener(v -> presentFragment(new GitbinAdsActivity(chat)));
            channelList.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 60));
        }

        if (count == 0) {
            TextView empty = makeText(context, 15, Theme.key_windowBackgroundWhiteGrayText8, false);
            empty.setText(t("کانالی که مدیر آن باشید پیدا نشد.", "You don't manage any channels."));
            channelList.addView(empty, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 22, 8, 22, 16));
        }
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
            final String username = ChatObject.getPublicUsername(selectedChat);
            meta.put("username", username == null ? "" : username);
            meta.put("channel_id", selectedChat.id);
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
                        t("پرداخت با موفقیت انجام شد و تبلیغ شما ثبت شد. پس از بررسی سنجاق می‌شود.",
                                "Payment succeeded and your ad is registered. It will be pinned after review."),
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
        getNotificationCenter().removeObserver(this, NotificationCenter.dialogsNeedReload);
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
