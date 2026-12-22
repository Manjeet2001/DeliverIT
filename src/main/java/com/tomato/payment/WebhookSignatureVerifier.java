package com.tomato.payment;

import com.tomato.common.error.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.util.StringUtils;

/**
 * Verifies Stripe-style X-Signature headers:
 *   X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")>
 */
public final class WebhookSignatureVerifier {

    private static final String HMAC_SHA256 = "HmacSHA256";

    private WebhookSignatureVerifier() {}

    public static long verifyAndExtractTimestamp(
            String signatureHeader,
            byte[] rawBody,
            String secret,
            long replayWindowSeconds,
            Instant now
    ) {
        if (!StringUtils.hasText(signatureHeader) || !StringUtils.hasText(secret)) {
            throw ApiException.unauthorized("INVALID_WEBHOOK_SIGNATURE", "Missing webhook signature");
        }

        Long timestamp = null;
        List<String> v1Signatures = new ArrayList<>();

        for (String part : signatureHeader.split(",")) {
            String trimmed = part.trim();
            int eq = trimmed.indexOf('=');
            if (eq <= 0 || eq == trimmed.length() - 1) {
                continue;
            }
            String key = trimmed.substring(0, eq).trim();
            String value = trimmed.substring(eq + 1).trim();
            if ("t".equals(key)) {
                try {
                    timestamp = Long.parseLong(value);
                } catch (NumberFormatException ex) {
                    throw ApiException.unauthorized("INVALID_WEBHOOK_SIGNATURE", "Invalid signature timestamp");
                }
            } else if ("v1".equals(key)) {
                v1Signatures.add(value.toLowerCase());
            }
        }

        if (timestamp == null || v1Signatures.isEmpty()) {
            throw ApiException.unauthorized("INVALID_WEBHOOK_SIGNATURE", "Malformed X-Signature header");
        }

        long ageSeconds = Math.abs(now.getEpochSecond() - timestamp);
        if (ageSeconds > replayWindowSeconds) {
            throw ApiException.unauthorized("WEBHOOK_TIMESTAMP_EXPIRED",
                    "Webhook signature timestamp is outside the allowed replay window");
        }

        String expectedHex = computeHmacHex(timestamp, rawBody, secret);
        byte[] expectedBytes = expectedHex.getBytes(StandardCharsets.UTF_8);

        boolean matched = false;
        for (String candidate : v1Signatures) {
            if (MessageDigest.isEqual(expectedBytes, candidate.getBytes(StandardCharsets.UTF_8))) {
                matched = true;
            }
        }

        if (!matched) {
            throw ApiException.unauthorized("INVALID_WEBHOOK_SIGNATURE", "Invalid webhook signature");
        }

        return timestamp;
    }

    public static String computeHmacHex(long timestamp, byte[] rawBody, String secret) {
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_SHA256));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            mac.update(rawBody);
            return HexFormat.of().formatHex(mac.doFinal());
        } catch (NoSuchAlgorithmException | InvalidKeyException ex) {
            throw new IllegalStateException("Unable to compute HMAC-SHA256 signature", ex);
        }
    }
}
