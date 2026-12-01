package com.yisheng.mt;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicLong;

import org.json.JSONArray;
import org.json.JSONObject;

/** Online English-to-Chinese translation through Baidu's General Text Translation API. */
public final class OnlineTranslator {

    private static final String ENDPOINT =
            "https://fanyi-api.baidu.com/api/trans/vip/translate";
    private static final int MAX_QUERY_CHARS = 1000;
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private static final AtomicLong LAST_SALT = new AtomicLong(0L);

    private final String appId;
    private final String secret;
    private final int timeoutMs;
    private final long minRequestIntervalMs;
    private volatile long lastRequestAtMs;
    private volatile boolean locallyRateLimited;

    /** Standard plan (1 QPS) by default. */
    public OnlineTranslator(String appId, String secret, int timeoutMs) {
        this(appId, secret, timeoutMs, 1100L);
    }

    /** @param minRequestIntervalMs local pacing: 1100L standard plan (1 QPS), 110L advanced plan (10 QPS). */
    public OnlineTranslator(String appId, String secret, int timeoutMs, long minRequestIntervalMs) {
        this.appId = appId == null ? "" : appId.trim();
        this.secret = secret == null ? "" : secret.trim();
        this.timeoutMs = Math.max(1000, timeoutMs);
        this.minRequestIntervalMs = Math.max(50L, minRequestIntervalMs);
    }

    public boolean configured() {
        return !appId.isEmpty() && !secret.isEmpty();
    }

    /** True when this call was skipped locally to stay within the standard plan's QPS. */
    public boolean wasLocallyRateLimited() {
        return locallyRateLimited;
    }

    /** Returns translated text, or null for API/network errors so the caller can use offline MT. */
    public synchronized String translate(String text) {
        locallyRateLimited = false;
        if (!configured() || text == null) {
            return null;
        }
        String q = text.trim();
        if (q.isEmpty()) {
            return "";
        }
        if (q.codePointCount(0, q.length()) > MAX_QUERY_CHARS) {
            return null;
        }

        long now = System.nanoTime() / 1000000L;
        if (lastRequestAtMs != 0L && now - lastRequestAtMs < minRequestIntervalMs) {
            locallyRateLimited = true;
            return null;
        }
        lastRequestAtMs = now;

        HttpURLConnection connection = null;
        OutputStream output = null;
        InputStream input = null;
        try {
            String salt = nextSalt();
            String sign = md5(appId + q + salt + secret);
            String body = "q=" + form(q)
                    + "&from=en&to=zh"
                    + "&appid=" + form(appId)
                    + "&salt=" + form(salt)
                    + "&sign=" + form(sign);

            connection = (HttpURLConnection) URI.create(ENDPOINT).toURL().openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(timeoutMs);
            connection.setReadTimeout(timeoutMs);
            connection.setDoOutput(true);
            connection.setUseCaches(false);
            connection.setRequestProperty("Content-Type",
                    "application/x-www-form-urlencoded; charset=UTF-8");
            connection.setRequestProperty("Accept", "application/json");
            byte[] payload = body.getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(payload.length);
            output = connection.getOutputStream();
            output.write(payload);
            output.close();
            output = null;

            int status = connection.getResponseCode();
            input = status >= 200 && status < 300
                    ? connection.getInputStream() : connection.getErrorStream();
            if (input == null) {
                return null;
            }
            String response = readAll(input);
            input.close();
            input = null;
            if (status < 200 || status >= 300) {
                return null;
            }
            return parse(response);
        } catch (Exception e) {
            return null;
        } finally {
            closeQuietly(output);
            closeQuietly(input);
            // Do not disconnect after a fully consumed response; HttpURLConnection can reuse keep-alive.
        }
    }

    private static String nextSalt() {
        long candidate = System.currentTimeMillis();
        while (true) {
            long previous = LAST_SALT.get();
            long next = Math.max(candidate, previous + 1L);
            if (LAST_SALT.compareAndSet(previous, next)) {
                return String.valueOf(next);
            }
        }
    }

    private static String form(String value) throws Exception {
        return URLEncoder.encode(value, "UTF-8");
    }

    private static String parse(String json) {
        try {
            JSONObject object = new JSONObject(json);
            if (object.has("error_code") && !object.isNull("error_code")) {
                return null;
            }
            JSONArray results = object.optJSONArray("trans_result");
            if (results == null || results.length() == 0) {
                return null;
            }
            StringBuilder translated = new StringBuilder();
            for (int i = 0; i < results.length(); i++) {
                String dst = results.optJSONObject(i) == null
                        ? "" : results.optJSONObject(i).optString("dst", "");
                if (!dst.isEmpty()) {
                    if (translated.length() > 0) {
                        translated.append('\n');
                    }
                    translated.append(dst);
                }
            }
            return translated.length() == 0 ? null : translated.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private static String md5(String value) throws Exception {
        byte[] digest = MessageDigest.getInstance("MD5")
                .digest(value.getBytes(StandardCharsets.UTF_8));
        char[] hex = new char[digest.length * 2];
        final char[] digits = "0123456789abcdef".toCharArray();
        for (int i = 0; i < digest.length; i++) {
            int b = digest[i] & 0xff;
            hex[i * 2] = digits[b >>> 4];
            hex[i * 2 + 1] = digits[b & 0x0f];
        }
        return new String(hex);
    }

    private static String readAll(InputStream input) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int total = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            total += count;
            if (total > MAX_RESPONSE_BYTES) {
                throw new IllegalStateException("Baidu response too large");
            }
            output.write(buffer, 0, count);
        }
        return new String(output.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void closeQuietly(java.io.Closeable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (Exception ignored) {
                // Best-effort cleanup.
            }
        }
    }
}
