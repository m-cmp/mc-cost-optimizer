package com.mcmp.cost.azure.collector.client;

import com.mcmp.cost.azure.collector.properties.AlarmServiceUrlProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

@Configuration
@RequiredArgsConstructor
public class AlarmServiceConfig {

    private final AlarmServiceUrlProperties alarmServiceUrlProperties;

    @Value("${costopti.alarmservice.api-key:${ALARM_API_KEY:mcmp-alarm-internal-key}}")
    private String alarmApiKey;

    @Bean
    RestClient alarmRestClient(RestClient.Builder builder) {
        RestClient.Builder clientBuilder = builder.baseUrl(alarmServiceUrlProperties.getUrl());
        if (alarmApiKey != null && !alarmApiKey.isBlank()) {
            clientBuilder.defaultHeader("X-Alarm-Api-Key", alarmApiKey);
        }
        return clientBuilder.build();
    }

    @Bean
    AlarmServiceClient alarmServiceApi(RestClient alarmRestClient) {
        HttpServiceProxyFactory factory =
                HttpServiceProxyFactory.builderFor(RestClientAdapter.create(alarmRestClient))
                        .build();
        return factory.createClient(AlarmServiceClient.class);
    }
}
