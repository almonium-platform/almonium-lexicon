package com.almonium.lexicon.config;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * The signature a publisher or a backend puts on every call to the internal surface: HMAC-SHA256 of
 * "{timestamp}." and the raw body under the publisher secret, no older than five minutes.
 */
@Component
public class PublisherSignature {
    static final long MAX_AGE_SECONDS = 300;

    private final String publisherSecret;

    public PublisherSignature(@Value("${app.lexicon.publisher-secret}") String publisherSecret) {
        this.publisherSecret = publisherSecret;
    }

    public void verify(long timestamp, String signature, byte[] body) {
        if (Math.abs(System.currentTimeMillis() / 1000 - timestamp) > MAX_AGE_SECONDS
                || !MessageDigest.isEqual(
                        sign(timestamp, body).getBytes(StandardCharsets.UTF_8),
                        signature.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
    }

    /** The signature this backend puts on a call of its own to another backend's internal surface. */
    public String sign(long timestamp, byte[] body) {
        return java.util.HexFormat.of().formatHex(hmac(timestamp + ".", body));
    }

    private byte[] hmac(String prefix, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(publisherSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update(prefix.getBytes(StandardCharsets.UTF_8));
            return mac.doFinal(body);
        } catch (Exception exception) {
            throw new IllegalStateException("Cannot verify the signature", exception);
        }
    }
}
