package com.example.paymentpanel;

import android.annotation.SuppressLint;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.net.http.SslError;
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
import com.google.android.gms.tasks.OnCompleteListener;
import com.google.android.gms.tasks.Task;
import com.google.firebase.messaging.FirebaseMessaging;

import androidx.appcompat.app.AppCompatActivity;

import android.provider.Settings;
import android.util.Log;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import org.json.JSONObject;

public class MainActivity extends AppCompatActivity {

    private static final String TAG = "JaduWebView";
    private static final String WEBSITE_URL = "https://ag.jadu88.live/login";

    private WebView webView;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String deviceId = Settings.Secure.getString(
                getContentResolver(),
                Settings.Secure.ANDROID_ID
        );

        Log.d("DEVICE_ID", deviceId);

        System.out.println("DEVICE_ID = " + deviceId);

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
                Log.d("LOGIN_TOKEN", "Token received in onLoginSuccess: " + token);
                ApiSender.setAuthToken(token);
                registerFcmToken(token, token);
                // Start withdrawal polling
                WithdrawalManager.init(getApplicationContext());
                WithdrawalManager.startPolling();
                
                FirebaseMessaging.getInstance().getToken().addOnCompleteListener(task -> {
                    if (task.isSuccessful()) {
                        String fcmToken = task.getResult();
//                        registerFcmToken(token, fcmToken);
                    }
                });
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
                view.evaluateJavascript(
                        "(function(){return !!(document.body && document.body.innerText.trim().length) || "
                                + "!!(document.getElementById('root') && document.getElementById('root').children.length);})()",
                        rendered -> {
                            if ("true".equals(rendered)) {
                                Log.e(TAG, "Page has visible DOM content: " + url);
                            } else {
                                Log.e(TAG, "Page loaded but document/root has no visible content: " + url);
                            }
                        }
                );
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
            public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse errorResponse) {
                super.onReceivedHttpError(view, request, errorResponse);
                if (request.isForMainFrame()) {
                    Log.e(TAG, "Main frame HTTP error " + errorResponse.getStatusCode()
                            + " url=" + request.getUrl());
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
            Log.e(TAG, "Block network loads: " + webSettings.getBlockNetworkLoads());
            Log.e(TAG, "Loading URL: " + WEBSITE_URL);
            webView.loadUrl(WEBSITE_URL);
        });

        new Handler(Looper.getMainLooper()).postDelayed(() -> Log.e(
                TAG,
                "Delayed WebView state url=" + webView.getUrl()
                        + " progress=" + webView.getProgress()
                        + " title=" + webView.getTitle()
        ), 5000);
    }

    private void registerFcmToken(String authToken, String fcmToken) {
        new Thread(() -> {
            try {
                URL url = new URL("https://api-staging.testapi440.xyz:2350/v1/admin/fcm-register");
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("PUT");
                conn.setRequestProperty("fcmToken", fcmToken); // Pass as header
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setDoOutput(true);

                JSONObject json = new JSONObject();

                OutputStream os = conn.getOutputStream();
                os.write(json.toString().getBytes("UTF-8"));
                os.close();

                int responseCode = conn.getResponseCode();
                Log.d("FCM_REGISTER", "Request Token: " + authToken);
                Log.d("FCM_REGISTER", "Response Code: " + responseCode);

                if (responseCode != 200) {
                    java.io.InputStream errorStream = conn.getErrorStream();
                    if (errorStream != null) {
                        java.util.Scanner s = new java.util.Scanner(errorStream).useDelimiter("\\A");
                        String errorBody = s.hasNext() ? s.next() : "";
                        Log.e("FCM_REGISTER", "Error Response: " + errorBody);
                    }
                }
                conn.disconnect();
            } catch (Exception e) {
                Log.e("FCM_REGISTER", "Exception: " + e.getMessage());
            }
        }).start();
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
