package com.example.paymentpanel;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.View;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.google.android.material.textfield.MaterialAutoCompleteTextView;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

public final class DashboardActivity extends AppCompatActivity {

    private static final int PAYMENT_PERMISSION_REQUEST = 210;
    private static final String STATE_BKASH_SLOT = "bkash_slot";
    private static final String STATE_NAGAD_SLOT = "nagad_slot";

    private MaterialAutoCompleteTextView bkashSimInput;
    private MaterialAutoCompleteTextView nagadSimInput;
    private TextInputLayout bkashSimLayout;
    private TextInputLayout nagadSimLayout;
    private TextInputLayout bkashPinLayout;
    private TextInputLayout nagadPinLayout;
    private TextInputEditText bkashPinInput;
    private TextInputEditText nagadPinInput;
    private Button saveButton;
    private TextView saveStatus;
    private TextView usernameText;
    private TextView deviceText;

    private SimSubscriptionResolver simResolver;
    private int bkashSlot = -1;
    private int nagadSlot = -1;
    private int savedBkashSlot = -1;
    private int savedNagadSlot = -1;
    private String savedBkashPin = "";
    private String savedNagadPin = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setStatusBarColor(ContextCompat.getColor(this, R.color.merchant_blue));
        getWindow().setNavigationBarColor(ContextCompat.getColor(this, R.color.merchant_nav));
        if (!SessionManager.get().hasUsableSession()) {
            returnToLogin();
            return;
        }

        setContentView(R.layout.activity_dashboard);
        simResolver = new SimSubscriptionResolver(this);
        bindViews();
        bindActions();

        Integer storedBkash = PaymentSettingsManager.get()
                .getSelectedSimSlot(PaymentProvider.BKASH);
        Integer storedNagad = PaymentSettingsManager.get()
                .getSelectedSimSlot(PaymentProvider.NAGAD);
        savedBkashSlot = storedBkash == null ? -1 : storedBkash;
        savedNagadSlot = storedNagad == null ? -1 : storedNagad;
        savedBkashPin = PaymentSettingsManager.get().getSavedPin(PaymentProvider.BKASH);
        savedNagadPin = PaymentSettingsManager.get().getSavedPin(PaymentProvider.NAGAD);

        if (savedInstanceState != null) {
            bkashSlot = savedInstanceState.getInt(STATE_BKASH_SLOT, -1);
            nagadSlot = savedInstanceState.getInt(STATE_NAGAD_SLOT, -1);
        } else {
            bkashSlot = savedBkashSlot;
            nagadSlot = savedNagadSlot;
        }
        // Reload from encrypted storage instead of allowing PIN text into saved instance state.
        bkashPinInput.setText(savedBkashPin);
        nagadPinInput.setText(savedNagadPin);

        usernameText.setText(SessionManager.get().getUsername());
        deviceText.setText(getString(R.string.device_name_summary,
                DeviceUtils.getDeviceName(this)));
        requestPaymentPermissionsIfNeeded();
        refreshSimChoices();
        bindChangeTracking();
        updateSaveButtonState();
        if (!isAccessibilityServiceEnabled()) showAccessibilityDialog();
        else if (!Settings.canDrawOverlays(this)) showOverlayPermissionDialog();
        else requestBatteryOptimizationExemptionIfNeeded();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (SessionManager.get().hasUsableSession()
                && PaymentSettingsManager.get().areAllProvidersConfigured()
                && hasPaymentPermissions()) {
            WithdrawalManager.onAppResumed();
        }
        // Re-check after returning from the overlay/battery settings screens (they don't go
        // through onRequestPermissionsResult since they aren't runtime permissions).
        if (isAccessibilityServiceEnabled()) {
            if (!Settings.canDrawOverlays(this)) showOverlayPermissionDialog();
            else requestBatteryOptimizationExemptionIfNeeded();
        }
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        outState.putInt(STATE_BKASH_SLOT, bkashSlot);
        outState.putInt(STATE_NAGAD_SLOT, nagadSlot);
        super.onSaveInstanceState(outState);
    }

    private void bindViews() {
        bkashSimInput = findViewById(R.id.bkashSimInput);
        nagadSimInput = findViewById(R.id.nagadSimInput);
        bkashSimLayout = findViewById(R.id.bkashSimLayout);
        nagadSimLayout = findViewById(R.id.nagadSimLayout);
        bkashPinLayout = findViewById(R.id.bkashPinLayout);
        nagadPinLayout = findViewById(R.id.nagadPinLayout);
        bkashPinInput = findViewById(R.id.bkashPinInput);
        nagadPinInput = findViewById(R.id.nagadPinInput);
        saveButton = findViewById(R.id.saveSettingsButton);
        saveStatus = findViewById(R.id.saveStatus);
        usernameText = findViewById(R.id.dashboardUsername);
        deviceText = findViewById(R.id.dashboardDevice);
    }

    private void bindActions() {
        saveButton.setOnClickListener(view -> saveSettings());
        findViewById(R.id.logoutButton).setOnClickListener(view -> logout());
        findViewById(R.id.accessibilityButton).setOnClickListener(view ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
    }

    private void refreshSimChoices() {
        String[] labels = {simResolver.getSlotLabel(0), simResolver.getSlotLabel(1)};
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                this, android.R.layout.simple_dropdown_item_1line, labels);
        bkashSimInput.setAdapter(adapter);
        nagadSimInput.setAdapter(adapter);
        bkashSimInput.setOnItemClickListener((parent, view, position, id) -> {
            bkashSlot = position;
            onSettingsChanged();
        });
        nagadSimInput.setOnItemClickListener((parent, view, position, id) -> {
            nagadSlot = position;
            onSettingsChanged();
        });
        if (bkashSlot >= 0) bkashSimInput.setText(labels[bkashSlot], false);
        if (nagadSlot >= 0) nagadSimInput.setText(labels[nagadSlot], false);
        updateSaveButtonState();
    }

    private void bindChangeTracking() {
        TextWatcher watcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                onSettingsChanged();
            }
            @Override public void afterTextChanged(Editable s) {}
        };
        bkashPinInput.addTextChangedListener(watcher);
        nagadPinInput.addTextChangedListener(watcher);
    }

    private void onSettingsChanged() {
        saveStatus.setVisibility(View.GONE);
        updateSaveButtonState();
    }

    private void updateSaveButtonState() {
        if (saveButton == null || bkashPinInput == null || nagadPinInput == null) return;
        String bkashPin = textOf(bkashPinInput);
        String nagadPin = textOf(nagadPinInput);
        boolean complete = bkashSlot >= 0 && nagadSlot >= 0
                && !bkashPin.isEmpty() && !nagadPin.isEmpty();
        boolean changed = bkashSlot != savedBkashSlot
                || nagadSlot != savedNagadSlot
                || !bkashPin.equals(savedBkashPin)
                || !nagadPin.equals(savedNagadPin);
        saveButton.setEnabled(complete && changed);
    }

    private void saveSettings() {
        clearErrors();
        String bkashPin = textOf(bkashPinInput);
        String nagadPin = textOf(nagadPinInput);
        boolean valid = true;

        if (bkashSlot < 0) {
            bkashSimLayout.setError(getString(R.string.select_bkash_sim));
            valid = false;
        } else if (!simResolver.resolveSlot(bkashSlot).available) {
            bkashSimLayout.setError(simResolver.resolveSlot(bkashSlot).error);
            valid = false;
        }
        if (nagadSlot < 0) {
            nagadSimLayout.setError(getString(R.string.select_nagad_sim));
            valid = false;
        } else if (!simResolver.resolveSlot(nagadSlot).available) {
            nagadSimLayout.setError(simResolver.resolveSlot(nagadSlot).error);
            valid = false;
        }
        if (TextUtils.isEmpty(bkashPin)) {
            bkashPinLayout.setError(getString(R.string.enter_bkash_pin));
            valid = false;
        }
        if (TextUtils.isEmpty(nagadPin)) {
            nagadPinLayout.setError(getString(R.string.enter_nagad_pin));
            valid = false;
        }
        if (!valid) return;

        saveButton.setEnabled(false);
        boolean saved = PaymentSettingsManager.get()
                .saveSettings(bkashSlot, bkashPin, nagadSlot, nagadPin);
        saveStatus.setText(saved
                ? R.string.payment_settings_saved
                : R.string.payment_settings_save_failed);
        saveStatus.setTextColor(ContextCompat.getColor(this,
                saved ? R.color.merchant_green : R.color.error_red));
        saveStatus.setVisibility(View.VISIBLE);
        if (saved) {
            savedBkashSlot = bkashSlot;
            savedNagadSlot = nagadSlot;
            savedBkashPin = bkashPin;
            savedNagadPin = nagadPin;
            WithdrawalManager.start();
        }
        updateSaveButtonState();
    }

    private void clearErrors() {
        bkashSimLayout.setError(null);
        nagadSimLayout.setError(null);
        bkashPinLayout.setError(null);
        nagadPinLayout.setError(null);
        saveStatus.setVisibility(View.GONE);
    }

    private void logout() {
        WithdrawalManager.onLogout();
        ApiSender.logout();
        SessionManager.get().clearSession();
        PaymentSettingsManager.get().clear();
        bkashPinInput.setText("");
        nagadPinInput.setText("");
        returnToLogin();
    }

    private void returnToLogin() {
        Intent intent = new Intent(this, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(intent);
        finish();
    }

    private void requestPaymentPermissionsIfNeeded() {
        List<String> permissionList = new ArrayList<>();
        permissionList.add(Manifest.permission.CALL_PHONE);
        permissionList.add(Manifest.permission.READ_PHONE_STATE);
        permissionList.add(Manifest.permission.RECEIVE_SMS);
        permissionList.add(Manifest.permission.READ_SMS);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissionList.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        String[] permissions = permissionList.toArray(new String[0]);
        for (String permission : permissions) {
            if (ContextCompat.checkSelfPermission(this, permission)
                    != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, permissions, PAYMENT_PERMISSION_REQUEST);
                return;
            }
        }
    }

    /** One-time prompt so Android does not throttle/kill the background withdrawal pipeline. */
    private void requestBatteryOptimizationExemptionIfNeeded() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm == null || pm.isIgnoringBatteryOptimizations(getPackageName())) return;
        new AlertDialog.Builder(this)
                .setTitle(R.string.battery_optimization_title)
                .setMessage(R.string.battery_optimization_message)
                .setPositiveButton(R.string.open_settings, (dialog, which) -> {
                    Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:" + getPackageName()));
                    startActivity(intent);
                })
                .setNegativeButton(R.string.later, null)
                .show();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PAYMENT_PERMISSION_REQUEST) {
            refreshSimChoices();
            if (hasPaymentPermissions()
                    && PaymentSettingsManager.get().areAllProvidersConfigured()) {
                WithdrawalManager.start();
            }
        }
    }

    private boolean hasPaymentPermissions() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE)
                == PackageManager.PERMISSION_GRANTED
                && ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private boolean isAccessibilityServiceEnabled() {
        String expected = getPackageName() + "/" + UssdAccessibilityService.class.getCanonicalName();
        String enabled = Settings.Secure.getString(
                getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (enabled == null) return false;
        TextUtils.SimpleStringSplitter splitter = new TextUtils.SimpleStringSplitter(':');
        splitter.setString(enabled);
        while (splitter.hasNext()) {
            if (expected.equalsIgnoreCase(splitter.next())) return true;
        }
        return false;
    }

    private void showAccessibilityDialog() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.accessibility_required_title)
                .setMessage(R.string.accessibility_required_message)
                .setPositiveButton(R.string.open_settings, (dialog, which) ->
                        startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /**
     * "Display over other apps" is the reliable, version/OEM-independent exemption from
     * Android's background-activity-start restriction, which otherwise silently blocks the USSD
     * call activity from launching when a withdrawal is triggered by a push while backgrounded.
     */
    private void showOverlayPermissionDialog() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.overlay_required_title)
                .setMessage(R.string.overlay_required_message)
                .setPositiveButton(R.string.open_settings, (dialog, which) ->
                        startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + getPackageName()))))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static String textOf(TextInputEditText input) {
        return input.getText() == null ? "" : input.getText().toString();
    }

}
