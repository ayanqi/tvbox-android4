package com.tvbox.android44.feature.live;

import android.view.View;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.StringRes;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.tvbox.android44.R;
import com.tvbox.android44.common.ui.TvUi;
import com.tvbox.android44.data.local.SettingsRepository;

public final class LivePageHeader {
    private LivePageHeader() {}

    public interface OnAddressSaved {
        void onSaved(String address);
    }

    public static void bind(AppCompatActivity activity, @StringRes int title, @StringRes int backDescription,
                            @StringRes int addressLabel, Runnable back, Runnable editAddress) {
        TextView backButton = activity.findViewById(R.id.live_browse_back);
        backButton.setText(title);
        backButton.setContentDescription(activity.getText(backDescription));
        TvUi.leadingIcon(backButton, R.drawable.tv_ic_back);
        backButton.setOnClickListener(view -> back.run());
        TextView source = activity.findViewById(R.id.live_browse_source);
        source.setText(addressLabel);
        if (editAddress == null) {
            source.setClickable(false);
            source.setFocusable(false);
        } else source.setOnClickListener(view -> editAddress.run());
    }

    public static void editAddress(AppCompatActivity activity, @StringRes int title, String address,
                                   OnAddressSaved onSaved) {
        View content = activity.getLayoutInflater().inflate(R.layout.dialog_live_address, null);
        EditText input = content.findViewById(R.id.live_address_value);
        input.setText(address);
        AlertDialog dialog = new AlertDialog.Builder(activity, R.style.TvDialog)
                .setTitle(title)
                .setView(content)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.player_options_save, null)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String value = input.getText().toString().trim();
            if (!SettingsRepository.isValidBaseUrl(value)) {
                input.setError(activity.getText(R.string.live_address_invalid));
                input.requestFocus();
                return;
            }
            dialog.dismiss();
            onSaved.onSaved(value);
        });
    }
}
