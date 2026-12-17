package com.mcmp.gcpcollector.config;

import com.google.auth.oauth2.ServiceAccountCredentials;
import com.google.cloud.bigquery.*;
import com.mcmp.gcpcollector.credential.CredentialResolver;
import com.mcmp.gcpcollector.credential.OpenBaoClient;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;
import java.util.Map;

/**
 * BigQuery 클라이언트 보관소.
 *
 * 예전에는 {@code @Bean BigQuery} 가 기동 시점에 크레덴셜을 읽고 없으면 예외를 던졌다. 그러면 Spring 컨텍스트가
 * 뜨지 못해 컨테이너가 restart 루프에 빠진다(mc-admin-cli 로 설치한 뒤 웹콘솔 Cost Setup(GCP) 을 아직 안 한 상태).
 * 지금은 기동 시 1회 연결을 시도하되 실패해도 애플리케이션은 그대로 뜨고, 수집 배치가 돌 때마다 다시 연결을 시도한다.
 * Cost Setup 이 OpenBao cost/gcp 에 키를 써 주면 다음 수집부터 자동으로 붙는다.
 * 미사용·이상비용·예산 배치는 DB 만 읽으므로 BigQuery 없이도 동작한다.
 */
@Slf4j
@Component
public class BigQueryConfig {

    // 크레덴셜 env 폴백 (openbao.enabled=false 로컬 개발용)
    @Value("${gcp.project-id:}")
    private String gcpProjectId;

    @Value("${gcp.client-email:}")
    private String clientEmail;

    @Value("${gcp.private-key:}")
    private String privateKey;

    @Value("${gcp.private-key-id:}")
    private String privateKeyId;

    // dataset/table 은 Setup 완료 후 cost/gcp(OpenBao) 에서 읽어오므로 env 지정 불필요
    @Getter private volatile String dataset;
    @Getter private volatile String table;
    @Getter private volatile String projectId;

    private volatile BigQuery bigQuery;
    private boolean triedBefore = false;

    private final CredentialResolver credentialResolver;
    private final OpenBaoClient openBaoClient;

    public BigQueryConfig(CredentialResolver credentialResolver, OpenBaoClient openBaoClient) {
        this.credentialResolver = credentialResolver;
        this.openBaoClient = openBaoClient;
    }

    /** 기동 직후 1회 연결 시도. 실패해도 예외를 밖으로 내지 않아 컨테이너가 재시작되지 않는다. */
    @EventListener(ApplicationReadyEvent.class)
    public void connectOnStartup() {
        try {
            getBigQuery();
        } catch (Exception e) {
            log.warn("GCP BigQuery 미연결 상태로 기동합니다 - {} 웹콘솔 Cost Setup(GCP) 완료 후 다음 수집 배치에서 자동 재시도합니다.",
                    e.getMessage());
        }
    }

    /** 연결된 BigQuery 클라이언트가 있는지 */
    public boolean isReady() {
        return bigQuery != null;
    }

    /**
     * BigQuery 클라이언트. 아직 없으면 지금 크레덴셜을 읽어 만든다.
     *
     * @throws IllegalStateException 크레덴셜이 cost/gcp, csp/gcp, env 어디에도 없거나 연결에 실패했을 때
     */
    public synchronized BigQuery getBigQuery() {
        if (bigQuery != null) return bigQuery;
        if (triedBefore) {
            // 지난 시도 때 비어 있던 OpenBao 응답이 캐시에 남아 있지 않도록 비우고 다시 읽는다
            openBaoClient.clearCache();
        }
        triedBefore = true;
        try {
            bigQuery = connect();
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("BigQuery 연결 실패: " + e.getMessage(), e);
        }
        return bigQuery;
    }

    private BigQuery connect() throws Exception {
        // 크레덴셜: cost/gcp(운영 SA) 우선 → 없으면 csp/gcp(어드민 SA) 폴백
        Map<String, String> costCreds = openBaoClient.readPath("cost/gcp");
        String opProjectId  = costCreds.get("project_id");
        String opEmail      = costCreds.get("client_email");
        String opPrivateKey = costCreds.get("private_key");

        String resolvedProjectId  = nonEmpty(opProjectId)  ? opProjectId  : credentialResolver.resolve("gcp", "project_id", gcpProjectId);
        String resolvedEmail      = nonEmpty(opEmail)       ? opEmail      : credentialResolver.resolve("gcp", "client_email", clientEmail);
        String resolvedPrivateKey = nonEmpty(opPrivateKey)  ? opPrivateKey : credentialResolver.resolve("gcp", "private_key", privateKey);
        String resolvedKeyId      = credentialResolver.resolveOptional("gcp", "private_key_id", privateKeyId);

        if (!nonEmpty(resolvedEmail) || !nonEmpty(resolvedPrivateKey)) {
            log.error("GCP 인증 정보 없음. cost/gcp 또는 csp/gcp 에 project_id/client_email/private_key 등록 필요.");
            throw new IllegalStateException("GCP 인증 정보가 없습니다.");
        }

        String credSource = nonEmpty(opEmail) ? "cost/gcp (운영 SA)" : "csp/gcp (어드민 SA)";
        log.info("GCP 크레덴셜 출처: {}", credSource);

        PrivateKey pk = parsePemPrivateKey(resolvedPrivateKey);
        ServiceAccountCredentials.Builder builder = ServiceAccountCredentials.newBuilder()
                .setClientEmail(resolvedEmail)
                .setPrivateKey(pk)
                .setProjectId(resolvedProjectId);
        if (nonEmpty(resolvedKeyId)) builder.setPrivateKeyId(resolvedKeyId);

        BigQuery bq = BigQueryOptions.newBuilder()
                .setCredentials(builder.build())
                .setProjectId(resolvedProjectId)
                .build()
                .getService();

        this.projectId = bq.getOptions().getProjectId();
        log.info("BigQuery 연결 완료 - project: {}", projectId);

        // dataset/table: cost/gcp 우선, 없으면 자동 탐색
        String costDataset = costCreds.get("dataset");
        String costTable   = costCreds.get("table");
        if (nonEmpty(costDataset) && nonEmpty(costTable)) {
            this.dataset = costDataset;
            this.table   = costTable;
            log.info("빌링 테이블 (OpenBao cost/gcp): {}.{}", this.dataset, this.table);
        } else {
            autoDiscoverBillingTable(bq);
        }

        log.info("빌링 테이블: {}.{}.{}", projectId, dataset, table);
        return bq;
    }

    private boolean nonEmpty(String s) { return s != null && !s.isEmpty(); }

    private PrivateKey parsePemPrivateKey(String pem) throws Exception {
        String cleaned = pem.replace("\\n", "\n")
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replaceAll("\\s", "");
        byte[] keyBytes = Base64.getDecoder().decode(cleaned);
        PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(keyBytes);
        return KeyFactory.getInstance("RSA").generatePrivate(spec);
    }

    private void autoDiscoverBillingTable(BigQuery bq) {
        log.info("빌링 내보내기 테이블 자동 탐색 중...");

        try {
            for (Dataset ds : bq.listDatasets().iterateAll()) {
                String dsName = ds.getDatasetId().getDataset();

                for (Table tbl : bq.listTables(dsName).iterateAll()) {
                    String tblName = tbl.getTableId().getTable();

                    if (tblName.startsWith("gcp_billing_export")) {
                        this.dataset = dsName;
                        this.table = tblName;
                        log.info("빌링 테이블 발견: {}.{}", dsName, tblName);
                        return;
                    }
                }
            }
        } catch (Exception e) {
            log.warn("테이블 자동 탐색 실패: {}", e.getMessage());
        }

        log.warn("빌링 내보내기 테이블을 찾지 못했습니다. GCP Setup을 완료하거나 GCP Console에서 Billing Export를 활성화하세요.");
    }
}
