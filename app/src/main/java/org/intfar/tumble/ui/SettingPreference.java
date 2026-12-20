package org.intfar.tumble.ui;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Bundle;
import android.preference.EditTextPreference;
import android.util.AttributeSet;
import org.intfar.tumble.core.InvalidSettingException;
import org.intfar.tumble.core.Setting;

/** Edits one setting. A value that's refused stays on the screen, along with the reason. */
@SuppressWarnings("deprecation") // The replacement is a library; this app has none.
public final class SettingPreference extends EditTextPreference {
    public SettingPreference(Context context, AttributeSet attributes) {
        super(context, attributes);
    }

    @Override
    protected void showDialog(Bundle state) {
        super.showDialog(state);
        // Android's own listener would close the dialog whatever the value is.
        AlertDialog dialog = (AlertDialog) getDialog();
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                Setting.byKey(getKey()).normalize(getEditText().getText().toString());
                onClick(dialog, DialogInterface.BUTTON_POSITIVE);
                dialog.dismiss();
            } catch (InvalidSettingException e) {
                String rule = e.rule();
                getEditText().setError(
                        Character.toUpperCase(rule.charAt(0)) + rule.substring(1));
            }
        });
    }
}
