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
import android.text.TextUtils;
import android.view.View;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.TextView;
import android.widget.ToggleButton;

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
    private ToggleButton bkashToggle;
    private ToggleButton nagadToggle;
    private View bkashFieldsGroup;
    private View nagadFieldsGroup;
    private Button bkashSaveButton;
    private Button nagadSaveButton;
    private Button startProcessButton;
    private TextView saveStatus;
    private TextView usernameText;
    private TextView deviceText;

    private SimSubscriptionResolver simResolver;
    private final String[] simLabels = new String[2];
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

        bkashToggle.setChecked(PaymentSettingsManager.get().isConfigured(PaymentProvider.BKASH));
        nagadToggle.setChecked(PaymentSettingsManager.get().isConfigured(PaymentProvider.NAGAD));
        bkashFieldsGroup.setVisibility(View.GONE);
        nagadFieldsGroup.setVisibility(View.GONE);

        usernameText.setText(SessionManager.get().getUsername());
        deviceText.setText(getString(R.string.device_name_summary,
                DeviceUtils.getDeviceName(this)));
        requestPaymentPermissionsIfNeeded();
        refreshSimChoices();
        if (!isAccessibilityServiceEnabled()) showAccessibilityDialog();
        else if (!Settings.canDrawOverlays(this)) showOverlayPermissionDialog();
        else requestBatteryOptimizationExemptionIfNeeded();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (SessionManager.get().hasUsableSession()
                && PaymentSettingsManager.get().isAnyProviderConfigured()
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
        bkashToggle = findViewById(R.id.bkashToggle);
        nagadToggle = findViewById(R.id.nagadToggle);
        bkashFieldsGroup = findViewById(R.id.bkashFieldsGroup);
        nagadFieldsGroup = findViewById(R.id.nagadFieldsGroup);
        bkashSaveButton = findViewById(R.id.bkashSaveButton);
        nagadSaveButton = findViewById(R.id.nagadSaveButton);
        startProcessButton = findViewById(R.id.startProcessButton);
        saveStatus = findViewById(R.id.saveStatus);
        usernameText = findViewById(R.id.dashboardUsername);
        deviceText = findViewById(R.id.dashboardDevice);
    }

    private void bindActions() {
        bkashToggle.setOnClickListener(view -> {
            if (bkashToggle.isChecked()) expandProvider(PaymentProvider.BKASH);
            else collapseProvider(PaymentProvider.BKASH);
        });
        nagadToggle.setOnClickListener(view -> {
            if (nagadToggle.isChecked()) expandProvider(PaymentProvider.NAGAD);
            else collapseProvider(PaymentProvider.NAGAD);
        });
        bkashSaveButton.setOnClickListener(view -> saveProvider(PaymentProvider.BKASH));
        nagadSaveButton.setOnClickListener(view -> saveProvider(PaymentProvider.NAGAD));
        startProcessButton.setOnClickListener(view -> {
            if (PaymentSettingsManager.get().isAnyProviderConfigured()) {
                WithdrawalManager.start();
                saveStatus.setText(R.string.processing_started);
                saveStatus.setTextColor(ContextCompat.getColor(this, R.color.merchant_green));
                saveStatus.setVisibility(View.VISIBLE);
            } else {
                saveStatus.setText(R.string.configure_at_least_one);
                saveStatus.setTextColor(ContextCompat.getColor(this, R.color.error_red));
                saveStatus.setVisibility(View.VISIBLE);
            }
        });
        findViewById(R.id.logoutButton).setOnClickListener(view -> logout());
        findViewById(R.id.accessibilityButton).setOnClickListener(view ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
    }

    private void refreshSimChoices() {
        simLabels[0] = simResolver.getSlotLabel(0);
        simLabels[1] = simResolver.getSlotLabel(1);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                this, android.R.layout.simple_dropdown_item_1line, simLabels);
        bkashSimInput.setAdapter(adapter);
        nagadSimInput.setAdapter(adapter);
        bkashSimInput.setOnItemClickListener((parent, view, position, id) -> bkashSlot = position);
        nagadSimInput.setOnItemClickListener((parent, view, position, id) -> nagadSlot = position);
        applyProviderFieldText(PaymentProvider.BKASH);
        applyProviderFieldText(PaymentProvider.NAGAD);
    }

    private void applyProviderFieldText(PaymentProvider provider) {
        if (provider == PaymentProvider.BKASH) {
            if (bkashSlot >= 0) bkashSimInput.setText(simLabels[bkashSlot], false);
        } else {
            if (nagadSlot >= 0) nagadSimInput.setText(simLabels[nagadSlot], false);
        }
    }

    /** Expands a provider's card to show its SIM/PIN/Save fields, reset to the last saved values. */
    private void expandProvider(PaymentProvider provider) {
        if (provider == PaymentProvider.BKASH) {
            bkashSlot = savedBkashSlot;
            bkashPinInput.setText(savedBkashPin);
            applyProviderFieldText(PaymentProvider.BKASH);
            bkashSimLayout.setError(null);
            bkashPinLayout.setError(null);
            bkashFieldsGroup.setVisibility(View.VISIBLE);
        } else {
            nagadSlot = savedNagadSlot;
            nagadPinInput.setText(savedNagadPin);
            applyProviderFieldText(PaymentProvider.NAGAD);
            nagadSimLayout.setError(null);
            nagadPinLayout.setError(null);
            nagadFieldsGroup.setVisibility(View.VISIBLE);
        }
    }

    private void collapseProvider(PaymentProvider provider) {
        if (provider == PaymentProvider.BKASH) bkashFieldsGroup.setVisibility(View.GONE);
        else nagadFieldsGroup.setVisibility(View.GONE);
    }

    private void saveProvider(PaymentProvider provider) {
        boolean isBkash = provider == PaymentProvider.BKASH;
        TextInputLayout simLayout = isBkash ? bkashSimLayout : nagadSimLayout;
        TextInputLayout pinLayout = isBkash ? bkashPinLayout : nagadPinLayout;
        TextInputEditText pinInput = isBkash ? bkashPinInput : nagadPinInput;
        int slot = isBkash ? bkashSlot : nagadSlot;

        simLayout.setError(null);
        pinLayout.setError(null);
        saveStatus.setVisibility(View.GONE);

        String pin = textOf(pinInput);
        boolean valid = true;
        if (slot < 0) {
            simLayout.setError(getString(isBkash ? R.string.select_bkash_sim : R.string.select_nagad_sim));
            valid = false;
        } else if (!simResolver.resolveSlot(slot).available) {
            simLayout.setError(simResolver.resolveSlot(slot).error);
            valid = false;
        }
        if (TextUtils.isEmpty(pin)) {
            pinLayout.setError(getString(isBkash ? R.string.enter_bkash_pin : R.string.enter_nagad_pin));
            valid = false;
        }
        if (!valid) return;

        boolean saved = PaymentSettingsManager.get().saveProviderSettings(provider, slot, pin);
        saveStatus.setText(saved
                ? R.string.payment_settings_saved
                : R.string.payment_settings_save_failed);
        saveStatus.setTextColor(ContextCompat.getColor(this,
                saved ? R.color.merchant_green : R.color.error_red));
        saveStatus.setVisibility(View.VISIBLE);

        if (saved) {
            if (isBkash) {
                savedBkashSlot = slot;
                savedBkashPin = pin;
                bkashToggle.setChecked(true);
                bkashFieldsGroup.setVisibility(View.GONE);
            } else {
                savedNagadSlot = slot;
                savedNagadPin = pin;
                nagadToggle.setChecked(true);
                nagadFieldsGroup.setVisibility(View.GONE);
            }
            // Auto-start only if it's the first time and both are ready, or just let the button handle it?
            // The user requested a button, so I'll keep the button as the main way but maybe
            // auto-start is still okay if it was already running?
            // Actually, let's keep it simple and just let the button or push trigger it.
        }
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
                    && PaymentSettingsManager.get().isAnyProviderConfigured()) {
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
