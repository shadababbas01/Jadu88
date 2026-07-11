package com.example.paymentpanel;

/**
 * Central, environment-configurable backend configuration.
 *
 * IMPORTANT: "localhost" on an Android device refers to the device itself, NOT the
 * developer machine running the backend. When pointing at a locally-running backend:
 *   - Android emulator: use http://10.0.2.2:2350
 *   - Physical device : use your machine's LAN IP, e.g. http://192.168.1.10:2350
 * Never ship "localhost".
 *
 * All admin endpoints are assumed to live on the same host:port. Change BASE_URL only.
 * BASE_URL remains the project's single environment switch for all admin endpoints.
 */
public final class Config {

    private Config() {}

    // Single configurable host:port for every admin API.
    public static volatile String BASE_URL = "https://api-staging.testapi440.xyz:2350";

    public static String loginUrl() {
        return BASE_URL + "/v1/admin/login";
    }

    public static String fcmRegisterUrl() {
        return BASE_URL + "/v1/admin/fcm-register";
    }

    public static String withdrawRequestsUrl() {
        return BASE_URL + "/v1/admin/messages/withdraw-requests?status=pending";
    }

    public static String messagesCreateUrl() {
        return BASE_URL + "/v1/admin/messages/create";
    }

    public static String createWithdrawalUrl() {
        return BASE_URL + "/v1/admin/messages/create-withdrawal";
    }
}
