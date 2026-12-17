package com.mcmp.costbe.budget.service;

import com.mcmp.costbe.budget.dao.BudgetDao;
import com.mcmp.costbe.budget.model.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class BudgetService {

    private final BudgetDao budgetDao;

    // KRW→USD 환율 (env: EXCHANGE_KRW_PER_USD, 기본 1400.0)
    @Value("${exchange.krw-per-usd:1400.0}")
    private double krwPerUsd;

    // CSP별 자동 통화 매핑 (DB 저장용)
    private static final Map<String, String> CSP_CURRENCY_MAP = Map.of(
            "AWS", "USD",
            "Azure", "KRW",  // Azure는 KRW로 수집/저장됨
            "NCP", "KRW",
            "GCP", "KRW"     // GCP 원본(raw)은 KRW이며 예산도 KRW로 저장 (gcpCollector 예산 체크가 raw KRW와 직접 비교)
    );

    public List<Integer> getAvailableYears() {
        return budgetDao.selectDistinctYears();
    }

    /**
     * 연도별 예산 조회. 저장된 금액과 통화를 그대로 돌려준다(AWS = USD, Azure/NCP/GCP = KRW).
     * 예전에는 KRW 예산을 USD 로 나눠 돌려줬는데, 프론트는 그 값을 KRW 로 보고 셀에 그대로 쓰고 합계에서 한 번 더 나눠
     * 700000 → ₩500 → $0.36 이 됐다(이슈 #62). 환산은 비교 API(getBudgetComparison)에서만 한다.
     */
    public List<BudgetResModel> getBudgetsByYear(int year, String projectId) {
        Map<String, Object> params = new HashMap<>();
        params.put("year", year);
        params.put("projectId", projectId);

        List<BudgetItemModel> list = budgetDao.selectBudgetByYear(params);
        List<BudgetResModel> result = new ArrayList<>();

        for (BudgetItemModel item : list) {
            result.add(toStoredResponse(item));
        }
        return result;
    }

    @Transactional
    public List<BudgetResModel> upsertBudgets(BudgetReqModel req) {
        List<BudgetResModel> result = new ArrayList<>();

        for (BudgetItemModel item : req.getBudgets()) {
            String currency = CSP_CURRENCY_MAP.getOrDefault(item.getCsp(), "USD");
            item.setCurrency(currency);

            // DAO에 단일 항목 전달 (Azure/NCP/GCP 는 프론트에서 KRW 로 들어온 값 그대로 저장)
            budgetDao.upsertBudget(item);

            // 응답도 저장값 그대로 (조회 API 와 동일)
            result.add(toStoredResponse(item));
        }

        return result;
    }

    /** 저장된 금액·통화를 그대로 응답으로. currency 가 비어 있는 옛 행은 CSP 기본 통화로 채운다. */
    private BudgetResModel toStoredResponse(BudgetItemModel item) {
        String currency = item.getCurrency();
        if (currency == null || currency.isBlank()) {
            currency = CSP_CURRENCY_MAP.getOrDefault(item.getCsp(), "USD");
        }
        return BudgetResModel.builder()
                .csp(item.getCsp())
                .year(item.getYear())
                .month(item.getMonth())
                .budget(item.getBudget())
                .currency(currency)
                .build();
    }

    /**
     * 연도별 예산 vs 실제 사용 비교 조회
     */
    public BudgetComparisonResModel getBudgetComparison(int year, String projectId) {
        Map<String, Object> params = new HashMap<>();
        params.put("year", year);
        params.put("projectId", projectId);

        // 1. 예산 데이터 조회
        List<BudgetItemModel> budgetList = budgetDao.selectBudgetByYear(params);
        Map<String, Map<String, Double>> budgetMap = budgetList.stream()
                .collect(Collectors.groupingBy(
                        item -> String.format("%04d%02d", item.getYear(), item.getMonth()),
                        Collectors.toMap(
                                BudgetItemModel::getCsp,
                                BudgetItemModel::getBudget
                        )
                ));

        // 2. 실제 사용 데이터 조회
        List<ActualUsageItemModel> actualList = budgetDao.selectActualUsageByYear(params);
        Map<String, Map<String, Double>> actualMap = actualList.stream()
                .collect(Collectors.groupingBy(
                        ActualUsageItemModel::getYearMonth,
                        Collectors.toMap(
                                ActualUsageItemModel::getCsp,
                                ActualUsageItemModel::getBill
                        )
                ));

        // 3. 1~12월 데이터 생성
        List<MonthlyComparisonModel> months = new ArrayList<>();
        for (int month = 1; month <= 12; month++) {
            String yearMonth = String.format("%04d%02d", year, month);

            // 예산 CSP별 매핑 (Azure와 NCP는 KRW이므로 USD로 변환)
            Map<String, Double> budgetForMonth = budgetMap.getOrDefault(yearMonth, new HashMap<>());
            double budgetAWS = budgetForMonth.getOrDefault("AWS", 0.0);
            double budgetNCP = budgetForMonth.getOrDefault("NCP", 0.0) / krwPerUsd;   // KRW -> USD
            double budgetAzure = budgetForMonth.getOrDefault("Azure", 0.0) / krwPerUsd; // KRW -> USD
            double budgetGCP = budgetForMonth.getOrDefault("GCP", 0.0) / krwPerUsd;   // KRW -> USD (예산은 KRW 저장)

            CspAmountModel budgetAmount = CspAmountModel.builder()
                    .total(budgetAWS + budgetNCP + budgetAzure + budgetGCP)
                    .AWS(budgetAWS)
                    .NCP(budgetNCP)
                    .Azure(budgetAzure)
                    .GCP(budgetGCP)
                    .build();

            // 실제 사용 CSP별 매핑
            Map<String, Double> actualForMonth = actualMap.getOrDefault(yearMonth, new HashMap<>());
            double actualAWS = actualForMonth.getOrDefault("AWS", 0.0);
            double actualNCP = actualForMonth.getOrDefault("NCP", 0.0);
            double actualAzure = actualForMonth.getOrDefault("Azure", 0.0);
            double actualGCP = actualForMonth.getOrDefault("GCP", 0.0); // monthly_summation 에 USD 적재이므로 환산 불필요 (AWS 와 동일)

            CspAmountModel actualAmount = CspAmountModel.builder()
                    .total(actualAWS + actualNCP + actualAzure + actualGCP)
                    .AWS(actualAWS)
                    .NCP(actualNCP)
                    .Azure(actualAzure)
                    .GCP(actualGCP)
                    .build();

            // 월별 비교 모델 생성
            months.add(MonthlyComparisonModel.builder()
                    .month(month)
                    .yearMonth(yearMonth)
                    .budget(budgetAmount)
                    .actual(actualAmount)
                    .build());
        }

        // 4. 최종 응답 모델 반환
        return BudgetComparisonResModel.builder()
                .year(year)
                .months(months)
                .build();
    }
}
