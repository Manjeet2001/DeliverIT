package com.tomato.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomato.common.error.ApiException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class WebhookSignatureVerifierTest {

    private static final String SECRET = "whsec_aiopen_r2_test";

    @Test
    void acceptsValidSignatureWithinReplayWindow() {
        Instant now = Instant.ofEpochSecond(1_700_000_100L);
        long timestamp = 1_700_000_000L;
        byte[] body = "{\"id\":\"evt_1\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"123\",\"amount\":10}}".getBytes(StandardCharsets.UTF_8);
        String sig = WebhookSignatureVerifier.computeHmacHex(timestamp, body, SECRET);
        String header = "t=" + timestamp + ",v1=" + sig;

        long extracted = WebhookSignatureVerifier.verifyAndExtractTimestamp(header, body, SECRET, 300, now);
        assertThat(extracted).isEqualTo(timestamp);
    }

    @Test
    void rejectsTamperedPayloadOrForgedSignature() {
        Instant now = Instant.ofEpochSecond(1_700_000_010L);
        long timestamp = 1_700_000_000L;
        byte[] original = "{\"id\":\"evt_1\",\"type\":\"payment.succeeded\"}".getBytes(StandardCharsets.UTF_8);
        byte[] tampered = "{\"id\":\"evt_1\",\"type\":\"payment.succeeded\" }".getBytes(StandardCharsets.UTF_8);
        String sig = WebhookSignatureVerifier.computeHmacHex(timestamp, original, SECRET);
        String header = "t=" + timestamp + ",v1=" + sig;

        assertThatThrownBy(() -> WebhookSignatureVerifier.verifyAndExtractTimestamp(header, tampered, SECRET, 300, now))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("Invalid webhook signature");
    }

    @Test
    void rejectsExpiredTimestampOutsideReplayWindow() {
        Instant now = Instant.ofEpochSecond(1_700_001_000L);
        long oldTimestamp = 1_700_000_000L;
        byte[] body = "{\"id\":\"evt_1\"}".getBytes(StandardCharsets.UTF_8);
        String sig = WebhookSignatureVerifier.computeHmacHex(oldTimestamp, body, SECRET);
        String header = "t=" + oldTimestamp + ",v1=" + sig;

        assertThatThrownBy(() -> WebhookSignatureVerifier.verifyAndExtractTimestamp(header, body, SECRET, 300, now))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("replay window");
    }
}
