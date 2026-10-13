package com.jorteron.motionandroid;

import android.accounts.Account;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;

/**
 * The only class that touches Google Play services. Every call is wrapped in catch (Throwable), so a phone
 * without Play services, a missing OAuth client or a library problem only produces an error message.
 */
final class CloudAuth {
    static final String SCOPE_URL = "https://www.googleapis.com/auth/drive.file";
    static final int RC_SIGN_IN = 9101;

    private CloudAuth() {}

    private static com.google.android.gms.auth.api.signin.GoogleSignInClient client(Context c) {
        com.google.android.gms.auth.api.signin.GoogleSignInOptions o =
                new com.google.android.gms.auth.api.signin.GoogleSignInOptions.Builder(
                        com.google.android.gms.auth.api.signin.GoogleSignInOptions.DEFAULT_SIGN_IN)
                        .requestEmail()
                        .requestScopes(new com.google.android.gms.common.api.Scope(SCOPE_URL))
                        .build();
        return com.google.android.gms.auth.api.signin.GoogleSignIn.getClient(c, o);
    }

    /** Returns null on success, else an error message. */
    static String startSignIn(Activity a) {
        try {
            int av = com.google.android.gms.common.GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(a);
            if (av != com.google.android.gms.common.ConnectionResult.SUCCESS) return "Google Play services not available (code " + av + ")";
            a.startActivityForResult(client(a).getSignInIntent(), RC_SIGN_IN);
            return null;
        } catch (Throwable t) {
            return "Sign-in not available: " + t;
        }
    }

    /** Handles the sign-in result. Returns the account e-mail, or throws with a readable message. */
    static String finishSignIn(Intent data) throws Exception {
        try {
            com.google.android.gms.auth.api.signin.GoogleSignInAccount acc =
                    com.google.android.gms.auth.api.signin.GoogleSignIn.getSignedInAccountFromIntent(data)
                            .getResult(com.google.android.gms.common.api.ApiException.class);
            if (acc == null || acc.getEmail() == null) throw new Exception("No account returned");
            return acc.getEmail();
        } catch (com.google.android.gms.common.api.ApiException e) {
            int code = e.getStatusCode();
            if (code == 10) throw new Exception("Sign-in failed (code 10): the OAuth client is not set up for this app's package name and SHA-1");
            if (code == 12501) throw new Exception("Sign-in cancelled");
            if (code == 7) throw new Exception("Sign-in failed: no network");
            throw new Exception("Sign-in failed (code " + code + ")");
        } catch (Exception e) {
            throw e;
        } catch (Throwable t) {
            throw new Exception("Sign-in failed: " + t);
        }
    }

    static void signOut(Context c) {
        try { client(c).signOut(); } catch (Throwable ignored) {}
        try { client(c).revokeAccess(); } catch (Throwable ignored) {}
    }

    /** Signed-in e-mail kept by Play services across restarts, or null. */
    static String account(Context c) {
        try {
            com.google.android.gms.auth.api.signin.GoogleSignInAccount a =
                    com.google.android.gms.auth.api.signin.GoogleSignIn.getLastSignedInAccount(c);
            return a == null ? null : a.getEmail();
        } catch (Throwable t) { return null; }
    }

    /** Blocking; call off the main thread. Play services caches and refreshes the token. */
    static String token(Context c) throws Exception {
        try {
            com.google.android.gms.auth.api.signin.GoogleSignInAccount a =
                    com.google.android.gms.auth.api.signin.GoogleSignIn.getLastSignedInAccount(c);
            Account acc = a == null ? null : a.getAccount();
            if (acc == null) throw new Exception("Not signed in");
            return com.google.android.gms.auth.GoogleAuthUtil.getToken(c, acc, "oauth2:" + SCOPE_URL);
        } catch (com.google.android.gms.auth.UserRecoverableAuthException e) {
            throw new Exception("Google needs you to sign in again (Settings > Cloud upload)");
        } catch (Exception e) {
            throw e;
        } catch (Throwable t) {
            throw new Exception("Auth unavailable: " + t);
        }
    }

    static void clearToken(Context c, String token) {
        try { com.google.android.gms.auth.GoogleAuthUtil.clearToken(c, token); } catch (Throwable ignored) {}
    }
}
