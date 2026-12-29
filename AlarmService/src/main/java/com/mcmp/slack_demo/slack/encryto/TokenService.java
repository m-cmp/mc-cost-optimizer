package com.mcmp.slack_demo.slack.encryto;

import com.mcmp.slack_demo.common.security.SecretCipher;
import com.mcmp.slack_demo.slack.model.SaveTokenModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;

@Service
public class TokenService {

    private final TokenDao tokenDao;
    private final SecretCipher secretCipher;

    @Autowired
    public TokenService(TokenDao tokenDao, SecretCipher secretCipher) {
        this.tokenDao = tokenDao;
        this.secretCipher = secretCipher;
    }

    public void storeToken(SaveTokenModel model) throws Exception {
        SaveTokenModel encryptedModel = new SaveTokenModel();
        encryptedModel.setId(model.getId());
        encryptedModel.setToken(secretCipher.encrypt(model.getToken()));
        encryptedModel.setChannel(secretCipher.encrypt(model.getChannel()));
        tokenDao.saveEncryptedToken(encryptedModel);
    }

    public Map<String, String> retrieveToken(String id) throws Exception {
        String encryptedToken = tokenDao.getEncryptedToken(id);
        String encryptedChannel = tokenDao.getEncryptedChannel(id);
        String decryptedToken = secretCipher.decrypt(encryptedToken);
        String decryptedChannel = secretCipher.decrypt(encryptedChannel);

        Map<String, String> tokenAndChannel = new HashMap<>();
        tokenAndChannel.put("token", decryptedToken);
        tokenAndChannel.put("channel", decryptedChannel);

        return tokenAndChannel;
    }

    /**
     * Returns Slack configuration metadata with the OAuth token masked so API responses never
     * expose stored tokens in plaintext.
     */
    public Map<String, String> retrieveMaskedToken(String id) throws Exception {
        Map<String, String> raw = retrieveToken(id);
        String token = raw.get("token");
        boolean configured = token != null && !token.isBlank();

        Map<String, String> sanitized = new HashMap<>();
        sanitized.put("channel", raw.get("channel"));
        sanitized.put("token", configured ? SecretCipher.maskSecret(token) : "");
        sanitized.put("tokenConfigured", String.valueOf(configured));
        return sanitized;
    }
}
