package com.example.paymentpanel;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.lifecycle.ViewModelProvider;

import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.google.firebase.messaging.FirebaseMessaging;

/** Native username/password entry point backed by the admin login REST API. */
public final class MainActivity extends AppCompatActivity {

    private static final String TAG = "NativeLogin";

    private TextInputLayout usernameLayout;
    private TextInputLayout passwordLayout;
    private TextInputEditText usernameInput;
    private TextInputEditText passwordInput;
    private Button loginButton;
    private ProgressBar loginProgress;
    private TextView apiError;
    private LoginViewModel viewModel;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        // Android 15 honors the theme opt-out and keeps app content outside the system bars.
        // Android 16 enforces edge-to-edge, so it receives explicit safe-area padding below.
        boolean requiresManualInsets = Build.VERSION.SDK_INT >= 36;
        WindowCompat.setDecorFitsSystemWindows(getWindow(), !requiresManualInsets);
        getWindow().setStatusBarColor(ContextCompat.getColor(this, R.color.merchant_nav));
        getWindow().setNavigationBarColor(ContextCompat.getColor(this, R.color.merchant_nav));
        WindowInsetsControllerCompat barsController =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        barsController.setAppearanceLightStatusBars(false);
        barsController.setAppearanceLightNavigationBars(false);

        SessionManager.initialize(this);
        if (SessionManager.get().hasUsableSession()) {
            onLoginSuccess(SessionManager.get().getAccessToken());
            openDashboard();
            return;
        }

        setContentView(R.layout.activity_main);
        if (requiresManualInsets) applySystemBarInsets();
        bindViews();
        viewModel = new ViewModelProvider(this).get(LoginViewModel.class);
        viewModel.getState().observe(this, this::renderState);

        loginButton.setOnClickListener(view -> submitLogin());
        passwordInput.setOnEditorActionListener((view, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                submitLogin();
                return true;
            }
            return false;
        });
    }

    /** Keeps all login content inside the safe area on enforced edge-to-edge Android versions. */
    private void applySystemBarInsets() {
        View root = findViewById(R.id.loginRoot);
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            androidx.core.graphics.Insets bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                            | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        ViewCompat.requestApplyInsets(root);
    }

    private void bindViews() {
        usernameLayout = findViewById(R.id.usernameLayout);
        passwordLayout = findViewById(R.id.passwordLayout);
        usernameInput = findViewById(R.id.usernameInput);
        passwordInput = findViewById(R.id.passwordInput);
        loginButton = findViewById(R.id.loginButton);
        loginProgress = findViewById(R.id.loginProgress);
        apiError = findViewById(R.id.apiError);
    }

    private void submitLogin() {
        usernameLayout.setError(null);
        passwordLayout.setError(null);
        apiError.setVisibility(View.GONE);

        String username = textOf(usernameInput).trim();
        String password = textOf(passwordInput);
        boolean valid = true;
        if (username.isEmpty()) {
            usernameLayout.setError(getString(R.string.username_required));
            valid = false;
        }
        if (password.isEmpty()) {
            passwordLayout.setError(getString(R.string.password_required));
            valid = false;
        }
        if (!valid) return;
        viewModel.login(username, password);
    }

    private void renderState(LoginViewModel.UiState state) {
        if (state == null) return;
        loginButton.setEnabled(!state.loading);
        usernameInput.setEnabled(!state.loading);
        passwordInput.setEnabled(!state.loading);
        loginProgress.setVisibility(state.loading ? View.VISIBLE : View.GONE);
        loginButton.setText(state.loading ? R.string.signing_in : R.string.sign_in);

        if (!TextUtils.isEmpty(state.error)) {
            apiError.setText(state.error);
            apiError.setVisibility(View.VISIBLE);
        } else {
            apiError.setVisibility(View.GONE);
        }

        if (state.loginData != null) {
            LoginData data = viewModel.consumeSuccess();
            if (data != null) completeLogin(data);
        }
    }

    private void completeLogin(LoginData data) {
        if (!SessionManager.get().saveSession(data)) {
            apiError.setText(R.string.secure_session_save_failed);
            apiError.setVisibility(View.VISIBLE);
            return;
        }
        passwordInput.setText("");
        onLoginSuccess(data.token);
        openDashboard();
    }

    /** Preserves the existing post-login queue and FCM initialization in one reusable method. */
    private void onLoginSuccess(String token) {
        if (token == null || token.trim().isEmpty()) return;
        ApiSender.setAuthToken(token);
        WithdrawalManager.init(getApplicationContext());
        UssdManager.init(getApplicationContext());

        if (PaymentSettingsManager.get().areAllProvidersConfigured()
                && hasPaymentPermissions()) {
            WithdrawalManager.start();
        }

        FirebaseMessaging.getInstance().getToken().addOnCompleteListener(task -> {
            if (task.isSuccessful()) {
                Log.d(TAG, "FCM token: " + task.getResult());
                ApiSender.setFcmToken(task.getResult());
                ApiSender.registerFcm();
            } else {
                Notify.error(TAG, "FCM token could not be loaded");
            }
        });
    }

    private void openDashboard() {
        Intent intent = new Intent(this, DashboardActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(intent);
        finish();
    }

    private boolean hasPaymentPermissions() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE)
                == PackageManager.PERMISSION_GRANTED
                && ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private static String textOf(TextInputEditText input) {
        return input.getText() == null ? "" : input.getText().toString();
    }
}
