package com.almonium.lexicon.config;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * The signature a publisher or a backend puts on every call to the internal surface: HMAC-SHA256 of
 * "{timestamp}." and the raw body under a secret, no older than five minutes. The publisher secret opens all of it.
 * The asker secret only asks ({@link #verifyAsker}): it is for a machine that reads the dictionary and must not be
 * able to change it, such as a developer's laptop. Without one set, only the publisher secret is accepted.
 */
@Component
public class PublisherSignature {
    static final long MAX_AGE_SECONDS = 300;

    private final String publisherSecret;
    private final String askerSecret;

    public PublisherSignature(
            @Value("${app.lexicon.publisher-secret}") String publisherSecret,
            @Value("${app.lexicon.asker-secret}") String askerSecret) {
        this.publisherSecret = publisherSecret;
        this.askerSecret = askerSecret;
    }

    /** A call that publishes, or takes and reports the words being written: the publisher secret alone. */
    public void verify(long timestamp, String signature, byte[] body) {
        if (!fresh(timestamp) || !signedWith(publisherSecret, timestamp, signature, body)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
    }

    /** A call that asks the dictionary, a word it lacks included: either secret. */
    public void verifyAsker(long timestamp, String signature, byte[] body) {
        if (!fresh(timestamp)
                || !(signedWith(publisherSecret, timestamp, signature, body)
                        || (!askerSecret.isBlank() && signedWith(askerSecret, timestamp, signature, body)))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
    }

    private static boolean fresh(long timestamp) {
        return Math.abs(System.currentTimeMillis() / 1000 - timestamp) <= MAX_AGE_SECONDS;
    }

    private static boolean signedWith(String secret, long timestamp, String signature, byte[] body) {
        String expected = HexFormat.of().formatHex(hmac(secret, timestamp + ".", body));
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), signature.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] hmac(String secret, String prefix, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update(prefix.getBytes(StandardCharsets.UTF_8));
            return mac.doFinal(body);
        } catch (Exception exception) {
            throw new IllegalStateException("Cannot verify the signature", exception);
        }
    }
}
