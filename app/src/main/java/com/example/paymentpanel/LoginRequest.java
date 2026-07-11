package com.example.paymentpanel;

import org.json.JSONException;
import org.json.JSONObject;

public final class LoginRequest {
    public final String username;
    public final String password;
    public final String uniqueId;

    public LoginRequest(String username, String password, String uniqueId) {
        this.username = username == null ? "" : username;
        this.password = password == null ? "" : password;
        this.uniqueId = uniqueId == null ? "" : uniqueId;
    }

    JSONObject toJson() throws JSONException {
        JSONObject json = new JSONObject();
        json.put("username", username);
        json.put("password", password);
        json.put("uniqueId", uniqueId);
        return json;
    }
}
