package com.mcmp.assetcollector.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.StandardCharsets;

@Service
@Slf4j
public class MetaService {
    @Value("${costopti.be.url}")
    private String costoptiBEUrl;

    @Value("${costopti.be.username:${COSTBE_AUTH_USERNAME:default}}")
    private String costoptiBeUsername;

    @Value("${costopti.be.password:${COSTBE_AUTH_PASSWORD:default}}")
    private String costoptiBePassword;

    public void updateSvcGrpMeta() {
        RestTemplate restTemplate = new RestTemplate();
        String apiUrl = String.format("%s/api/costopti/be/updateRscMeta", costoptiBEUrl);

        HttpHeaders httpHeaders = new HttpHeaders();
        if (costoptiBeUsername != null && !costoptiBeUsername.isBlank()
                && costoptiBePassword != null && !costoptiBePassword.isBlank()) {
            httpHeaders.setBasicAuth(costoptiBeUsername, costoptiBePassword, StandardCharsets.UTF_8);
        }
        HttpEntity<?> httpEntity = new HttpEntity<>(httpHeaders);

        restTemplate.exchange(apiUrl, HttpMethod.GET, httpEntity, Void.class);
    }
}
