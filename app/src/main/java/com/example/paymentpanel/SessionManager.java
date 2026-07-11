package com.example.paymentpanel;

import android.content.Context;

import java.util.UUID;

/** Central owner of the encrypted login session and installation-specific identifier. */
public final class SessionManager {

    private static final String ACCESS_TOKEN = "access_token";
    private static final String REFRESH_TOKEN = "refresh_token";
    private static final String USER_ID = "logged_in_user_id";
    private static final String USERNAME = "username";
    private static final String USER_TYPE = "user_type";
    private static final String IS_LOGGED_IN = "is_logged_in";
    private static final String INSTALLATION_ID = "installation_id";

    private static volatile SessionManager instance;
    private final SecurePreferences securePreferences;

    private SessionManager(Context context) {
        securePreferences = new SecurePreferences(context);
    }

    public static void initialize(Context context) {
        if (instance == null) {
            synchronized (SessionManager.class) {
                if (instance == null) instance = new SessionManager(context);
            }
        }
    }

    public static SessionManager get() {
        if (instance == null) throw new IllegalStateException("SessionManager is not initialized");
        return instance;
    }

    public synchronized boolean saveSession(LoginData data) {
        if (data == null || data.token == null || data.token.trim().isEmpty()) return false;
        boolean saved = securePreferences.putString(ACCESS_TOKEN, data.token);
        saved &= securePreferences.putString(REFRESH_TOKEN, data.refreshToken);
        saved &= securePreferences.putString(USER_ID, data.id);
        saved &= securePreferences.putString(USERNAME, data.username);
        saved &= securePreferences.putString(USER_TYPE, data.userType);
        saved &= securePreferences.putString(IS_LOGGED_IN, "true");
        if (!saved) clearSession();
        return saved;
    }

    public boolean hasUsableSession() {
        String token = getAccessToken();
        return "true".equals(securePreferences.getString(IS_LOGGED_IN))
                && token != null && !token.trim().isEmpty();
    }

    public String getAccessToken() {
        return valueOrEmpty(securePreferences.getString(ACCESS_TOKEN));
    }

    public String getRefreshToken() {
        return valueOrEmpty(securePreferences.getString(REFRESH_TOKEN));
    }

    public String getUsername() {
        return valueOrEmpty(securePreferences.getString(USERNAME));
    }

    public String getUserType() {
        return valueOrEmpty(securePreferences.getString(USER_TYPE));
    }

    public synchronized String getOrCreateInstallationId() {
        String current = securePreferences.getString(INSTALLATION_ID);
        if (current != null && !current.isEmpty()) return current;
        String generated = UUID.randomUUID().toString();
        return securePreferences.putString(INSTALLATION_ID, generated) ? generated : "";
    }

    public void clearSession() {
        securePreferences.remove(
                ACCESS_TOKEN, REFRESH_TOKEN, USER_ID, USERNAME, USER_TYPE, IS_LOGGED_IN);
    }

    private static String valueOrEmpty(String value) {
        return value == null ? "" : value;
    }
}
