package com.nuvio.tv.core.ordemcerta;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Exact native redirect, no wildcard or external network. PKCE exchange is owned by OcManagedOAuth. */
public final class OcNativeOAuthReturn {
    public static final String URI_EXACT = "dev.workers.danilopagotto2013.ordem-certa-danplus-lab.com.danplus.shield://oauth/callback";
    private OcNativeOAuthReturn() {}
    public static String code(String raw, String expectedState) {
        if (raw == null || raw.length() > 8192 || expectedState == null ||
            !expectedState.matches("[A-Za-z0-9_-]{43}") || !raw.startsWith(URI_EXACT + "?")) return null;
        try {
            URI parsed = new URI(raw);
            if (parsed.getRawFragment() != null || parsed.getRawUserInfo() != null || parsed.getPort() != -1) return null;
            String query = parsed.getRawQuery();
            if (query == null) return null;
            String[] parts = query.split("&", -1);
            if (parts.length != 2) return null;
            String state = null, code = null;
            for (String part : parts) {
                int at = part.indexOf('=');
                if (at < 1) return null;
                String name = part.substring(0, at);
                String value = URLDecoder.decode(part.substring(at + 1), "UTF-8");
                if ("state".equals(name) && state == null) state = value;
                else if ("code".equals(name) && code == null) code = value;
                else return null;
            }
            if (state == null || code == null || !MessageDigest.isEqual(
                state.getBytes(StandardCharsets.UTF_8), expectedState.getBytes(StandardCharsets.US_ASCII)) ||
                code.length() < 1 || code.length() > 2048) return null;
            for (int i = 0; i < code.length(); i++) if (code.charAt(i) < '!' || code.charAt(i) > '~') return null;
            return code;
        } catch (Exception invalid) { return null; }
    }
}
