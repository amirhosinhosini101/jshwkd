package org.telegram.ui;

import android.app.Activity;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.messenger.browser.Browser;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_account;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.BulletinFactory;

/**
 * Withdraw channel Stars revenue (same server flow as ChannelMonetizationLayout.initWithdraw),
 * reusable from any screen. Asks for the 2FA password, then opens the withdrawal url.
 */
public class StarsWithdrawHelper {

    public static void start(BaseFragment fragment, int currentAccount, long dialogId, long amount, Runnable onDone) {
        if (fragment == null || fragment.getParentActivity() == null) return;
        final TwoStepVerificationActivity passwordFragment = new TwoStepVerificationActivity();
        passwordFragment.setDelegate(1, password -> request(fragment, currentAccount, dialogId, amount, password, passwordFragment, onDone));
        passwordFragment.preload(() -> fragment.presentFragment(passwordFragment));
    }

    private static void request(BaseFragment fragment, int currentAccount, long dialogId, long amount, TLRPC.InputCheckPasswordSRP password, TwoStepVerificationActivity passwordFragment, Runnable onDone) {
        final Activity parentActivity = fragment.getParentActivity();
        if (parentActivity == null) return;

        TLRPC.TL_payments_getStarsRevenueWithdrawalUrl req = new TLRPC.TL_payments_getStarsRevenueWithdrawalUrl();
        req.ton = false;
        req.peer = MessagesController.getInstance(currentAccount).getInputPeer(dialogId);
        req.password = password != null ? password : new TLRPC.TL_inputCheckPasswordEmpty();
        req.flags |= 2;
        req.amount = amount;

        ConnectionsManager.getInstance(currentAccount).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (error != null) {
                if ("PASSWORD_MISSING".equals(error.text) || error.text.startsWith("PASSWORD_TOO_FRESH_") || error.text.startsWith("SESSION_TOO_FRESH_")) {
                    passwordFragment.needHideProgress();
                    AlertDialog.Builder builder = new AlertDialog.Builder(parentActivity);
                    builder.setTitle(LocaleController.getString(R.string.EditAdminTransferAlertTitle));
                    builder.setMessage(AndroidUtilities.replaceTags(LocaleController.getString(R.string.WithdrawChannelAlertText)));
                    if ("PASSWORD_MISSING".equals(error.text)) {
                        builder.setPositiveButton(LocaleController.getString(R.string.EditAdminTransferSetPassword), (d, i) -> fragment.presentFragment(new TwoStepVerificationSetupActivity(TwoStepVerificationSetupActivity.TYPE_INTRO, null)));
                        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
                    } else {
                        builder.setNegativeButton(LocaleController.getString(R.string.OK), null);
                    }
                    passwordFragment.showDialog(builder.create());
                } else if ("SRP_ID_INVALID".equals(error.text)) {
                    TL_account.getPassword getPasswordReq = new TL_account.getPassword();
                    ConnectionsManager.getInstance(currentAccount).sendRequest(getPasswordReq, (response2, error2) -> AndroidUtilities.runOnUIThread(() -> {
                        if (error2 == null) {
                            TL_account.Password currentPassword = (TL_account.Password) response2;
                            passwordFragment.setCurrentPasswordInfo(null, currentPassword);
                            TwoStepVerificationActivity.initPasswordNewAlgo(currentPassword);
                            request(fragment, currentAccount, dialogId, amount, passwordFragment.getNewSrpPassword(), passwordFragment, onDone);
                        }
                    }), ConnectionsManager.RequestFlagWithoutLogin);
                } else {
                    passwordFragment.needHideProgress();
                    passwordFragment.finishFragment();
                    BulletinFactory.showError(error);
                }
            } else {
                passwordFragment.needHideProgress();
                passwordFragment.finishFragment();
                if (response instanceof TLRPC.TL_payments_starsRevenueWithdrawalUrl) {
                    Browser.openUrl(parentActivity, ((TLRPC.TL_payments_starsRevenueWithdrawalUrl) response).url);
                }
                if (onDone != null) onDone.run();
            }
        }));
    }
}
