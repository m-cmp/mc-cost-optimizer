package com.mcmp.slack_demo.slack.encryto;

import com.mcmp.slack_demo.common.security.SecretCipher;

/**
 * Legacy helper retained for binary compatibility; delegates to {@link SecretCipher} (AES-256-GCM)
 * instead of using a hardcoded AES-ECB key.
 */
public class CryptoService {

    private final SecretCipher secretCipher;

    public CryptoService(SecretCipher secretCipher) {
        this.secretCipher = secretCipher;
    }

    public String encrypt(String data) {
        return secretCipher.encrypt(data);
    }

    public String decrypt(String encryptedData) {
        return secretCipher.decrypt(encryptedData);
    }
}
