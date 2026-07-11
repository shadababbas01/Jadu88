package com.example.paymentpanel;

import org.json.JSONObject;

public final class LoginResponse {
    public final int subCode;
    public final String message;
    public final LoginData data;
    public final boolean status;

    private LoginResponse(int subCode, String message, LoginData data, boolean status) {
        this.subCode = subCode;
        this.message = message;
        this.data = data;
        this.status = status;
    }

    static LoginResponse fromJson(String body) throws Exception {
        JSONObject json = new JSONObject(body);
        return new LoginResponse(
                json.optInt("subCode", 0),
                json.optString("message", ""),
                LoginData.fromJson(json.optJSONObject("data")),
                json.optBoolean("status", false));
    }

    public boolean isSuccessful() {
        return status && subCode == 200 && data != null
                && data.token != null && !data.token.trim().isEmpty();
    }
}
