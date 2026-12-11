package org.telegram.messenger;

import android.app.Dialog;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Applies the app font (built-in or user selected) to every TextView / EditText / SimpleTextView
 * that still uses the system default font. Works event driven: whenever a child view is added
 * to an installed hierarchy it is fixed immediately.
 */
public class FontApplier {

    private static final ViewGroup.OnHierarchyChangeListener LISTENER = new ViewGroup.OnHierarchyChangeListener() {
        @Override
        public void onChildViewAdded(View parent, View child) {
            install(child);
        }

        @Override
        public void onChildViewRemoved(View parent, View child) {
        }
    };

    private static Field simpleTextPaintField;
    private static Method simpleSetTypeface;
    private static boolean simpleLookupDone;

    // The build workflow rewrites every "new TextPaint(" in the project to these factories.
    private static TextPaint withFont(TextPaint p) {
        try {
            Typeface t = AndroidUtilities.getTypeface("fonts/rregular.ttf");
            if (t != null) {
                p.setTypeface(t);
            }
        } catch (Throwable ignore) {
        }
        return p;
    }

    public static TextPaint newTextPaint() {
        return withFont(new TextPaint());
    }

    public static TextPaint newTextPaint(int flags) {
        return withFont(new TextPaint(flags));
    }

    public static TextPaint newTextPaint(Paint src) {
        return new TextPaint(src);
    }

    public static void install(View v) {
        if (v == null) {
            return;
        }
        try {
            applyToView(v);
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                g.setOnHierarchyChangeListener(LISTENER);
                for (int i = 0, n = g.getChildCount(); i < n; i++) {
                    install(g.getChildAt(i));
                }
            }
        } catch (Throwable ignore) {
        }
    }

    public static void installOnDialog(Dialog dialog) {
        if (dialog == null) {
            return;
        }
        try {
            Window w = dialog.getWindow();
            if (w != null) {
                install(w.getDecorView());
            }
        } catch (Throwable ignore) {
        }
    }

    private static void applyToView(View v) {
        if (v instanceof TextView) {
            TextView tv = (TextView) v;
            Typeface tf = tv.getTypeface();
            if (tf == null || tf == Typeface.DEFAULT || tf == Typeface.SANS_SERIF) {
                Typeface t = AndroidUtilities.getTypeface("fonts/rregular.ttf");
                if (t != null) {
                    tv.setTypeface(t);
                }
            } else if (tf == Typeface.DEFAULT_BOLD) {
                Typeface t = AndroidUtilities.getTypeface("fonts/rmedium.ttf");
                if (t != null) {
                    tv.setTypeface(t);
                }
            }
            return;
        }
        // SimpleTextView is not a TextView, so it is handled through reflection
        Class<?> c = v.getClass();
        while (c != null && c != View.class) {
            if ("SimpleTextView".equals(c.getSimpleName())) {
                applyToSimpleTextView(v, c);
                return;
            }
            c = c.getSuperclass();
        }
    }

    private static void applyToSimpleTextView(View v, Class<?> c) {
        try {
            if (!simpleLookupDone) {
                simpleLookupDone = true;
                try {
                    simpleTextPaintField = c.getDeclaredField("textPaint");
                    simpleTextPaintField.setAccessible(true);
                } catch (Throwable ignore) {
                }
                try {
                    simpleSetTypeface = c.getMethod("setTypeface", Typeface.class);
                } catch (Throwable ignore) {
                }
            }
            if (simpleTextPaintField == null || simpleSetTypeface == null) {
                return;
            }
            android.text.TextPaint paint = (android.text.TextPaint) simpleTextPaintField.get(v);
            if (paint != null && paint.getTypeface() == null) {
                Typeface t = AndroidUtilities.getTypeface("fonts/rregular.ttf");
                if (t != null) {
                    simpleSetTypeface.invoke(v, t);
                }
            }
        } catch (Throwable ignore) {
        }
    }
}
