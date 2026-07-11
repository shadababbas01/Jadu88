package com.example.paymentpanel;

import org.json.JSONObject;

public final class LoginData {
    public final String id;
    public final String userType;
    public final String email;
    public final String uniqueId;
    public final String username;
    public final boolean passwordReset;
    public final String token;
    public final String refreshToken;
    public final String website;
    public final String timeZone;
    public final String currency;
    public final String status;

    private LoginData(JSONObject json) {
        id = json.optString("_id", "");
        userType = json.optString("userType", "");
        email = json.optString("email", "");
        uniqueId = json.optString("uniqueId", "");
        username = json.optString("username", "");
        passwordReset = json.optBoolean("isPasswordReset", false);
        token = json.optString("token", "");
        refreshToken = json.optString("refresh_token", "");
        website = json.optString("website", "");
        timeZone = json.optString("timeZone", "");
        currency = json.optString("currency", "");
        status = json.optString("status", "");
    }

    static LoginData fromJson(JSONObject json) {
        return json == null ? null : new LoginData(json);
    }
}
