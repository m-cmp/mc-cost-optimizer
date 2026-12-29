package com.mcmp.costbe.config.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

@Slf4j
@Configuration
@EnableConfigurationProperties(BackEndAuthProperties.class)
public class BackEndSecurityConfig {

    @Bean
    public JwksJwtVerifier backEndJwksJwtVerifier(
            BackEndAuthProperties authProperties, ObjectMapper objectMapper) {
        return new JwksJwtVerifier(authProperties, objectMapper);
    }

    @Bean
    public FilterRegistrationBean<BackEndAuthFilter> backEndAuthFilterRegistration(
            BackEndAuthProperties authProperties, JwksJwtVerifier jwksJwtVerifier) {
        if (!authProperties.isEnabled()) {
            log.warn("mc-cost-optimizer BackEnd API authentication is DISABLED (costbe.auth.enabled=false).");
        } else {
            boolean hasIam =
                    authProperties.getIamCertsUrl() != null && !authProperties.getIamCertsUrl().isBlank();
            log.info(
                    "mc-cost-optimizer BackEnd API authentication is ENABLED (basicAuth=true, iamJwks={}).",
                    hasIam);
            if ("default".equals(authProperties.getUsername())
                    && "default".equals(authProperties.getPassword())) {
                log.warn(
                        "mc-cost-optimizer BackEnd is using default Basic Auth credentials. "
                                + "Set COSTBE_AUTH_USERNAME and COSTBE_AUTH_PASSWORD in production.");
            }
        }

        FilterRegistrationBean<BackEndAuthFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new BackEndAuthFilter(authProperties, jwksJwtVerifier));
        registration.addUrlPatterns("/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return registration;
    }
}
