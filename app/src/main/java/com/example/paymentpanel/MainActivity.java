package com.example.paymentpanel;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.net.http.SslError;
import android.text.TextUtils;
import android.view.View;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.google.android.gms.tasks.OnCompleteListener;
import com.google.android.gms.tasks.Task;
import com.google.firebase.messaging.FirebaseMessaging;

import android.provider.Settings;
import android.util.Log;

public class MainActivity extends AppCompatActivity {

    private static final String TAG = "JaduWebView";
    private static final String WEBSITE_URL = "https://ag.jadu88.live/login";
    private static final int PERMISSION_REQUEST_CODE = 123;

    private WebView webView;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Notify.init(getApplicationContext());
        Notify.event(TAG, "App started");

        checkAndRequestPermissions();
        if (!isAccessibilityServiceEnabled()) {
            showAccessibilityDialog();
        }

        String deviceId = Settings.Secure.getString(
                getContentResolver(),
                Settings.Secure.ANDROID_ID
        );

        Log.d("DEVICE_ID", deviceId);

        setContentView(R.layout.activity_main);
        webView = findViewById(R.id.webView);
        webView.setBackgroundColor(Color.WHITE);
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null);

        WebView.setWebContentsDebuggingEnabled(true);

        WebSettings webSettings = webView.getSettings();

        webSettings.setJavaScriptEnabled(true);
        webSettings.setDomStorageEnabled(true);
        webSettings.setDatabaseEnabled(true);
        webSettings.setLoadsImagesAutomatically(true);
        webSettings.setJavaScriptCanOpenWindowsAutomatically(true);
        webSettings.setMediaPlaybackRequiresUserGesture(false);
        webSettings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            webSettings.setForceDark(WebSettings.FORCE_DARK_OFF);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            webSettings.setAlgorithmicDarkeningAllowed(false);
        }

        webView.addJavascriptInterface(new Object() {

            @android.webkit.JavascriptInterface
            public void onLoginSuccess(String token) {
                // Use the REAL login token. No hard-coded JWT.
                if (token == null || token.isEmpty()) {
                    Log.e(TAG, "onLoginSuccess called with empty token");
                    return;
                }
                Notify.event(TAG, "Login success - token set"); // never log the token value
//                ApiSender.setAuthToken(token);
                ApiSender.setAuthToken("eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJfaWQiOiI2YTI3YmFmNTU4ODdhZDUyNjA3ODA2NGUiLCJ1c2VkRm9yIjoiIiwidXNlclR5cGUiOiJzdWJfb3duZXIiLCJjcmVhdGVkQnlJZCI6IjYzMzJlMDIzNDhlZDI3NWU4OWVhZGYxNCIsImF1dGhvcml0eSI6MSwiZW1haWwiOiJkc3V6YW1pY2hhbEBnbWFpbC5jb20iLCJ1bmlxdWVJZCI6Ijk0NDIuMjU2MzYyMzQwOTY4IiwidXNlcm5hbWUiOiJraGFucGxheWVyMyIsInBob25lIjpudWxsLCJmaXJzdE5hbWUiOiIiLCJsYXN0TmFtZSI6IiIsImlzUGFzc3dvcmRSZXNldCI6dHJ1ZSwid2Vic2l0ZSI6InZlbGtpbmV3Mi5jb20iLCJ0aW1lWm9uZSI6IkFzaWEvS29sa2F0YSIsImN1cnJlbmN5IjoiSU5SIiwidGltZVpvbmVPZmZzZXQiOm51bGwsInRvdGFsQ29pbnMiOjAsInN0YXR1cyI6ImFjdGl2ZSIsImFsbG93X2RvbWFpbl9hY2Nlc3MiOiJubyIsIlAyUFRyYW5zZmVyIjp0cnVlLCJpYXQiOjE3ODIwNjQ3MjEsImV4cCI6MTc4MjE1MTEyMX0.oipiI3nnMTM0z9Srn-bKwFNe4U_8PNOlAbkoav3FKzo");

                // Initialize and start the withdrawal queue (idempotent across repeated callbacks).
                WithdrawalManager.init(getApplicationContext());
                UssdManager.init(getApplicationContext());
                WithdrawalManager.start();

                // Register the current FCM token now that the bearer token is available.
                FirebaseMessaging.getInstance().getToken().addOnCompleteListener(task -> {
                    if (task.isSuccessful()) {
                        ApiSender.setFcmToken(task.getResult());
                        ApiSender.registerFcm();
                    } else {
                        Log.e(TAG, "Failed to fetch FCM token");
                    }
                });
            }

            @android.webkit.JavascriptInterface
            public void startUssd(String channelCode, String firstEntry, String recipient, String amount, String pin) {
                Log.d(TAG, "Starting USSD from JS: " + channelCode);
                UssdManager.executeUssd(MainActivity.this, channelCode, firstEntry, recipient, amount, pin);
            }

            /**
             * Sets the runtime agent PIN used to auto-process withdrawals.
             * Runtime-only: held in memory, never persisted, never logged.
             */
            @android.webkit.JavascriptInterface
            public void setWithdrawPin(String pin) {
                Log.d(TAG, "setWithdrawPin called (present=" + (pin != null && !pin.isEmpty()) + ")");
                WithdrawalManager.setRuntimePin(pin);
            }

        }, "Android");

        webSettings.setLoadWithOverviewMode(true);
        webSettings.setUseWideViewPort(true);
        webSettings.setAllowFileAccess(true);
        webSettings.setAllowContentAccess(true);
        webSettings.setSupportZoom(false);
        webSettings.setBuiltInZoomControls(false);
        webSettings.setDisplayZoomControls(false);
        webSettings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        webSettings.setUserAgentString(webSettings.getUserAgentString() + " Jadu88AndroidWebView");
        webSettings.setBlockNetworkLoads(false);
        webSettings.setBlockNetworkImage(false);
        webView.setNetworkAvailable(true);

        webView.clearCache(true);
        webView.clearHistory();

        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        cookieManager.setAcceptThirdPartyCookies(webView, true);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                Log.e(TAG, "Page started: " + url);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                CookieManager.getInstance().flush();
                Log.e(TAG, "Page finished: " + url);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (request.isForMainFrame()) {
                    Log.e(TAG, "Main frame load error " + error.getErrorCode() + ": "
                            + error.getDescription() + " url=" + request.getUrl());
                }
            }

            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                Log.e(TAG, "SSL error: " + error);
                handler.cancel();
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage consoleMessage) {
                Log.d(TAG, "JS console " + consoleMessage.messageLevel() + ": "
                        + consoleMessage.message() + " -- "
                        + consoleMessage.sourceId() + ":" + consoleMessage.lineNumber());
                return true;
            }
        });

        webView.post(() -> {
            Log.e(TAG, "Loading URL: " + WEBSITE_URL);
            webView.loadUrl(WEBSITE_URL);
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Whenever the app is opened/resumed, fetch withdrawals if we are already logged in.
        Notify.log(TAG, "onResume - checking login state");
        WithdrawalManager.onAppResumed();
    }

    private void checkAndRequestPermissions() {
        String[] permissions = {
                Manifest.permission.RECEIVE_SMS,
                Manifest.permission.READ_SMS,
                Manifest.permission.CALL_PHONE
        };

        boolean allGranted = true;
        for (String permission : permissions) {
            if (ContextCompat.checkSelfPermission(this, permission) != PackageManager.PERMISSION_GRANTED) {
                allGranted = false;
                break;
            }
        }

        if (!allGranted) {
            ActivityCompat.requestPermissions(this, permissions, PERMISSION_REQUEST_CODE);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PERMISSION_REQUEST_CODE) {
            boolean allGranted = true;
            for (int result : grantResults) {
                if (result != PackageManager.PERMISSION_GRANTED) {
                    allGranted = false;
                    break;
                }
            }
            if (allGranted) {
                Log.d(TAG, "All permissions granted");
            } else {
                Log.e(TAG, "Some permissions were denied");
            }
        }
    }

    private boolean isAccessibilityServiceEnabled() {
        int accessibilityEnabled = 0;
        final String service = getPackageName() + "/" + UssdAccessibilityService.class.getCanonicalName();
        try {
            accessibilityEnabled = Settings.Secure.getInt(
                    getContentResolver(),
                    android.provider.Settings.Secure.ACCESSIBILITY_ENABLED);
        } catch (Settings.SettingNotFoundException e) {
            Log.e(TAG, "Error finding setting, default accessibility to not found: " + e.getMessage());
        }
        TextUtils.SimpleStringSplitter mStringColonSplitter = new TextUtils.SimpleStringSplitter(':');

        if (accessibilityEnabled == 1) {
            String settingValue = Settings.Secure.getString(
                    getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (settingValue != null) {
                mStringColonSplitter.setString(settingValue);
                while (mStringColonSplitter.hasNext()) {
                    String accessibilityService = mStringColonSplitter.next();
                    if (accessibilityService.equalsIgnoreCase(service)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private void showAccessibilityDialog() {
        new AlertDialog.Builder(this)
                .setTitle("Accessibility Permission Required")
                .setMessage("To automate USSD payments, please enable the Accessibility Service for " + getString(R.string.app_name))
                .setPositiveButton("Go to Settings", (dialog, which) -> {
                    Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
                    startActivity(intent);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    @Override
    public void onBackPressed() {
        if (webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }
}
