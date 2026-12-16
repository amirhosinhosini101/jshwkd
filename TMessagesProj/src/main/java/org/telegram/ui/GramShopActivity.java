package org.telegram.ui;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.CornerPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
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
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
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
        String seller = "";
        boolean mine;
    }

    private static final int KIND_NUMBER = 0;
    private static final int KIND_USERNAME = 1;
    private static final int KIND_CLAIM = 2;
    private static final long CLAIM_PRICE = 200;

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
    private boolean mineOnly;
    private boolean fromController;
    private String claimName = "";
    private int claimStatus; // 0 idle, 1 checking, 2 available, 3 taken, 4 invalid, 5 unknown
    private int claimReq;
    private int claimToken;
    private Drawable starIcon;
    private GradientDrawable panelBgDrawable;
    private GradientDrawable searchBgDrawable;
    private View headerView;
    private ImageView backView;
    private TextView titleBig;
    private TextView subBig;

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
        if (kind == KIND_CLAIM) {
            onClaimInput(q);
            return;
        }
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
            long a = StarsController.getInstance(currentAccount).getBalance(() -> AndroidUtilities.runOnUIThread(this::syncBalanceFromController)).amount;
            if (a > 0) {
                balance = a;
            }
        } catch (Exception ignore) {
        }
        return super.onFragmentCreate();
    }

    @Override
    public void onFragmentDestroy() {
        super.onFragmentDestroy();
        token++;
        claimToken++;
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
        try {
            return AndroidUtilities.computePerceivedBrightness(headerColor()) > 0.721f;
        } catch (Throwable e) {
            return false;
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        try {
            StarsController.getInstance(currentAccount).getBalance(() -> AndroidUtilities.runOnUIThread(this::syncBalanceFromController));
        } catch (Exception ignore) {
        }
        refreshTheme();
    }

    private void refreshTheme() {
        if (fragmentView == null) {
            return;
        }
        fragmentView.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));
        if (panelBgDrawable != null) {
            panelBgDrawable.setColor(Theme.getColor(Theme.key_windowBackgroundGray));
        }
        if (searchBgDrawable != null) {
            searchBgDrawable.setColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        }
        if (searchEdit != null) {
            searchEdit.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
            searchEdit.setHintTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        }
        if (backView != null) {
            backView.setColorFilter(onHeader(), PorterDuff.Mode.SRC_IN);
        }
        if (titleBig != null) {
            titleBig.setTextColor(onHeader());
        }
        if (subBig != null) {
            subBig.setTextColor(withAlpha(onHeader(), 0xB3));
        }
        if (smallTitle != null) {
            smallTitle.setTextColor(onHeader());
        }
        if (headerView != null) {
            headerView.invalidate();
        }
        if (balanceChip != null) {
            balanceChip.invalidate();
        }
        if (tabs != null) {
            tabs.invalidate();
        }
        if (chipsRow != null) {
            buildChips();
        }
        if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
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
            fromController = true;
        } catch (Exception ignore) {
        }
        if (balanceChip != null) {
            balanceChip.refresh();
        }
    }

    /** Applies the balance returned by the shop server, then re-syncs from the real Stars wallet. */
    private void applyServerBalance(JSONObject json) {
        if (json != null && json.has("balance")) {
            balance = json.optLong("balance", balance);
            fromController = false;
            if (balanceChip != null) {
                balanceChip.refresh();
            }
        }
        try {
            StarsController sc = StarsController.getInstance(currentAccount);
            sc.invalidateBalance();
            sc.getBalance(() -> AndroidUtilities.runOnUIThread(this::syncBalanceFromController));
        } catch (Exception ignore) {
        }
    }

    // ------------------------------------------------------------ strings/utils

    private String t(String faText, String enText) {
        return fa ? faText : enText;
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

    private static final int GOLD = 0xFFF5A623;
    private static final int RED = 0xFFE5484D;

    private int accent() {
        return Theme.getColor(Theme.key_featuredStickers_addButton);
    }

    private int onAccent() {
        return Theme.getColor(Theme.key_featuredStickers_buttonText);
    }

    private int headerColor() {
        return Theme.getColor(Theme.key_actionBarDefault);
    }

    private int onHeader() {
        return Theme.getColor(Theme.key_actionBarDefaultTitle);
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    private Drawable starDrawable() {
        if (starIcon == null) {
            try {
                Context ctx = ApplicationLoader.applicationContext;
                int id = ctx.getResources().getIdentifier("star_small_inner", "drawable", ctx.getPackageName());
                if (id != 0) {
                    starIcon = ctx.getResources().getDrawable(id).mutate();
                }
            } catch (Throwable ignore) {
            }
        }
        return starIcon;
    }

    /** Draws the real Stars icon (falls back to a rounded gold star). */
    private void drawStar(Canvas c, float cx, float cy, float r) {
        Drawable d = starDrawable();
        if (d != null) {
            float rr = r * 1.15f;
            d.setBounds(Math.round(cx - rr), Math.round(cy - rr), Math.round(cx + rr), Math.round(cy + rr));
            d.setColorFilter(GOLD, PorterDuff.Mode.SRC_IN);
            d.draw(c);
            return;
        }
        Path p = new Path();
        starPath(p, cx, cy, r, r * 0.46f, -90);
        Paint paint = goldStarPaint(cx, cy, r);
        paint.setPathEffect(new CornerPathEffect(r * 0.22f));
        c.drawPath(p, paint);
    }

    private static boolean validUsername(String u) {
        return u.matches("[A-Za-z][A-Za-z0-9_]{4,31}") && !u.endsWith("_") && !u.contains("__");
    }

    private static long parseNum(String raw) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c >= '0' && c <= '9') {
                sb.append(c);
            } else if (c >= '\u06F0' && c <= '\u06F9') {
                sb.append((char) ('0' + (c - '\u06F0')));
            } else if (c >= '\u0660' && c <= '\u0669') {
                sb.append((char) ('0' + (c - '\u0660')));
            }
        }
        if (sb.length() == 0 || sb.length() > 12) {
            return 0;
        }
        try {
            return Long.parseLong(sb.toString());
        } catch (Exception e) {
            return 0;
        }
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
        int c = premium(k, tr) ? GOLD : accent();
        return new int[]{c, c};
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
        headerH = sb + dp(192);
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

        headerView = new HeaderBg(context);
        topContainer.addView(headerView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, headerH, Gravity.TOP));

        bigBlock = new LinearLayout(context);
        bigBlock.setOrientation(LinearLayout.VERTICAL);
        bigBlock.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout.LayoutParams bigLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP);
        bigLp.topMargin = sb + dp(54);
        topContainer.addView(bigBlock, bigLp);

        titleBig = new TextView(context);
        TextView title = titleBig;
        title.setText(t("گیت بین فروشگاه", "GitBin Shop"));
        title.setTextColor(onHeader());
        title.setTextSize(26);
        title.setTypeface(bold());
        title.setGravity(Gravity.CENTER);
        bigBlock.addView(title, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        subBig = new TextView(context);
        TextView sub = subBig;
        sub.setText(t("شماره‌های ناشناس و آیدی‌های کلکسیونی با استارز", "Anonymous numbers & collectible usernames, paid with Stars"));
        sub.setTextColor(withAlpha(onHeader(), 0xB3));
        sub.setTypeface(reg());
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
        panelBgDrawable = panelBg;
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
            mineOnly = false;
            claimName = "";
            claimStatus = 0;
            claimToken++;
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
        backView = back;
        back.setColorFilter(onHeader(), PorterDuff.Mode.SRC_IN);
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
        smallTitle.setTextColor(onHeader());
        smallTitle.setTextSize(17);
        smallTitle.setTypeface(bold());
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
        searchBgDrawable = bg;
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
        searchEdit.setTypeface(reg());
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
        } else if (kind == KIND_USERNAME) {
            searchEdit.setHint(t("جستجوی آیدی کلکسیونی...", "Search collectible usernames..."));
            searchEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        } else {
            searchEdit.setHint(t("آیدی موردنظر را بنویسید...", "Type the ID you want..."));
            searchEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        }
        searchEdit.setSingleLine(true);
        buildChips();
    }

    private TextView makeChip(String label, boolean selected, int[] col) {
        TextView c = new TextView(getContext());
        c.setText(label);
        c.setTextSize(13.5f);
        c.setTypeface(bold());
        c.setGravity(Gravity.CENTER);
        c.setPadding(dp(16), 0, dp(16), 0);
        GradientDrawable bg = new GradientDrawable();
        if (selected) {
            bg.setColor(col[0]);
            c.setTextColor(Color.WHITE);
        } else {
            bg.setColor(Theme.getColor(Theme.key_windowBackgroundWhite));
            bg.setStroke(dp(1), Theme.getColor(Theme.key_divider));
            c.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        }
        bg.setCornerRadius(dp(19));
        c.setBackground(bg);
        return c;
    }

    private void addChip(TextView chip) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
        lp.rightMargin = lp.leftMargin = dp(4);
        chipsRow.addView(chip, lp);
    }

    private void buildChips() {
        chipsRow.removeAllViews();
        if (kind == KIND_CLAIM) {
            addChip(makeChip(t("قیمت هر آیدی: ", "Price per ID: ") + fmt(CLAIM_PRICE) + t(" استارز", " Stars"), false, new int[]{accent(), accent()}));
            return;
        }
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
            addChip(chip);
        }
        if (kind == KIND_USERNAME) {
            TextView mine = makeChip(t("آگهی‌های من", "My listings"), mineOnly, new int[]{accent(), accent()});
            mine.setOnClickListener(v -> {
                mineOnly = !mineOnly;
                buildChips();
                reload();
            });
            addChip(mine);
            TextView sell = makeChip("+  " + t("ثبت آگهی", "Sell"), false, new int[]{accent(), accent()});
            sell.setTextColor(accent());
            sell.setOnClickListener(v -> startSell());
            addChip(sell);
        }
        sortChip = makeChip("⇅  " + sortLabel(), false, new int[]{0, 0});
        sortChip.setOnClickListener(v -> {
            sort = (sort + 1) % SORTS.length;
            sortChip.setText("⇅  " + sortLabel());
            reload();
        });
        addChip(sortChip);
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
        if (kind == KIND_CLAIM) {
            state = ST_READY;
            adapter.notifyDataSetChanged();
            listView.scrollToPosition(0);
            updateHeader();
            return;
        }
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
            if (kind == KIND_USERNAME) {
                p.put("market", true);
                p.put("mine", mineOnly);
            }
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
                    it.seller = o.optString("seller", "");
                    it.mine = o.optBoolean("mine", false);
                    items.add(it);
                    added++;
                }
            }
            int total = json.optInt("total", offset + added);
            hasMore = added > 0 && items.size() < total;
            if (json.has("balance") && !fromController) {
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
        if ("TAKEN".equals(code) || "USERNAME_OCCUPIED".equals(code)) {
            return t("این آیدی قبلاً گرفته شده", "This username is already taken");
        }
        if ("INVALID".equals(code) || "USERNAME_INVALID".equals(code)) {
            return t("آیدی نامعتبر است", "Invalid username");
        }
        if ("NOT_OWNER".equals(code)) {
            return t("این آیدی کلکسیونی متعلق به شما نیست", "You don't own this collectible username");
        }
        if ("ALREADY_LISTED".equals(code)) {
            return t("این آیدی قبلاً آگهی شده", "This username is already listed");
        }
        if ("OWN_ITEM".equals(code)) {
            return t("نمی‌توانید آگهی خودتان را بخرید", "You can't buy your own listing");
        }
        if ("PRICE_INVALID".equals(code)) {
            return t("قیمت نامعتبر است", "Invalid price");
        }
        if ("COOLDOWN".equals(code) || "FLOOD".equals(code)) {
            return t("کمی بعد دوباره تلاش کنید", "Please try again in a moment");
        }
        return t("عملیات انجام نشد، دوباره تلاش کنید", "Action failed, please try again");
    }

    private LinearLayout priceRow(Context ctx, long price, float sp) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.addView(new StarView(ctx), new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView tv = new TextView(ctx);
        tv.setText(fmt(price) + t(" استارز", " Stars"));
        tv.setTextSize(sp);
        tv.setTypeface(bold());
        tv.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = lp.rightMargin = dp(6);
        row.addView(tv, lp);
        return row;
    }

    private LinearLayout confirmBox(Context ctx, String value, int valueColor, String badgeText, long price, String infoText) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(4));

        TextView v = new TextView(ctx);
        v.setText(value);
        v.setTextSize(26);
        v.setTypeface(bold());
        v.setTextColor(valueColor);
        v.setGravity(Gravity.CENTER);
        box.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (badgeText != null) {
            TextView badge = new TextView(ctx);
            badge.setText(badgeText);
            badge.setTextSize(11.5f);
            badge.setTypeface(bold());
            badge.setTextColor(Color.WHITE);
            badge.setGravity(Gravity.CENTER);
            badge.setPadding(dp(12), dp(3), dp(12), dp(3));
            GradientDrawable bb = new GradientDrawable();
            bb.setColor(valueColor);
            bb.setCornerRadius(dp(12));
            badge.setBackground(bb);
            LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            badgeLp.topMargin = dp(8);
            box.addView(badge, badgeLp);
        }

        LinearLayout.LayoutParams priceLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        priceLp.topMargin = dp(14);
        box.addView(priceRow(ctx, price, 18), priceLp);

        TextView info = new TextView(ctx);
        info.setText(infoText);
        info.setTextSize(13);
        info.setTypeface(reg());
        info.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        info.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        infoLp.topMargin = dp(12);
        box.addView(info, infoLp);
        return box;
    }

    private String lowBalanceText() {
        return t("موجودی شما: ", "Your balance: ") + fmt(balance) + t(" استارز. برای ادامه باید موجودی را افزایش دهید.", " Stars. Top up to continue.");
    }

    private void confirmBuy(final Item it) {
        if (getParentActivity() == null) {
            return;
        }
        final Context ctx = getParentActivity();
        final int[] col = tierColors(kind, it.tier);
        final boolean enough = balance < 0 || balance >= it.price;
        String line1;
        if (!enough) {
            line1 = lowBalanceText();
        } else if (kind == KIND_NUMBER) {
            line1 = t("بعد از خرید، شماره‌ی حساب شما فوراً به این شماره تغییر می‌کند.", "After purchase your account number switches to this number right away.");
        } else {
            line1 = t("بعد از خرید، این آیدی به‌صورت آیدی کلکسیونی به حساب شما اضافه و فعال می‌شود.", "After purchase this username is added to your account as an active collectible.");
        }
        if (it.seller != null && it.seller.length() > 0) {
            line1 += "\n" + t("فروشنده: ", "Seller: ") + it.seller;
        }
        LinearLayout box = confirmBox(ctx, displayValue(kind, it.value), col[0], tierLong(kind, it.tier), it.price,
                line1 + "\n" + t("این خرید در سیستم ثبت می‌شود.", "This purchase is logged."));
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(kind == KIND_NUMBER ? t("خرید شماره ناشناس", "Buy anonymous number") : t("خرید آیدی کلکسیونی", "Buy collectible username"));
        b.setView(box);
        if (enough) {
            b.setPositiveButton(t("خرید", "Buy"), (d, w) -> doBuy(it));
        } else {
            b.setPositiveButton(t("افزایش موجودی", "Top up"), (d, w) -> presentFragment(new StarsIntroActivity()));
        }
        b.setNegativeButton(t("انصراف", "Cancel"), null);
        b.create().show();
    }

    private void dismissQuiet(AlertDialog d) {
        try {
            d.dismiss();
        } catch (Exception ignore) {
        }
    }

    private void removeItem(Item it) {
        int idx = items.indexOf(it);
        if (idx >= 0) {
            items.remove(idx);
            state = items.isEmpty() ? ST_EMPTY : ST_READY;
            adapter.notifyDataSetChanged();
        }
    }

    private void doBuy(final Item it) {
        if (getParentActivity() == null) {
            return;
        }
        final AlertDialog progress = new AlertDialog(getParentActivity(), AlertDialog.ALERT_TYPE_SPINNER);
        progress.show();
        final int k = kind;
        JSONObject p = new JSONObject();
        try {
            p.put("kind", k == KIND_NUMBER ? "number" : "username");
            p.put("id", it.id);
            p.put("price", it.price);
            if (k == KIND_USERNAME) {
                p.put("collectible", true);
                p.put("activate", true);
            }
        } catch (Exception ignore) {
        }
        rpc("gramshop.buy", p, (json, error) -> {
            dismissQuiet(progress);
            if (json == null) {
                toast(t("سرور فروشگاه در دسترس نیست", "Shop server is unavailable"));
                return;
            }
            if (!json.optBoolean("ok", false)) {
                String code = json.optString("error", "");
                toast(errorText(code));
                if ("SOLD".equals(code) || "NOT_FOUND".equals(code)) {
                    removeItem(it);
                }
                applyServerBalance(json);
                return;
            }
            applyServerBalance(json);
            removeItem(it);
            confetti.burst();
            toast((k == KIND_NUMBER ? t("شماره شما تغییر کرد: ", "Your number is now ") : t("آیدی کلکسیونی به حساب شما اضافه شد: ", "Collectible username added: "))
                    + displayValue(k, it.value));
            NotificationCenter.getInstance(currentAccount).postNotificationName(NotificationCenter.mainUserInfoChanged);
        });
    }

    // ------------------------------------------------------- claim a new ID

    private void onClaimInput(String raw) {
        String q = raw.trim();
        if (q.startsWith("@")) {
            q = q.substring(1);
        }
        claimName = q;
        claimToken++;
        if (claimReq != 0) {
            ConnectionsManager.getInstance(currentAccount).cancelRequest(claimReq, true);
            claimReq = 0;
        }
        if (q.isEmpty()) {
            claimStatus = 0;
        } else if (!validUsername(q)) {
            claimStatus = 4;
        } else {
            claimStatus = 1;
            final int my = claimToken;
            JSONObject p = new JSONObject();
            try {
                p.put("username", q);
            } catch (Exception ignore) {
            }
            claimReq = rpc("gramshop.check", p, (json, error) -> {
                if (my != claimToken) {
                    return;
                }
                claimReq = 0;
                if (json == null || !json.has("available")) {
                    claimStatus = 5;
                } else {
                    claimStatus = json.optBoolean("available", false) ? 2 : 3;
                }
                refreshClaim();
            });
        }
        refreshClaim();
    }

    private void refreshClaim() {
        if (adapter != null && kind == KIND_CLAIM) {
            adapter.notifyDataSetChanged();
        }
    }

    private void confirmClaim() {
        if (getParentActivity() == null || claimName.isEmpty()) {
            return;
        }
        final Context ctx = getParentActivity();
        final String name = claimName;
        final boolean enough = balance < 0 || balance >= CLAIM_PRICE;
        String info = enough
                ? t("بعد از پرداخت، این آیدی به‌صورت آیدی کلکسیونی به حساب شما اضافه و فعال می‌شود.", "After payment this username is added to your account as an active collectible.")
                : lowBalanceText();
        LinearLayout box = confirmBox(ctx, "@" + name, accent(), t("آیدی کلکسیونی", "Collectible"), CLAIM_PRICE, info);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle(t("ثبت آیدی کلکسیونی", "Claim collectible username"));
        b.setView(box);
        if (enough) {
            b.setPositiveButton(t("پرداخت و فعال‌سازی", "Pay & activate"), (d, w) -> doClaim(name));
        } else {
            b.setPositiveButton(t("افزایش موجودی", "Top up"), (d, w) -> presentFragment(new StarsIntroActivity()));
        }
        b.setNegativeButton(t("انصراف", "Cancel"), null);
        b.create().show();
    }

    private void doClaim(final String name) {
        if (getParentActivity() == null) {
            return;
        }
        final AlertDialog progress = new AlertDialog(getParentActivity(), AlertDialog.ALERT_TYPE_SPINNER);
        progress.show();
        JSONObject p = new JSONObject();
        try {
            p.put("username", name);
            p.put("price", CLAIM_PRICE);
            p.put("collectible", true);
            p.put("activate", true);
        } catch (Exception ignore) {
        }
        rpc("gramshop.claim", p, (json, error) -> {
            dismissQuiet(progress);
            if (json == null) {
                toast(t("سرور فروشگاه در دسترس نیست", "Shop server is unavailable"));
                return;
            }
            applyServerBalance(json);
            if (!json.optBoolean("ok", false)) {
                String code = json.optString("error", "");
                toast(errorText(code));
                if ("TAKEN".equals(code) || "USERNAME_OCCUPIED".equals(code)) {
                    claimStatus = 3;
                    refreshClaim();
                }
                return;
            }
            confetti.burst();
            toast(t("آیدی کلکسیونی فعال شد: @", "Collectible username activated: @") + name);
            claimName = "";
            claimStatus = 0;
            ignoreText = true;
            searchEdit.setText("");
            ignoreText = false;
            refreshClaim();
            NotificationCenter.getInstance(currentAccount).postNotificationName(NotificationCenter.mainUserInfoChanged);
        });
    }

    // ---------------------------------------------------- sell / unlist

    private void startSell() {
        if (getParentActivity() == null) {
            return;
        }
        final ArrayList<String> own = new ArrayList<>();
        try {
            TLRPC.User me = UserConfig.getInstance(currentAccount).getCurrentUser();
            if (me != null && me.usernames != null) {
                for (int i = 0; i < me.usernames.size(); i++) {
                    TLRPC.TL_username u = me.usernames.get(i);
                    if (u != null && !u.editable && u.username != null && u.username.length() > 0) {
                        own.add(u.username);
                    }
                }
            }
        } catch (Throwable ignore) {
        }
        if (own.isEmpty()) {
            toast(t("شما هیچ آیدی کلکسیونی‌ای ندارید", "You don't own any collectible usernames"));
            return;
        }
        if (own.size() == 1) {
            askPrice(own.get(0));
            return;
        }
        CharSequence[] names = new CharSequence[own.size()];
        for (int i = 0; i < names.length; i++) {
            names[i] = "@" + own.get(i);
        }
        AlertDialog.Builder b = new AlertDialog.Builder(getParentActivity());
        b.setTitle(t("کدام آیدی را می‌فروشید؟", "Which username do you want to sell?"));
        b.setItems(names, (d, which) -> askPrice(own.get(which)));
        b.setNegativeButton(t("انصراف", "Cancel"), null);
        b.show();
    }

    private void askPrice(final String name) {
        if (getParentActivity() == null) {
            return;
        }
        final Context ctx = getParentActivity();
        FrameLayout wrap = new FrameLayout(ctx);
        final EditText et = new EditText(ctx);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setHint(t("قیمت به استارز", "Price in Stars"));
        et.setTypeface(reg());
        et.setTextSize(16);
        et.setSingleLine(true);
        et.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
        et.setHintTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        lp.setMargins(dp(22), dp(4), dp(22), dp(4));
        wrap.addView(et, lp);
        AlertDialog.Builder b = new AlertDialog.Builder(ctx);
        b.setTitle("@" + name);
        b.setMessage(t("قیمت آگهی را به استارز وارد کنید. هر کسی می‌تواند با همین قیمت آن را بخرد.", "Enter the listing price in Stars. Anyone can buy it at this price."));
        b.setView(wrap);
        b.setPositiveButton(t("ثبت آگهی", "List it"), (d, w) -> {
            long price = parseNum(et.getText().toString());
            if (price <= 0) {
                toast(errorText("PRICE_INVALID"));
                return;
            }
            doSell(name, price);
        });
        b.setNegativeButton(t("انصراف", "Cancel"), null);
        b.show();
    }

    private void doSell(final String name, final long price) {
        if (getParentActivity() == null) {
            return;
        }
        final AlertDialog progress = new AlertDialog(getParentActivity(), AlertDialog.ALERT_TYPE_SPINNER);
        progress.show();
        JSONObject p = new JSONObject();
        try {
            p.put("username", name);
            p.put("price", price);
        } catch (Exception ignore) {
        }
        rpc("gramshop.sell", p, (json, error) -> {
            dismissQuiet(progress);
            if (json == null) {
                toast(t("سرور فروشگاه در دسترس نیست", "Shop server is unavailable"));
                return;
            }
            if (!json.optBoolean("ok", false)) {
                toast(errorText(json.optString("error", "")));
                return;
            }
            toast(t("آگهی شما ثبت شد: @", "Your listing is live: @") + name);
            mineOnly = true;
            buildChips();
            reload();
        });
    }

    private void confirmUnlist(final Item it) {
        if (getParentActivity() == null) {
            return;
        }
        AlertDialog.Builder b = new AlertDialog.Builder(getParentActivity());
        b.setTitle(displayValue(KIND_USERNAME, it.value));
        b.setMessage(t("آگهی شما حذف شود؟ آیدی همچنان مال شما می‌ماند.", "Remove your listing? The username stays yours."));
        b.setPositiveButton(t("حذف آگهی", "Remove"), (d, w) -> doUnlist(it));
        b.setNegativeButton(t("انصراف", "Cancel"), null);
        b.show();
    }

    private void doUnlist(final Item it) {
        JSONObject p = new JSONObject();
        try {
            p.put("id", it.id);
        } catch (Exception ignore) {
        }
        rpc("gramshop.unlist", p, (json, error) -> {
            if (json == null || !json.optBoolean("ok", false)) {
                toast(errorText(json == null ? "" : json.optString("error", "")));
                return;
            }
            removeItem(it);
            toast(t("آگهی حذف شد", "Listing removed"));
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
    private static final int T_CLAIM = 4;

    private static class Holder extends RecyclerView.ViewHolder {
        Holder(View v) {
            super(v);
        }
    }

    private class Adapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        @Override
        public int getItemCount() {
            if (kind == KIND_CLAIM) {
                return 1;
            }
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
            if (kind == KIND_CLAIM) {
                return T_CLAIM;
            }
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
                            if (card.item.mine) {
                                confirmUnlist(card.item);
                            } else {
                                confirmBuy(card.item);
                            }
                        }
                    });
                    v = card;
                    lp = new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(96));
                    lp.setMargins(dp(14), dp(5), dp(14), dp(5));
                    break;
                }
                case T_CLAIM:
                    v = new ClaimView(c);
                    lp = new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    lp.setMargins(dp(14), dp(8), dp(14), dp(8));
                    break;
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
                    pb.getIndeterminateDrawable().setColorFilter(accent(), PorterDuff.Mode.SRC_IN);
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
            } else if (v instanceof ClaimView) {
                ((ClaimView) v).bind();
            } else if (!(v instanceof Skeleton)) {
                AndroidUtilities.runOnUIThread(GramShopActivity.this::loadMore);
            }
        }
    }

    // ------------------------------------------------------------ custom views

    private class HeaderBg extends View {
        private final Paint p = new Paint();

        HeaderBg(Context c) {
            super(c);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            p.setColor(headerColor());
            canvas.drawRect(0, 0, getWidth(), getHeight(), p);
        }
    }

    private class StarView extends View {
        StarView(Context c) {
            super(c);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            drawStar(canvas, getWidth() / 2f, getHeight() / 2f, Math.min(getWidth(), getHeight()) / 2.4f);
        }
    }

    private class BalanceChip extends View {
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private String label = "";

        BalanceChip(Context c) {
            super(c);
            text.setTypeface(bold());
            text.setTextSize(dp(13));
            refresh();
        }

        void refresh() {
            label = t("موجودی: ", "Balance: ") + (balance >= 0 ? fmt(balance) : "…");
            requestLayout();
            invalidate();
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            setMeasuredDimension((int) (text.measureText(label) + dp(56)), dp(30));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            bg.setColor(withAlpha(onHeader(), 0x26));
            canvas.drawRoundRect(0, 0, w, h, h / 2f, h / 2f, bg);
            text.setColor(onHeader());
            float cy = h / 2f;
            drawStar(canvas, rtl ? w - dp(18) : dp(18), cy, dp(9));
            text.setTextAlign(rtl ? Paint.Align.RIGHT : Paint.Align.LEFT);
            canvas.drawText(label, rtl ? w - dp(34) : dp(34), cy - (text.descent() + text.ascent()) / 2f, text);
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
            text.setTypeface(bold());
            text.setTextAlign(Paint.Align.CENTER);
            text.setTextSize(dp(12.5f));
            progress = slot(0);
            setClickable(true);
        }

        void setOnTabChanged(TabListener l) {
            listener = l;
        }

        private int slot(int index) {
            return rtl ? 2 - index : index;
        }

        private void select(int index) {
            sel = index;
            if (anim != null) {
                anim.cancel();
            }
            anim = ValueAnimator.ofFloat(progress, slot(index));
            anim.setDuration(260);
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
                int s = (int) (e.getX() / (getWidth() / 3f));
                s = Math.max(0, Math.min(2, s));
                int index = rtl ? 2 - s : s;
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
            float third = (w - pad * 2) / 3f;
            float left = pad + progress * third;
            r.set(left, pad, left + third, h - pad);
            pill.setColor(accent());
            canvas.drawRoundRect(r, dp(13), dp(13), pill);
            String[] names = {t("شماره ناشناس", "Numbers"), t("آیدی کلکسیونی", "Usernames"), t("ثبت آیدی", "Claim ID")};
            for (int i = 0; i < 3; i++) {
                float cx = pad + third * slot(i) + third / 2f;
                text.setColor(i == sel ? onAccent() : Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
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
        private final RectF rect = new RectF();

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
            int col = premium(k, item.tier) ? GOLD : accent();
            float rad = dp(18);
            float pad = dp(14);
            int black = Theme.getColor(Theme.key_windowBackgroundWhiteBlackText);
            int gray = Theme.getColor(Theme.key_windowBackgroundWhiteGrayText);

            rect.set(dp(1), dp(1), w - dp(1), h - dp(4));
            body.setColor(Theme.getColor(Theme.key_windowBackgroundWhite));
            canvas.drawRoundRect(rect, rad, rad, body);
            stroke.setStrokeWidth(dp(1));
            stroke.setColor(premium(k, item.tier) ? withAlpha(GOLD, 0x99) : Theme.getColor(Theme.key_divider));
            canvas.drawRoundRect(rect, rad, rad, stroke);

            // icon
            float ir = dp(26);
            float icx = rtl ? w - pad - ir : pad + ir;
            float icy = (rect.top + rect.bottom) / 2f;
            fill.setColor(withAlpha(col, 0x24));
            canvas.drawCircle(icx, icy, ir, fill);
            text.setColor(col);
            text.setTypeface(bold());
            text.setTextAlign(Paint.Align.CENTER);
            text.setTextSize(dp(k == KIND_USERNAME ? 24 : 13));
            canvas.drawText(k == KIND_USERNAME ? "@" : "888", icx, icy - (text.descent() + text.ascent()) / 2f, text);

            // price + button column
            float btnW = dp(82), btnH = dp(32);
            float btnL = rtl ? pad : w - pad - btnW;
            float btnT = icy + dp(3);
            float colCx = btnL + btnW / 2f;
            String pr = fmt(item.price);
            text.setTypeface(bold());
            text.setTextSize(dp(15));
            text.setTextAlign(Paint.Align.LEFT);
            float rowW = dp(18) + dp(5) + text.measureText(pr);
            float rowL = colCx - rowW / 2f;
            float scy = icy - dp(15);
            drawStar(canvas, rowL + dp(9), scy, dp(8));
            text.setColor(black);
            canvas.drawText(pr, rowL + dp(23), scy - (text.descent() + text.ascent()) / 2f, text);

            rect.set(btnL, btnT, btnL + btnW, btnT + btnH);
            fill.setColor(item.mine ? RED : accent());
            canvas.drawRoundRect(rect, btnH / 2f, btnH / 2f, fill);
            text.setColor(item.mine ? Color.WHITE : onAccent());
            text.setTextSize(dp(13.5f));
            text.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(item.mine ? t("حذف", "Remove") : t("خرید", "Buy"), colCx, rect.centerY() - (text.descent() + text.ascent()) / 2f, text);

            // value + badge
            float textOff = pad + dp(64);
            float anchor = rtl ? w - textOff : textOff;
            float avail = w - textOff - (pad + btnW + dp(10));
            String val = displayValue(k, item.value);
            text.setTypeface(bold());
            float size = dp(19);
            text.setTextSize(size);
            while (text.measureText(val) > avail && size > dp(12)) {
                size -= dp(0.5f);
                text.setTextSize(size);
            }
            text.setTextAlign(rtl ? Paint.Align.RIGHT : Paint.Align.LEFT);
            text.setColor(black);
            canvas.drawText(val, anchor, icy - dp(5), text);

            String lbl = tierLong(k, item.tier);
            text.setTypeface(bold());
            text.setTextSize(dp(10.5f));
            float bw = text.measureText(lbl) + dp(16);
            float bl = rtl ? anchor - bw : anchor;
            rect.set(bl, icy + dp(6), bl + bw, icy + dp(25));
            fill.setColor(withAlpha(col, 0x24));
            canvas.drawRoundRect(rect, dp(10), dp(10), fill);
            text.setColor(col);
            text.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(lbl, rect.centerX(), rect.centerY() - (text.descent() + text.ascent()) / 2f, text);

            if (item.seller != null && item.seller.length() > 0) {
                text.setTypeface(reg());
                text.setTextSize(dp(10.5f));
                text.setColor(gray);
                String sl = item.seller;
                float room = avail - bw - dp(8);
                if (room > dp(40)) {
                    while (sl.length() > 3 && text.measureText(sl) > room) {
                        sl = sl.substring(0, sl.length() - 2);
                    }
                    text.setTextAlign(rtl ? Paint.Align.RIGHT : Paint.Align.LEFT);
                    float sx = rtl ? bl - dp(8) : bl + bw + dp(8);
                    canvas.drawText(sl, sx, rect.centerY() - (text.descent() + text.ascent()) / 2f, text);
                }
            }
        }
    }

    private class ClaimView extends LinearLayout {
        private final TextView preview, status;
        private final TextView btn;

        ClaimView(Context c) {
            super(c);
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_HORIZONTAL);
            setPadding(dp(20), dp(24), dp(20), dp(22));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Theme.getColor(Theme.key_windowBackgroundWhite));
            bg.setCornerRadius(dp(18));
            bg.setStroke(dp(1), Theme.getColor(Theme.key_divider));
            setBackground(bg);

            TextView head = new TextView(c);
            head.setText(t("ثبت آیدی کلکسیونی", "Claim a collectible ID"));
            head.setTextSize(17);
            head.setTypeface(bold());
            head.setGravity(Gravity.CENTER);
            head.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
            addView(head, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView note = new TextView(c);
            note.setText(t("آیدی دلخواهت را در کادر بالا بنویس. با پرداخت " + fmt(CLAIM_PRICE) + " استارز، همان لحظه به‌عنوان آیدی کلکسیونی به حساب تو اضافه و فعال می‌شود.",
                    "Type the ID you want above. Pay " + CLAIM_PRICE + " Stars and it is added to your account and activated right away as a collectible username."));
            note.setTextSize(13);
            note.setTypeface(reg());
            note.setGravity(Gravity.CENTER);
            note.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
            LayoutParams nlp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nlp.topMargin = dp(8);
            addView(note, nlp);

            preview = new TextView(c);
            preview.setTextSize(24);
            preview.setTypeface(bold());
            preview.setGravity(Gravity.CENTER);
            preview.setTextColor(accent());
            LayoutParams plp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            plp.topMargin = dp(20);
            addView(preview, plp);

            status = new TextView(c);
            status.setTextSize(13.5f);
            status.setTypeface(reg());
            status.setGravity(Gravity.CENTER);
            LayoutParams slp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = dp(6);
            addView(status, slp);

            LayoutParams prlp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            prlp.topMargin = dp(16);
            addView(priceRow(c, CLAIM_PRICE, 16), prlp);

            btn = new TextView(c);
            btn.setText(t("پرداخت و فعال‌سازی", "Pay & activate"));
            btn.setTextSize(14.5f);
            btn.setTypeface(bold());
            btn.setTextColor(onAccent());
            btn.setGravity(Gravity.CENTER);
            btn.setPadding(dp(28), 0, dp(28), 0);
            GradientDrawable bb = new GradientDrawable();
            bb.setColor(accent());
            bb.setCornerRadius(dp(22));
            btn.setBackground(bb);
            btn.setOnClickListener(v -> {
                if (btn.isEnabled()) {
                    AndroidUtilities.hideKeyboard(searchEdit);
                    confirmClaim();
                }
            });
            LayoutParams blp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
            blp.topMargin = dp(16);
            addView(btn, blp);
        }

        void bind() {
            boolean has = claimName.length() > 0;
            preview.setText("@" + claimName);
            preview.setAlpha(has ? 1f : 0.35f);
            int gray = Theme.getColor(Theme.key_windowBackgroundWhiteGrayText);
            String txt;
            int color = gray;
            boolean ok = false;
            switch (claimStatus) {
                case 1:
                    txt = t("در حال بررسی...", "Checking...");
                    break;
                case 2:
                    txt = t("✓ این آیدی آزاد است", "✓ This ID is available");
                    color = 0xFF2E9E5B;
                    ok = true;
                    break;
                case 3:
                    txt = t("این آیدی قبلاً گرفته شده", "This ID is already taken");
                    color = RED;
                    break;
                case 4:
                    txt = t("آیدی باید ۵ تا ۳۲ حرف انگلیسی، عدد یا _ باشد و با حرف شروع شود", "5-32 characters: letters, digits or _ ; must start with a letter");
                    color = RED;
                    break;
                case 5:
                    txt = t("آزاد بودن آیدی هنگام پرداخت بررسی می‌شود", "Availability is checked when you pay");
                    ok = true;
                    break;
                default:
                    txt = t("آیدی را در کادر بالا بنویسید", "Type an ID in the box above");
                    break;
            }
            status.setText(txt);
            status.setTextColor(color);
            btn.setEnabled(ok);
            btn.setAlpha(ok ? 1f : 0.45f);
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
            title.setTypeface(bold());
            title.setGravity(Gravity.CENTER);
            title.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
            LayoutParams tlp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = dp(10);
            addView(title, tlp);
            sub = new TextView(c);
            sub.setTextSize(14);
            sub.setTypeface(reg());
            sub.setGravity(Gravity.CENTER);
            sub.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
            LayoutParams slp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = dp(6);
            addView(sub, slp);
            btn = new TextView(c);
            btn.setTextSize(14.5f);
            btn.setTypeface(bold());
            btn.setTextColor(onAccent());
            btn.setGravity(Gravity.CENTER);
            btn.setPadding(dp(26), 0, dp(26), 0);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(accent());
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
        private final int[] palette = {GOLD, 0xFF2ED18A, 0xFFE5484D, 0xFF3B82F6};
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
                color[i] = r.nextInt(3) == 0 ? accent() : palette[r.nextInt(palette.length)];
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
