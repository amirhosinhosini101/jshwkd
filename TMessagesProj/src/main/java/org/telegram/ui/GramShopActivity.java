package org.telegram.ui;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.InputSerializedData;
import org.telegram.tgnet.OutputSerializedData;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Stars.StarsController;
import org.telegram.ui.Stars.StarsIntroActivity;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;
import java.util.Random;

/**
 * GitBin Shop: a Fragment-style marketplace (anonymous +888 numbers and
 * collectible usernames) where everything is paid with Stars.
 *
 * Transport: bots.sendCustomRequest (DataJSON in / DataJSON out), handled by the
 * server as "gramshop.catalog" and "gramshop.buy".
 */
public class GramShopActivity extends BaseFragment {

    // ------------------------------------------------------------------ model

    private static final class Item {
        long id;
        String value = "";
        int tier;
        long price;
    }

    private static final int KIND_NUMBER = 0;
    private static final int KIND_USERNAME = 1;

    private static final int ST_LOADING = 0;
    private static final int ST_READY = 1;
    private static final int ST_EMPTY = 2;
    private static final int ST_ERROR = 3;

    private static final int PAGE_SIZE = 24;
    private static final String[] SORTS = {"new", "price_asc", "price_desc"};

    private boolean fa;
    private boolean rtl;
    private int kind = KIND_NUMBER;
    private int tier = 0;
    private int sort = 0;
    private String query = "";
    private int state = ST_LOADING;
    private boolean hasMore;
    private boolean loadingMore;
    private int token;
    private int activeReq;
    private long balance = -1;
    private final int[] counts = new int[6];
    private final ArrayList<Item> items = new ArrayList<>();
    private boolean ignoreText;

    private float shimmerPhase;
    private ValueAnimator shimmerAnim;

    private int headerH, collapsedH, panelH, overlapH, topH, shiftMax;

    private FrameLayout topContainer;
    private LinearLayout bigBlock;
    private TextView smallTitle;
    private BalanceChip balanceChip;
    private Tabs tabs;
    private EditText searchEdit;
    private View clearBtn;
    private LinearLayout chipsRow;
    private TextView sortChip;
    private RecyclerView listView;
    private LinearLayoutManager layoutManager;
    private Adapter adapter;
    private Confetti confetti;

    private final Runnable searchRunnable = () -> {
        String q = searchEdit == null ? "" : searchEdit.getText().toString().trim();
        if (!q.equals(query)) {
            query = q;
            reload();
        }
    };

    // ------------------------------------------------------------- transport

    /** bots.sendCustomRequest#aa2769ed custom_method:string params:DataJSON = DataJSON */
    public static class CustomRequest extends TLObject {
        public static final int constructor = 0xaa2769ed;
        public String custom_method;
        public TLRPC.TL_dataJSON params;

        public TLObject deserializeResponse(InputSerializedData stream, int constructor, boolean exception) {
            return TLRPC.TL_dataJSON.TLdeserialize(stream, constructor, exception);
        }

        public void serializeToStream(OutputSerializedData stream) {
            stream.writeInt32(constructor);
            stream.writeString(custom_method);
            params.serializeToStream(stream);
        }
    }

    private interface RpcDone {
        void done(JSONObject json, String error);
    }

    private int rpc(String method, JSONObject params, RpcDone cb) {
        CustomRequest req = new CustomRequest();
        req.custom_method = method;
        req.params = new TLRPC.TL_dataJSON();
        req.params.data = params.toString();
        return ConnectionsManager.getInstance(currentAccount).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (error != null) {
                cb.done(null, error.text == null ? "ERROR" : error.text);
                return;
            }
            JSONObject json;
            try {
                json = new JSONObject(((TLRPC.TL_dataJSON) response).data);
            } catch (Exception e) {
                cb.done(null, "BAD_RESPONSE");
                return;
            }
            cb.done(json, null);
        }));
    }

    // ------------------------------------------------------------- lifecycle

    @Override
    public boolean onFragmentCreate() {
        fa = isFa();
        rtl = LocaleController.isRTL;
        Arrays.fill(counts, -1);
        try {
            balance = StarsController.getInstance(currentAccount).getBalance(() -> AndroidUtilities.runOnUIThread(this::syncBalanceFromController)).amount;
        } catch (Exception ignore) {
        }
        return super.onFragmentCreate();
    }

    @Override
    public void onFragmentDestroy() {
        super.onFragmentDestroy();
        token++;
        if (activeReq != 0) {
            ConnectionsManager.getInstance(currentAccount).cancelRequest(activeReq, true);
            activeReq = 0;
        }
        AndroidUtilities.cancelRunOnUIThread(searchRunnable);
        if (shimmerAnim != null) {
            shimmerAnim.cancel();
        }
    }

    public boolean isLightStatusBar() {
        return false;
    }

    private boolean isFa() {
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

    private void syncBalanceFromController() {
        try {
            balance = StarsController.getInstance(currentAccount).getBalance().amount;
        } catch (Exception ignore) {
        }
        if (balanceChip != null) {
            balanceChip.refresh();
        }
    }

    // ------------------------------------------------------------ strings/utils

    private String t(String faText, String enText) {
        return fa ? faText : enText;
    }

    private String num(String s) {
        if (!fa) {
            return s;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') {
                sb.append((char) ('\u06F0' + (c - '0')));
            } else if (c == ',') {
                sb.append('\u066C');
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private String fmt(long v) {
        return num(String.format(Locale.US, "%,d", v));
    }

    private static String digitsOnly(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private String displayValue(int k, String v) {
        if (k == KIND_USERNAME) {
            return v.startsWith("@") ? v : "@" + v;
        }
        String d = digitsOnly(v);
        if (d.length() >= 11) {
            return "+" + d.substring(0, 3) + " " + d.substring(3, 6) + " " + d.substring(6);
        }
        if (d.length() > 3) {
            return "+" + d.substring(0, 3) + " " + d.substring(3);
        }
        return "+" + d;
    }

    private boolean premium(int k, int tr) {
        return (k == KIND_NUMBER && tr == 2) || (k == KIND_USERNAME && tr == 3);
    }

    private int[] tierColors(int k, int tr) {
        if (tr == 0) {
            return new int[]{0xFF5B6CFF, 0xFF8A4DFF};
        }
        if (k == KIND_NUMBER) {
            return tr == 2 ? new int[]{0xFFFFB020, 0xFFFF6A00} : new int[]{0xFF2FD0B8, 0xFF1A8FD8};
        }
        if (tr == 3) {
            return new int[]{0xFFFFB020, 0xFFFF6A00};
        }
        if (tr == 4) {
            return new int[]{0xFFA05CFF, 0xFF6A3DF0};
        }
        return new int[]{0xFF35A9FF, 0xFF1F6BEF};
    }

    private String tierShort(int k, int tr) {
        if (tr == 0) {
            return t("همه", "All");
        }
        if (k == KIND_NUMBER) {
            return tr == 2 ? t("ویژه", "VIP") : t("استاندارد", "Standard");
        }
        return num(String.valueOf(tr)) + t(" حرفی", " chars");
    }

    private String tierLong(int k, int tr) {
        if (k == KIND_NUMBER) {
            return tr == 2 ? t("ویژه", "VIP") : t("استاندارد", "Standard");
        }
        if (tr == 3) {
            return t("۳ حرفی · افسانه‌ای", "3 chars · Legendary");
        }
        if (tr == 4) {
            return t("۴ حرفی · حماسی", "4 chars · Epic");
        }
        return t("۵ حرفی · کمیاب", "5 chars · Rare");
    }

    private String sortLabel() {
        switch (sort) {
            case 1:
                return t("ارزان‌ترین", "Cheapest");
            case 2:
                return t("گران‌ترین", "Priciest");
            default:
                return t("جدیدترین", "Newest");
        }
    }

    private static void starPath(Path p, float cx, float cy, float ro, float ri, float rotDeg) {
        p.reset();
        for (int i = 0; i < 10; i++) {
            double a = Math.toRadians(rotDeg + i * 36);
            float r = (i % 2 == 0) ? ro : ri;
            float x = cx + (float) Math.cos(a) * r;
            float y = cy + (float) Math.sin(a) * r;
            if (i == 0) {
                p.moveTo(x, y);
            } else {
                p.lineTo(x, y);
            }
        }
        p.close();
    }

    private static void sparklePath(Path p, float cx, float cy, float r) {
        p.reset();
        p.moveTo(cx, cy - r);
        p.quadTo(cx, cy, cx + r, cy);
        p.quadTo(cx, cy, cx, cy + r);
        p.quadTo(cx, cy, cx - r, cy);
        p.quadTo(cx, cy, cx, cy - r);
        p.close();
    }

    private static Paint goldStarPaint(float cx, float cy, float r) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(cx - r, cy - r, cx + r, cy + r, 0xFFFFE27A, 0xFFFFA000, Shader.TileMode.CLAMP));
        return p;
    }

    // ------------------------------------------------------------------- view

    @Override
    public View createView(Context context) {
        hasOwnBackground = true;
        actionBar.setAddToContainer(false);

        final int sb = AndroidUtilities.statusBarHeight;
        headerH = sb + dp(176);
        collapsedH = sb + dp(62);
        panelH = dp(174);
        overlapH = dp(22);
        topH = headerH - overlapH + panelH;
        shiftMax = headerH - collapsedH;

        FrameLayout root = new FrameLayout(context);
        root.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));
        fragmentView = root;

        // list (below everything)
        listView = new RecyclerView(context);
        listView.setClipToPadding(false);
        listView.setPadding(0, topH, 0, AndroidUtilities.navigationBarHeight + dp(24));
        listView.setLayoutManager(layoutManager = new LinearLayoutManager(context));
        listView.setAdapter(adapter = new Adapter());
        listView.setItemAnimator(null);
        listView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(RecyclerView rv, int dx, int dy) {
                updateHeader();
            }

            @Override
            public void onScrollStateChanged(RecyclerView rv, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING && searchEdit != null) {
                    AndroidUtilities.hideKeyboard(searchEdit);
                }
            }
        });
        root.addView(listView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // collapsing top area
        topContainer = new FrameLayout(context);
        root.addView(topContainer, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, topH, Gravity.TOP));

        topContainer.addView(new HeaderBg(context), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, headerH, Gravity.TOP));

        bigBlock = new LinearLayout(context);
        bigBlock.setOrientation(LinearLayout.VERTICAL);
        bigBlock.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout.LayoutParams bigLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP);
        bigLp.topMargin = sb + dp(54);
        topContainer.addView(bigBlock, bigLp);

        TextView title = new TextView(context);
        title.setText(t("گیت بین فروشگاه", "GitBin Shop"));
        title.setTextColor(Color.WHITE);
        title.setTextSize(26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        title.setShadowLayer(dp(6), 0, dp(2), 0x55000000);
        bigBlock.addView(title, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView sub = new TextView(context);
        sub.setText(t("شماره‌های ناشناس و نام‌های کاربری کلکسیونی با استارز", "Anonymous numbers & collectible usernames, paid with Stars"));
        sub.setTextColor(0xCCFFFFFF);
        sub.setTextSize(12.5f);
        sub.setSingleLine(true);
        sub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(2);
        subLp.leftMargin = subLp.rightMargin = dp(16);
        bigBlock.addView(sub, subLp);

        balanceChip = new BalanceChip(context);
        balanceChip.setOnClickListener(v -> presentFragment(new StarsIntroActivity()));
        LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30));
        chipLp.topMargin = dp(10);
        bigBlock.addView(balanceChip, chipLp);

        // pinned panel (tabs, search, chips)
        FrameLayout panel = new FrameLayout(context);
        GradientDrawable panelBg = new GradientDrawable();
        panelBg.setColor(Theme.getColor(Theme.key_windowBackgroundGray));
        float rr = dp(22);
        panelBg.setCornerRadii(new float[]{rr, rr, rr, rr, 0, 0, 0, 0});
        panel.setBackground(panelBg);
        FrameLayout.LayoutParams panelLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, panelH, Gravity.TOP);
        panelLp.topMargin = headerH - overlapH;
        topContainer.addView(panel, panelLp);

        tabs = new Tabs(context);
        tabs.setOnTabChanged(index -> {
            if (index == kind) {
                return;
            }
            kind = index;
            tier = 0;
            query = "";
            Arrays.fill(counts, -1);
            ignoreText = true;
            searchEdit.setText("");
            ignoreText = false;
            applyKindUi();
            reload();
        });
        FrameLayout.LayoutParams tabsLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46), Gravity.TOP);
        tabsLp.topMargin = dp(14);
        tabsLp.leftMargin = tabsLp.rightMargin = dp(14);
        panel.addView(tabs, tabsLp);

        FrameLayout searchBox = buildSearchBox(context);
        FrameLayout.LayoutParams searchLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46), Gravity.TOP);
        searchLp.topMargin = dp(70);
        searchLp.leftMargin = searchLp.rightMargin = dp(14);
        panel.addView(searchBox, searchLp);

        HorizontalScrollView chipsScroll = new HorizontalScrollView(context);
        chipsScroll.setHorizontalScrollBarEnabled(false);
        chipsScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        chipsRow = new LinearLayout(context);
        chipsRow.setOrientation(LinearLayout.HORIZONTAL);
        chipsRow.setPadding(dp(14), 0, dp(14), 0);
        chipsScroll.addView(chipsRow, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        FrameLayout.LayoutParams chipsLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(38), Gravity.TOP);
        chipsLp.topMargin = dp(126);
        panel.addView(chipsScroll, chipsLp);
        if (rtl) {
            chipsScroll.post(() -> chipsScroll.fullScroll(View.FOCUS_RIGHT));
        }

        // pinned bar (back + small title)
        ImageView back = new ImageView(context);
        back.setImageResource(R.drawable.ic_ab_back);
        back.setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN);
        back.setScaleType(ImageView.ScaleType.CENTER);
        if (rtl) {
            back.setScaleX(-1f);
        }
        back.setOnClickListener(v -> finishFragment());
        FrameLayout.LayoutParams backLp = new FrameLayout.LayoutParams(dp(52), dp(52), Gravity.TOP | (rtl ? Gravity.RIGHT : Gravity.LEFT));
        backLp.topMargin = sb;
        root.addView(back, backLp);

        smallTitle = new TextView(context);
        smallTitle.setText(t("گیت بین فروشگاه", "GitBin Shop"));
        smallTitle.setTextColor(Color.WHITE);
        smallTitle.setTextSize(17);
        smallTitle.setTypeface(Typeface.DEFAULT_BOLD);
        smallTitle.setGravity(Gravity.CENTER);
        smallTitle.setAlpha(0f);
        FrameLayout.LayoutParams stLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(52), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        stLp.topMargin = sb;
        root.addView(smallTitle, stLp);

        confetti = new Confetti(context);
        confetti.setVisibility(View.GONE);
        root.addView(confetti, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        shimmerAnim = ValueAnimator.ofFloat(0f, 1f);
        shimmerAnim.setDuration(2200);
        shimmerAnim.setRepeatCount(ValueAnimator.INFINITE);
        shimmerAnim.setInterpolator(new LinearInterpolator());
        shimmerAnim.addUpdateListener(a -> {
            shimmerPhase = (float) a.getAnimatedValue();
            for (int i = 0; i < listView.getChildCount(); i++) {
                View c = listView.getChildAt(i);
                if (c instanceof ShopCard || c instanceof Skeleton) {
                    c.invalidate();
                }
            }
        });
        shimmerAnim.start();

        applyKindUi();
        reload();
        return fragmentView;
    }

    private FrameLayout buildSearchBox(Context context) {
        FrameLayout box = new FrameLayout(context);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), 0x1F7F7F7F);
        box.setBackground(bg);

        View icon = new View(context) {
            private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            protected void onDraw(Canvas c) {
                float cx = getWidth() / 2f, cy = getHeight() / 2f;
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dp(2));
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
                c.drawCircle(cx - dp(1.5f), cy - dp(1.5f), dp(6), p);
                c.drawLine(cx + dp(2.8f), cy + dp(2.8f), cx + dp(7), cy + dp(7), p);
            }
        };
        box.addView(icon, new FrameLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER_VERTICAL | (rtl ? Gravity.RIGHT : Gravity.LEFT)));

        searchEdit = new EditText(context);
        searchEdit.setBackground(null);
        searchEdit.setSingleLine(true);
        searchEdit.setTextSize(15);
        searchEdit.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchEdit.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        searchEdit.setHintTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        searchEdit.setGravity(Gravity.CENTER_VERTICAL | (rtl ? Gravity.RIGHT : Gravity.LEFT));
        searchEdit.setPadding(dp(44), 0, dp(44), 0);
        searchEdit.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (clearBtn != null) {
                    clearBtn.setVisibility(s.length() > 0 ? View.VISIBLE : View.GONE);
                }
                if (ignoreText) {
                    return;
                }
                AndroidUtilities.cancelRunOnUIThread(searchRunnable);
                AndroidUtilities.runOnUIThread(searchRunnable, 380);
            }
        });
        searchEdit.setOnEditorActionListener((v, actionId, event) -> {
            AndroidUtilities.cancelRunOnUIThread(searchRunnable);
            searchRunnable.run();
            AndroidUtilities.hideKeyboard(searchEdit);
            return true;
        });
        box.addView(searchEdit, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        clearBtn = new View(context) {
            private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            protected void onDraw(Canvas c) {
                float cx = getWidth() / 2f, cy = getHeight() / 2f;
                p.setColor(0x33808080);
                c.drawCircle(cx, cy, dp(10), p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dp(1.8f));
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
                float d = dp(3.6f);
                c.drawLine(cx - d, cy - d, cx + d, cy + d, p);
                c.drawLine(cx + d, cy - d, cx - d, cy + d, p);
                p.setStyle(Paint.Style.FILL);
            }
        };
        clearBtn.setVisibility(View.GONE);
        clearBtn.setOnClickListener(v -> searchEdit.setText(""));
        box.addView(clearBtn, new FrameLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER_VERTICAL | (rtl ? Gravity.LEFT : Gravity.RIGHT)));
        return box;
    }

    private void applyKindUi() {
        if (kind == KIND_NUMBER) {
            searchEdit.setHint(t("جستجوی شماره ناشناس...", "Search anonymous numbers..."));
            searchEdit.setInputType(InputType.TYPE_CLASS_PHONE);
        } else {
            searchEdit.setHint(t("جستجوی نام کاربری...", "Search usernames..."));
            searchEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        }
        searchEdit.setSingleLine(true);
        buildChips();
    }

    private TextView makeChip(String label, boolean selected, int[] col) {
        TextView c = new TextView(getContext());
        c.setText(label);
        c.setTextSize(13.5f);
        c.setTypeface(Typeface.DEFAULT_BOLD);
        c.setGravity(Gravity.CENTER);
        c.setPadding(dp(16), 0, dp(16), 0);
        GradientDrawable bg;
        if (selected) {
            bg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{col[0], col[1]});
            c.setTextColor(Color.WHITE);
        } else {
            bg = new GradientDrawable();
            bg.setColor(Theme.getColor(Theme.key_windowBackgroundWhite));
            bg.setStroke(dp(1), 0x1F7F7F7F);
            c.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        }
        bg.setCornerRadius(dp(19));
        c.setBackground(bg);
        return c;
    }

    private void buildChips() {
        chipsRow.removeAllViews();
        int[] tiers = kind == KIND_NUMBER ? new int[]{0, 2, 1} : new int[]{0, 3, 4, 5};
        for (int tr : tiers) {
            String label = tierShort(kind, tr);
            if (counts[tr] >= 0) {
                label += "  " + num(String.valueOf(counts[tr]));
            }
            final int target = tr;
            TextView chip = makeChip(label, tier == tr, tierColors(kind, tr));
            chip.setOnClickListener(v -> {
                if (tier != target) {
                    tier = target;
                    buildChips();
                    reload();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
            lp.rightMargin = lp.leftMargin = dp(4);
            chipsRow.addView(chip, lp);
        }
        sortChip = makeChip("⇅  " + sortLabel(), false, new int[]{0, 0});
        sortChip.setOnClickListener(v -> {
            sort = (sort + 1) % SORTS.length;
            sortChip.setText("⇅  " + sortLabel());
            reload();
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
        slp.rightMargin = slp.leftMargin = dp(4);
        chipsRow.addView(sortChip, slp);
    }

    private void updateHeader() {
        if (topContainer == null || shiftMax <= 0) {
            return;
        }
        float off;
        View first = layoutManager.findViewByPosition(0);
        if (first != null) {
            off = listView.getPaddingTop() - first.getTop();
        } else {
            off = shiftMax;
        }
        float shift = Math.max(0f, Math.min(off, (float) shiftMax));
        topContainer.setTranslationY(-shift);
        float p = shift / shiftMax;
        bigBlock.setAlpha(Math.max(0f, 1f - p * 1.6f));
        smallTitle.setAlpha(Math.max(0f, Math.min(1f, (p - 0.6f) / 0.4f)));
    }

    // -------------------------------------------------------------- data flow

    private void cancelLoad() {
        token++;
        if (activeReq != 0) {
            ConnectionsManager.getInstance(currentAccount).cancelRequest(activeReq, true);
            activeReq = 0;
        }
        loadingMore = false;
    }

    private void reload() {
        cancelLoad();
        items.clear();
        hasMore = false;
        state = ST_LOADING;
        adapter.notifyDataSetChanged();
        listView.scrollToPosition(0);
        updateHeader();
        request(0);
    }

    private void loadMore() {
        if (loadingMore || !hasMore || state != ST_READY) {
            return;
        }
        loadingMore = true;
        request(items.size());
    }

    private void request(final int offset) {
        final int my = token;
        JSONObject p = new JSONObject();
        try {
            p.put("kind", kind == KIND_NUMBER ? "number" : "username");
            p.put("tier", tier);
            p.put("q", query);
            p.put("sort", SORTS[sort]);
            p.put("offset", offset);
            p.put("limit", PAGE_SIZE);
            p.put("lang", fa ? "fa" : "en");
        } catch (Exception ignore) {
        }
        activeReq = rpc("gramshop.catalog", p, (json, error) -> {
            if (my != token) {
                return;
            }
            activeReq = 0;
            loadingMore = false;
            if (json == null || !json.optBoolean("ok", true)) {
                if (offset == 0) {
                    state = ST_ERROR;
                    adapter.notifyDataSetChanged();
                }
                return;
            }
            JSONArray arr = json.optJSONArray("items");
            int added = 0;
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) {
                        continue;
                    }
                    Item it = new Item();
                    it.id = o.optLong("id");
                    it.value = o.optString("value", "");
                    it.tier = o.optInt("tier", 0);
                    it.price = o.optLong("price", 0);
                    items.add(it);
                    added++;
                }
            }
            int total = json.optInt("total", offset + added);
            hasMore = added > 0 && items.size() < total;
            if (json.has("balance")) {
                balance = json.optLong("balance", balance);
                balanceChip.refresh();
            }
            JSONObject co = json.optJSONObject("counts");
            if (co != null) {
                for (int i = 0; i < counts.length; i++) {
                    counts[i] = co.optInt(String.valueOf(i), counts[i]);
                }
                buildChips();
            }
            state = items.isEmpty() ? ST_EMPTY : ST_READY;
            adapter.notifyDataSetChanged();
            updateHeader();
        });
    }

    // ------------------------------------------------------------------- buy

    private String errorText(String code) {
        if ("NOT_ENOUGH_STARS".equals(code)) {
            return t("موجودی استارز شما کافی نیست", "Not enough Stars");
        }
        if ("SOLD".equals(code) || "NOT_FOUND".equals(code)) {
            return t("این مورد دیگر موجود نیست", "This item is no longer available");
        }
        if ("COOLDOWN".equals(code) || "FLOOD".equals(code)) {
            return t("کمی بعد دوباره تلاش کنید", "Please try again in a moment");
        }
        return t("خرید انجام نشد، دوباره تلاش کنید", "Purchase failed, please try again");
    }

    private void confirmBuy(final Item it) {
        if (getParentActivity() == null) {
            return;
        }
        final Context ctx = getParentActivity();
        final int[] col = tierColors(kind, it.tier);
        final boolean enough = balance < 0 || balance >= it.price;

        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(4));

        TextView value = new TextView(ctx);
        value.setText(displayValue(kind, it.value));
        value.setTextSize(26);
        value.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        value.setTextColor(col[0]);
        value.setGravity(Gravity.CENTER);
        box.addView(value, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView badge = new TextView(ctx);
        badge.setText(tierLong(kind, it.tier));
        badge.setTextSize(11.5f);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setTextColor(Color.WHITE);
        badge.setGravity(Gravity.CENTER);
        badge.setPadding(dp(12), dp(3), dp(12), dp(3));
        GradientDrawable bb = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{col[0], col[1]});
        bb.setCornerRadius(dp(12));
        badge.setBackground(bb);
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeLp.topMargin = dp(8);
        box.addView(badge, badgeLp);

        TextView price = new TextView(ctx);
        price.setText("⭐ " + fmt(it.price) + t("  استارز", "  Stars"));
        price.setTextSize(18);
        price.setTypeface(Typeface.DEFAULT_BOLD);
        price.setTextColor(0xFFEF8A00);
        price.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams priceLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        priceLp.topMargin = dp(14);
        box.addView(price, priceLp);

        TextView info = new TextView(ctx);
        String line1;
        if (!enough) {
            line1 = t("موجودی شما: ", "Your balance: ") + fmt(balance) + t(" استارز. برای خرید باید موجودی را افزایش دهید.", " Stars. Top up to buy this item.");
        } else if (kind == KIND_NUMBER) {
            line1 = t("بعد از خرید، شماره‌ی حساب شما فوراً به این شماره تغییر می‌کند.", "After purchase your account number switches to this number right away.");
        } else {
            line1 = t("بعد از خرید، نام کاربری شما فوراً به این مورد تغییر می‌کند.", "After purchase your username switches to this one right away.");
        }
        info.setText(line1 + "\n" + t("این خرید و تغییرات حساب شما در سیستم ثبت می‌شود.", "This purchase and the account change are logged."));
        info.setTextSize(13);
        info.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        info.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        infoLp.topMargin = dp(12);
        box.addView(info, infoLp);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(kind == KIND_NUMBER ? t("خرید شماره ناشناس", "Buy anonymous number") : t("خرید نام کاربری", "Buy username"));
        b.setView(box);
        if (enough) {
            b.setPositiveButton(t("خرید", "Buy"), (d, w) -> doBuy(it));
        } else {
            b.setPositiveButton(t("افزایش موجودی", "Top up"), (d, w) -> presentFragment(new StarsIntroActivity()));
        }
        b.setNegativeButton(t("انصراف", "Cancel"), null);
        AlertDialog dialog = b.create();
        dialog.show();
    }

    private void doBuy(final Item it) {
        if (getParentActivity() == null) {
            return;
        }
        final AlertDialog progress = new AlertDialog(getParentActivity(), AlertDialog.ALERT_TYPE_SPINNER);
        progress.show();
        JSONObject p = new JSONObject();
        try {
            p.put("kind", kind == KIND_NUMBER ? "number" : "username");
            p.put("id", it.id);
        } catch (Exception ignore) {
        }
        final int k = kind;
        rpc("gramshop.buy", p, (json, error) -> {
            try {
                progress.dismiss();
            } catch (Exception ignore) {
            }
            if (json == null) {
                toast(t("سرور فروشگاه در دسترس نیست", "Shop server is unavailable"));
                return;
            }
            if (!json.optBoolean("ok", false)) {
                String code = json.optString("error", "");
                toast(errorText(code));
                if ("SOLD".equals(code) || "NOT_FOUND".equals(code)) {
                    int idx = items.indexOf(it);
                    if (idx >= 0) {
                        items.remove(idx);
                        state = items.isEmpty() ? ST_EMPTY : ST_READY;
                        adapter.notifyDataSetChanged();
                    }
                }
                if (json.has("balance")) {
                    balance = json.optLong("balance", balance);
                    balanceChip.refresh();
                }
                return;
            }
            if (json.has("balance")) {
                balance = json.optLong("balance", balance);
                balanceChip.refresh();
            }
            try {
                StarsController.getInstance(currentAccount).invalidateBalance();
            } catch (Exception ignore) {
            }
            int idx = items.indexOf(it);
            if (idx >= 0) {
                items.remove(idx);
                state = items.isEmpty() ? ST_EMPTY : ST_READY;
                adapter.notifyDataSetChanged();
            }
            confetti.burst();
            toast((k == KIND_NUMBER ? t("شماره شما تغییر کرد: ", "Your number is now ") : t("نام کاربری شما تغییر کرد: ", "Your username is now "))
                    + displayValue(k, it.value));
            NotificationCenter.getInstance(currentAccount).postNotificationName(NotificationCenter.mainUserInfoChanged);
        });
    }

    private void toast(String s) {
        if (getParentActivity() != null) {
            Toast.makeText(getParentActivity(), s, Toast.LENGTH_LONG).show();
        }
    }

    // ---------------------------------------------------------------- adapter

    private static final int T_CARD = 0;
    private static final int T_SKELETON = 1;
    private static final int T_STATE = 2;
    private static final int T_FOOTER = 3;

    private static class Holder extends RecyclerView.ViewHolder {
        Holder(View v) {
            super(v);
        }
    }

    private class Adapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        @Override
        public int getItemCount() {
            if (state == ST_LOADING) {
                return 7;
            }
            if (state == ST_EMPTY || state == ST_ERROR) {
                return 1;
            }
            return items.size() + (hasMore ? 1 : 0);
        }

        @Override
        public int getItemViewType(int position) {
            if (state == ST_LOADING) {
                return T_SKELETON;
            }
            if (state == ST_EMPTY || state == ST_ERROR) {
                return T_STATE;
            }
            return position < items.size() ? T_CARD : T_FOOTER;
        }

        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            Context c = parent.getContext();
            RecyclerView.LayoutParams lp;
            View v;
            switch (viewType) {
                case T_CARD: {
                    final ShopCard card = new ShopCard(c);
                    card.setOnClickListener(x -> {
                        if (card.item != null) {
                            confirmBuy(card.item);
                        }
                    });
                    v = card;
                    lp = new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(96));
                    lp.setMargins(dp(14), dp(5), dp(14), dp(5));
                    break;
                }
                case T_SKELETON:
                    v = new Skeleton(c);
                    lp = new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(96));
                    lp.setMargins(dp(14), dp(5), dp(14), dp(5));
                    break;
                case T_STATE:
                    v = new StateView(c);
                    lp = new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300));
                    break;
                default: {
                    FrameLayout f = new FrameLayout(c);
                    ProgressBar pb = new ProgressBar(c);
                    pb.getIndeterminateDrawable().setColorFilter(0xFF8A4DFF, PorterDuff.Mode.SRC_IN);
                    f.addView(pb, new FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER));
                    v = f;
                    lp = new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
                    break;
                }
            }
            v.setLayoutParams(lp);
            return new Holder(v);
        }

        @Override
        public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
            View v = holder.itemView;
            if (v instanceof ShopCard) {
                ((ShopCard) v).set(items.get(position), kind);
            } else if (v instanceof StateView) {
                ((StateView) v).bind();
            } else if (!(v instanceof Skeleton)) {
                AndroidUtilities.runOnUIThread(GramShopActivity.this::loadMore);
            }
        }
    }

    // ------------------------------------------------------------ custom views

    private class HeaderBg extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final float[] sx = new float[26];
        private final float[] sy = new float[26];
        private final float[] ss = new float[26];
        private final float[] sp = new float[26];
        private float phase;
        private final ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);

        HeaderBg(Context c) {
            super(c);
            Random r = new Random(7);
            for (int i = 0; i < sx.length; i++) {
                sx[i] = r.nextFloat();
                sy[i] = r.nextFloat();
                ss[i] = 0.5f + r.nextFloat() * 0.8f;
                sp[i] = r.nextFloat();
            }
            anim.setDuration(14000);
            anim.setRepeatCount(ValueAnimator.INFINITE);
            anim.setInterpolator(new LinearInterpolator());
            anim.addUpdateListener(a -> {
                phase = (float) a.getAnimatedValue();
                invalidate();
            });
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            anim.start();
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            anim.cancel();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            double a = phase * Math.PI * 2;
            float x0 = (float) (w * (0.5 + 0.5 * Math.cos(a)));
            float y0 = (float) (h * (0.5 + 0.5 * Math.sin(a)));
            p.setShader(new LinearGradient(x0, 0, w - x0, h, new int[]{0xFF2B1FD0, 0xFF7B3CFF, 0xFF18B6D8}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, w, h, p);

            float rad = w * 0.62f;
            int[] glow = {0xFFFF5DA2, 0xFF2BD9FF, 0xFFFFC857};
            for (int i = 0; i < 3; i++) {
                float ang = (float) (a + i * 2.1);
                float gx = (float) (w * (0.5 + 0.42 * Math.cos(ang * (i % 2 == 0 ? 1 : -1))));
                float gy = (float) (h * (0.5 + 0.38 * Math.sin(ang + i)));
                p.setShader(new RadialGradient(gx, gy, rad, (glow[i] & 0x00FFFFFF) | 0x55000000, glow[i] & 0x00FFFFFF, Shader.TileMode.CLAMP));
                canvas.drawCircle(gx, gy, rad, p);
            }
            p.setShader(null);

            // big translucent star
            starPath(path, w * 0.86f, h * 0.34f, dp(92), dp(40), -90 + phase * 360f);
            p.setColor(0x1CFFFFFF);
            canvas.drawPath(path, p);
            starPath(path, w * 0.1f, h * 0.7f, dp(44), dp(19), -90 - phase * 360f);
            p.setColor(0x14FFFFFF);
            canvas.drawPath(path, p);

            // sparkles
            for (int i = 0; i < sx.length; i++) {
                float tt = (phase + sp[i]) % 1f;
                float yy = ((sy[i] - tt * 0.25f) % 1f + 1f) % 1f;
                float alpha = 0.25f + 0.75f * (float) Math.abs(Math.sin(Math.PI * tt * 2));
                p.setColor(Color.argb((int) (alpha * 230), 255, 255, 255));
                sparklePath(path, sx[i] * w, yy * h, dp(2.5f) + dp(6) * ss[i]);
                canvas.drawPath(path, p);
            }
        }
    }

    private class BalanceChip extends View {
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path star = new Path();
        private String label = "";

        BalanceChip(Context c) {
            super(c);
            text.setColor(Color.WHITE);
            text.setTextSize(dp(13));
            text.setTypeface(Typeface.DEFAULT_BOLD);
            bg.setColor(0x38FFFFFF);
            refresh();
        }

        void refresh() {
            label = t("موجودی: ", "Balance: ") + (balance >= 0 ? fmt(balance) : "…");
            requestLayout();
            invalidate();
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            setMeasuredDimension((int) (text.measureText(label) + dp(54)), dp(30));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            canvas.drawRoundRect(0, 0, w, h, h / 2f, h / 2f, bg);
            float cx = dp(17), cy = h / 2f;
            starPath(star, cx, cy, dp(8), dp(3.6f), -90);
            canvas.drawPath(star, goldStarPaint(cx, cy, dp(8)));
            text.setTextAlign(Paint.Align.LEFT);
            canvas.drawText(label, dp(32), cy - (text.descent() + text.ascent()) / 2f, text);
        }
    }

    private interface TabListener {
        void onTab(int index);
    }

    private class Tabs extends View {
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private float progress;
        private int sel;
        private TabListener listener;
        private ValueAnimator anim;

        Tabs(Context c) {
            super(c);
            text.setTypeface(Typeface.DEFAULT_BOLD);
            text.setTextAlign(Paint.Align.CENTER);
            text.setTextSize(dp(13));
            setClickable(true);
        }

        void setOnTabChanged(TabListener l) {
            listener = l;
        }

        private int slot(int index) {
            return rtl ? 1 - index : index;
        }

        private void select(int index) {
            sel = index;
            if (anim != null) {
                anim.cancel();
            }
            anim = ValueAnimator.ofFloat(progress, slot(index));
            anim.setDuration(280);
            anim.setInterpolator(new DecelerateInterpolator());
            anim.addUpdateListener(a -> {
                progress = (float) a.getAnimatedValue();
                invalidate();
            });
            anim.start();
            if (listener != null) {
                listener.onTab(index);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_UP) {
                int s = e.getX() < getWidth() / 2f ? 0 : 1;
                int index = rtl ? 1 - s : s;
                if (index != sel) {
                    select(index);
                }
                performClick();
            }
            return true;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            float pad = dp(4);
            bg.setColor(Theme.getColor(Theme.key_windowBackgroundWhite));
            canvas.drawRoundRect(0, 0, w, h, dp(16), dp(16), bg);
            float half = (w - pad * 2) / 2f;
            float left = pad + progress * half;
            r.set(left, pad, left + half, h - pad);
            pill.setShader(new LinearGradient(r.left, 0, r.right, 0, 0xFF5B6CFF, 0xFF8A4DFF, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(r, dp(13), dp(13), pill);
            String[] names = {t("شماره ناشناس", "Numbers"), t("نام کاربری کلکسیونی", "Usernames")};
            for (int i = 0; i < 2; i++) {
                float cx = pad + half * slot(i) + half / 2f;
                text.setColor(i == sel ? Color.WHITE : Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
                canvas.drawText(names[i], cx, h / 2f - (text.descent() + text.ascent()) / 2f, text);
            }
        }
    }

    private class ShopCard extends View {
        Item item;
        private int k;
        private final Paint body = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Path clip = new Path();
        private final Path star = new Path();

        ShopCard(Context c) {
            super(c);
            stroke.setStyle(Paint.Style.STROKE);
            setClickable(true);
        }

        void set(Item it, int kind) {
            item = it;
            k = kind;
            invalidate();
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            setMeasuredDimension(MeasureSpec.getSize(wSpec), dp(96));
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    animate().scaleX(0.97f).scaleY(0.97f).setDuration(90).start();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    animate().scaleX(1f).scaleY(1f).setDuration(140).start();
                    break;
                default:
                    break;
            }
            return super.onTouchEvent(e);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (item == null) {
                return;
            }
            int w = getWidth(), h = getHeight();
            int[] col = tierColors(k, item.tier);
            float rad = dp(22);
            float pad = dp(14);

            shadow.setColor(0x14000000);
            canvas.drawRoundRect(dp(3), dp(5), w - dp(3), h - dp(1), rad, rad, shadow);

            rect.set(dp(1), dp(1), w - dp(1), h - dp(4));
            body.setColor(Theme.getColor(Theme.key_windowBackgroundWhite));
            canvas.drawRoundRect(rect, rad, rad, body);

            canvas.save();
            clip.reset();
            clip.addRoundRect(rect, rad, rad, Path.Direction.CW);
            canvas.clipPath(clip);
            float x0 = rtl ? rect.right : rect.left;
            float x1 = rtl ? rect.right - w * 0.55f : rect.left + w * 0.55f;
            fill.setShader(new LinearGradient(x0, 0, x1, 0, (col[0] & 0x00FFFFFF) | 0x2E000000, col[0] & 0x00FFFFFF, Shader.TileMode.CLAMP));
            canvas.drawRect(rect, fill);
            if (premium(k, item.tier)) {
                float band = w * 0.5f;
                float pos = -band + (w + band * 2f) * shimmerPhase;
                int tint = col[0] & 0x00FFFFFF;
                fill.setShader(new LinearGradient(pos, 0, pos + band, 0, new int[]{tint, tint | 0x3C000000, tint}, null, Shader.TileMode.CLAMP));
                canvas.drawRect(rect, fill);
            }
            canvas.restore();

            stroke.setStrokeWidth(dp(1.5f));
            stroke.setShader(new LinearGradient(rect.left, 0, rect.right, 0, (col[0] & 0x00FFFFFF) | 0xAA000000, (col[1] & 0x00FFFFFF) | 0x55000000, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, rad, rad, stroke);
            stroke.setShader(null);

            // icon
            float ir = dp(26);
            float icx = rtl ? w - pad - ir : pad + ir;
            float icy = (rect.top + rect.bottom) / 2f;
            fill.setShader(new LinearGradient(icx - ir, icy - ir, icx + ir, icy + ir, col[0], col[1], Shader.TileMode.CLAMP));
            canvas.drawCircle(icx, icy, ir, fill);
            fill.setShader(null);
            stroke.setColor(0x55FFFFFF);
            stroke.setStrokeWidth(dp(1.2f));
            canvas.drawCircle(icx, icy, ir - dp(4), stroke);
            text.setColor(Color.WHITE);
            text.setTypeface(Typeface.DEFAULT_BOLD);
            text.setTextAlign(Paint.Align.CENTER);
            text.setTextSize(dp(k == KIND_USERNAME ? 24 : 13));
            canvas.drawText(k == KIND_USERNAME ? "@" : "888", icx, icy - (text.descent() + text.ascent()) / 2f, text);

            // price + button column
            float btnW = dp(82), btnH = dp(32);
            float btnL = rtl ? pad : w - pad - btnW;
            float btnT = icy + dp(3);
            float colCx = btnL + btnW / 2f;
            String pr = fmt(item.price);
            text.setTypeface(Typeface.DEFAULT_BOLD);
            text.setTextSize(dp(15));
            text.setTextAlign(Paint.Align.LEFT);
            float rowW = dp(16) + dp(5) + text.measureText(pr);
            float rowL = colCx - rowW / 2f;
            float scy = icy - dp(15);
            starPath(star, rowL + dp(8), scy, dp(8), dp(3.6f), -90);
            canvas.drawPath(star, goldStarPaint(rowL + dp(8), scy, dp(8)));
            text.setColor(0xFFEF8A00);
            canvas.drawText(pr, rowL + dp(21), scy - (text.descent() + text.ascent()) / 2f, text);

            rect.set(btnL, btnT, btnL + btnW, btnT + btnH);
            fill.setShader(new LinearGradient(rect.left, 0, rect.right, 0, 0xFF2ED18A, 0xFF14B8A6, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, btnH / 2f, btnH / 2f, fill);
            fill.setShader(null);
            text.setColor(Color.WHITE);
            text.setTextSize(dp(13.5f));
            text.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(t("خرید", "Buy"), colCx, rect.centerY() - (text.descent() + text.ascent()) / 2f, text);

            // value + badge
            float textOff = pad + dp(64);
            float anchor = rtl ? w - textOff : textOff;
            float avail = w - textOff - (pad + btnW + dp(10));
            String val = displayValue(k, item.value);
            text.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            float size = dp(19);
            text.setTextSize(size);
            while (text.measureText(val) > avail && size > dp(12)) {
                size -= dp(0.5f);
                text.setTextSize(size);
            }
            text.setTextAlign(rtl ? Paint.Align.RIGHT : Paint.Align.LEFT);
            text.setColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
            canvas.drawText(val, anchor, icy - dp(5), text);

            String lbl = tierLong(k, item.tier);
            text.setTypeface(Typeface.DEFAULT_BOLD);
            text.setTextSize(dp(10.5f));
            float bw = text.measureText(lbl) + dp(16);
            float bl = rtl ? anchor - bw : anchor;
            rect.set(bl, icy + dp(6), bl + bw, icy + dp(25));
            fill.setShader(new LinearGradient(rect.left, 0, rect.right, 0, col[0], col[1], Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, dp(10), dp(10), fill);
            fill.setShader(null);
            text.setColor(Color.WHITE);
            text.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(lbl, rect.centerX(), rect.centerY() - (text.descent() + text.ascent()) / 2f, text);
        }
    }

    private class Skeleton extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();

        Skeleton(Context c) {
            super(c);
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            setMeasuredDimension(MeasureSpec.getSize(wSpec), dp(96));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            p.setColor(Theme.getColor(Theme.key_windowBackgroundWhite));
            r.set(dp(1), dp(1), w - dp(1), h - dp(4));
            canvas.drawRoundRect(r, dp(22), dp(22), p);
            int gray = 0x22808080;
            float pad = dp(14);
            float icy = r.centerY();
            p.setColor(gray);
            canvas.drawCircle(rtl ? w - pad - dp(26) : pad + dp(26), icy, dp(26), p);
            float tx = rtl ? w - pad - dp(64) - dp(150) : pad + dp(64);
            canvas.drawRoundRect(tx, icy - dp(14), tx + dp(150), icy - dp(2), dp(6), dp(6), p);
            canvas.drawRoundRect(tx, icy + dp(8), tx + dp(90), icy + dp(20), dp(6), dp(6), p);
            float bl = rtl ? pad : w - pad - dp(82);
            canvas.drawRoundRect(bl, icy + dp(3), bl + dp(82), icy + dp(35), dp(16), dp(16), p);
            canvas.drawRoundRect(bl + dp(14), icy - dp(20), bl + dp(68), icy - dp(8), dp(6), dp(6), p);

            canvas.save();
            canvas.clipRect(r);
            float band = w * 0.45f;
            float pos = -band + (w + band * 2f) * shimmerPhase;
            p.setShader(new LinearGradient(pos, 0, pos + band, 0, new int[]{0x00FFFFFF, 0x40FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
            canvas.drawRect(r, p);
            p.setShader(null);
            canvas.restore();
        }
    }

    private class StateView extends LinearLayout {
        private final TextView icon, title, sub, btn;

        StateView(Context c) {
            super(c);
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER);
            setPadding(dp(32), 0, dp(32), 0);
            icon = new TextView(c);
            icon.setTextSize(54);
            icon.setGravity(Gravity.CENTER);
            addView(icon);
            title = new TextView(c);
            title.setTextSize(17);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setGravity(Gravity.CENTER);
            title.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
            LayoutParams tlp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = dp(10);
            addView(title, tlp);
            sub = new TextView(c);
            sub.setTextSize(14);
            sub.setGravity(Gravity.CENTER);
            sub.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
            LayoutParams slp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = dp(6);
            addView(sub, slp);
            btn = new TextView(c);
            btn.setTextSize(14.5f);
            btn.setTypeface(Typeface.DEFAULT_BOLD);
            btn.setTextColor(Color.WHITE);
            btn.setGravity(Gravity.CENTER);
            btn.setPadding(dp(26), 0, dp(26), 0);
            GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{0xFF5B6CFF, 0xFF8A4DFF});
            bg.setCornerRadius(dp(20));
            btn.setBackground(bg);
            btn.setOnClickListener(v -> reload());
            LayoutParams blp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
            blp.topMargin = dp(16);
            addView(btn, blp);
        }

        void bind() {
            if (state == ST_ERROR) {
                icon.setText("⚠️");
                title.setText(t("اتصال برقرار نشد", "Couldn't load the shop"));
                sub.setText(t("اینترنت را بررسی کنید و دوباره تلاش کنید", "Check your connection and try again"));
                btn.setText(t("تلاش دوباره", "Retry"));
                btn.setVisibility(View.VISIBLE);
            } else {
                icon.setText(kind == KIND_NUMBER ? "📵" : "🔎");
                title.setText(t("چیزی پیدا نشد", "Nothing found"));
                sub.setText(t("جستجو یا فیلتر را تغییر دهید", "Try a different search or filter"));
                btn.setVisibility(View.GONE);
            }
        }
    }

    private class Confetti extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int n = 80;
        private final float[] x = new float[n], y = new float[n], vx = new float[n], vy = new float[n];
        private final float[] rot = new float[n], vr = new float[n], sz = new float[n];
        private final int[] color = new int[n];
        private final int[] palette = {0xFFFFC857, 0xFFFF5DA2, 0xFF2BD9FF, 0xFF8A4DFF, 0xFF2ED18A, 0xFFFF6A00};
        private long start;
        private boolean running;

        Confetti(Context c) {
            super(c);
        }

        void burst() {
            int w = getWidth() > 0 ? getWidth() : dp(360);
            int h = getHeight() > 0 ? getHeight() : dp(700);
            Random r = new Random();
            for (int i = 0; i < n; i++) {
                x[i] = w * (0.2f + r.nextFloat() * 0.6f);
                y[i] = h * 0.38f;
                vx[i] = (r.nextFloat() - 0.5f) * dp(9);
                vy[i] = -dp(5) - r.nextFloat() * dp(9);
                rot[i] = r.nextFloat() * 360f;
                vr[i] = (r.nextFloat() - 0.5f) * 16f;
                sz[i] = dp(5) + r.nextFloat() * dp(6);
                color[i] = palette[r.nextInt(palette.length)];
            }
            start = System.currentTimeMillis();
            running = true;
            setVisibility(View.VISIBLE);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (!running) {
                return;
            }
            long age = System.currentTimeMillis() - start;
            if (age > 2800) {
                running = false;
                setVisibility(View.GONE);
                return;
            }
            float fade = age > 2000 ? 1f - (age - 2000) / 800f : 1f;
            for (int i = 0; i < n; i++) {
                vy[i] += dp(0.3f);
                vx[i] *= 0.995f;
                x[i] += vx[i];
                y[i] += vy[i];
                rot[i] += vr[i];
                p.setColor((color[i] & 0x00FFFFFF) | ((int) (255 * fade) << 24));
                canvas.save();
                canvas.rotate(rot[i], x[i], y[i]);
                canvas.drawRect(x[i] - sz[i] / 2f, y[i] - sz[i] / 4f, x[i] + sz[i] / 2f, y[i] + sz[i] / 4f, p);
                canvas.restore();
            }
            postInvalidateOnAnimation();
        }
    }
}
