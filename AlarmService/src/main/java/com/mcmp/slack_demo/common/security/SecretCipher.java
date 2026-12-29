package com.mcmp.slack_demo.common.security;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.jasypt.encryption.pbe.StandardPBEStringEncryptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Encrypts sensitive credentials (Slack OAuth tokens, channel IDs, SMTP app passwords) at rest
 * using AES-256-GCM with an environment-supplied key. Transparently decrypts legacy Jasypt
 * (PBEWITHMD5ANDDES) and legacy plaintext values on read to preserve backward compatibility
 * with existing database rows.
 */
@Slf4j
@Component
public class SecretCipher {

    public static final String V2_PREFIX = "v2:";
    private static final String AES_GCM_ALGO = "AES/GCM/NoPadding";
    private static final int GCM_IV_LENGTH = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final String DEFAULT_DEV_KEY = "mcmp-alarm-dev-encryption-key";

    private final SecureRandom secureRandom = new SecureRandom();
    private final String rawKeyMaterial;
    private final SecretKeySpec aesKey;

    public SecretCipher(
            @Value("${alarm.crypto.key:${ALARM_ENCRYPTION_KEY:}}") String encryptionKey,
            @Value("${alarm.auth.api-key:${ALARM_API_KEY:}}") String fallbackApiKey) {
        if (encryptionKey != null && !encryptionKey.isBlank()) {
            this.rawKeyMaterial = encryptionKey;
        } else if (fallbackApiKey != null && !fallbackApiKey.isBlank()) {
            this.rawKeyMaterial = fallbackApiKey;
        } else {
            this.rawKeyMaterial = DEFAULT_DEV_KEY;
        }
        this.aesKey = deriveAes256Key(this.rawKeyMaterial);
    }

    @PostConstruct
    void warnIfWeakDefaultKey() {
        if (DEFAULT_DEV_KEY.equals(rawKeyMaterial)
                || AlarmAuthProperties.DEFAULT_API_KEY.equals(rawKeyMaterial)) {
            log.warn(
                    "AlarmService SecretCipher is using a default encryption key. "
                            + "Set ALARM_ENCRYPTION_KEY to a strong secret in production.");
        }
    }

    public String encrypt(String plaintext) {
        if (plaintext == null || plaintext.isEmpty()) {
            return plaintext;
        }
        try {
            byte[] iv = new byte[GCM_IV_LENGTH];
            secureRandom.nextBytes(iv);

            Cipher cipher = Cipher.getInstance(AES_GCM_ALGO);
            cipher.init(Cipher.ENCRYPT_MODE, aesKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));

            byte[] combined = new byte[iv.length + ciphertext.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(ciphertext, 0, combined, iv.length, ciphertext.length);

            return V2_PREFIX + Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to encrypt secret", e);
        }
    }

    public String decrypt(String stored) {
        if (stored == null || stored.isEmpty()) {
            return stored;
        }
        if (stored.startsWith(V2_PREFIX)) {
            return decryptV2(stored.substring(V2_PREFIX.length()));
        }
        // Backward compatibility for existing rows encrypted with legacy Jasypt ("mcmp"/PBEWITHMD5ANDDES)
        // or stored in plaintext (legacy mail_info.mail_password).
        try {
            StandardPBEStringEncryptor legacy = new StandardPBEStringEncryptor();
            legacy.setPassword("mcmp");
            legacy.setAlgorithm("PBEWITHMD5ANDDES");
            return legacy.decrypt(stored);
        } catch (Exception ignored) {
            return stored;
        }
    }

    public static String maskSecret(String secret) {
        if (secret == null || secret.isEmpty()) {
            return "";
        }
        if (secret.length() <= 8) {
            return "********";
        }
        return "****" + secret.substring(secret.length() - 4);
    }

    private String decryptV2(String base64Payload) {
        try {
            byte[] combined = Base64.getDecoder().decode(base64Payload);
            if (combined.length <= GCM_IV_LENGTH) {
                throw new IllegalArgumentException("Corrupted v2 ciphertext");
            }
            byte[] iv = new byte[GCM_IV_LENGTH];
            byte[] ciphertext = new byte[combined.length - GCM_IV_LENGTH];
            System.arraycopy(combined, 0, iv, 0, GCM_IV_LENGTH);
            System.arraycopy(combined, GCM_IV_LENGTH, ciphertext, 0, ciphertext.length);

            Cipher cipher = Cipher.getInstance(AES_GCM_ALGO);
            cipher.init(Cipher.DECRYPT_MODE, aesKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] plain = cipher.doFinal(ciphertext);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to decrypt v2 secret", e);
        }
    }

    private static SecretKeySpec deriveAes256Key(String material) {
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            byte[] keyBytes = sha256.digest(material.getBytes(StandardCharsets.UTF_8));
            return new SecretKeySpec(keyBytes, "AES");
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
