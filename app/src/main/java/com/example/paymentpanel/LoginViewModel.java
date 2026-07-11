package com.example.paymentpanel;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

public final class LoginViewModel extends ViewModel {

    public static final class UiState {
        public final boolean loading;
        public final String error;
        public final LoginData loginData;

        private UiState(boolean loading, String error, LoginData loginData) {
            this.loading = loading;
            this.error = error;
            this.loginData = loginData;
        }

        static UiState idle() { return new UiState(false, "", null); }
        static UiState loading() { return new UiState(true, "", null); }
        static UiState error(String message) { return new UiState(false, message, null); }
        static UiState success(LoginData data) { return new UiState(false, "", data); }
    }

    private final AuthRepository repository = new AuthRepository();
    private final MutableLiveData<UiState> state = new MutableLiveData<>(UiState.idle());

    public LiveData<UiState> getState() {
        return state;
    }

    public synchronized void login(String username, String password) {
        UiState current = state.getValue();
        if (current != null && current.loading) return;

        String cleanUsername = username == null ? "" : username.trim();
        String installationId = SessionManager.get().getOrCreateInstallationId();
        if (installationId.isEmpty()) {
            state.setValue(UiState.error("Secure device setup failed. Please restart the app."));
            return;
        }

        state.setValue(UiState.loading());
        repository.login(new LoginRequest(cleanUsername, password, installationId), result -> {
            if (result.isSuccessful()) {
                state.setValue(UiState.success(result.response.data));
            } else {
                state.setValue(UiState.error(result.message));
            }
        });
    }

    public synchronized LoginData consumeSuccess() {
        UiState current = state.getValue();
        if (current == null || current.loginData == null) return null;
        state.setValue(UiState.idle());
        return current.loginData;
    }

    @Override
    protected void onCleared() {
        repository.close();
    }
}
