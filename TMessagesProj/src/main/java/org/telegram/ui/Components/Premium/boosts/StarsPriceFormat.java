package org.telegram.ui.Components.Premium.boosts;

import org.telegram.messenger.BillingController;

import java.text.NumberFormat;
import java.util.Locale;

/** Gitbin: formats Stars (XTR) prices as "⭐ 250" instead of "XTR 250.00". */
public class StarsPriceFormat {
    public static boolean isStars(String currency) {
        return "XTR".equalsIgnoreCase(currency);
    }

    public static String format(long amount, String currency) {
        if (isStars(currency)) {
            return "\u2B50 " + NumberFormat.getIntegerInstance(Locale.US).format(amount);
        }
        return BillingController.getInstance().formatCurrency(amount, currency);
    }
}
