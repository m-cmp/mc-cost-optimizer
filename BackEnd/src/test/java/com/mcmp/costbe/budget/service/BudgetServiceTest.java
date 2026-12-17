package com.mcmp.costbe.budget.service;

import com.mcmp.costbe.budget.dao.BudgetDao;
import com.mcmp.costbe.budget.model.BudgetComparisonResModel;
import com.mcmp.costbe.budget.model.BudgetItemModel;
import com.mcmp.costbe.budget.model.BudgetReqModel;
import com.mcmp.costbe.budget.model.BudgetResModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 이슈 #62: KRW 예산(Azure/NCP/GCP)이 조회·저장 응답에서 USD 로 환산돼 프론트가 두 번 나누던 문제.
 * 조회/저장 응답은 저장값·저장 통화 그대로, 비교 API 만 USD 로 환산한다.
 */
class BudgetServiceTest {

    private BudgetDao budgetDao;
    private BudgetService service;

    @BeforeEach
    void setUp() {
        budgetDao = mock(BudgetDao.class);
        service = new BudgetService(budgetDao);
        ReflectionTestUtils.setField(service, "krwPerUsd", 1400.0);
    }

    private static BudgetItemModel item(String csp, int month, double budget, String currency) {
        BudgetItemModel m = new BudgetItemModel();
        m.setCsp(csp);
        m.setYear(2026);
        m.setMonth(month);
        m.setProjectId("ns01");
        m.setBudget(budget);
        m.setCurrency(currency);
        return m;
    }

    @Test
    void getBudgetsByYear_returnsStoredKrwAmountWithoutConversion() {
        when(budgetDao.selectBudgetByYear(anyMap())).thenReturn(List.of(
                item("NCP", 2, 700000, "KRW"),
                item("AWS", 1, 900, "USD")));

        List<BudgetResModel> res = service.getBudgetsByYear(2026, "ns01");

        BudgetResModel ncp = res.stream().filter(r -> r.getCsp().equals("NCP")).findFirst().orElseThrow();
        assertThat(ncp.getBudget()).isEqualTo(700000);
        assertThat(ncp.getCurrency()).isEqualTo("KRW");

        BudgetResModel aws = res.stream().filter(r -> r.getCsp().equals("AWS")).findFirst().orElseThrow();
        assertThat(aws.getBudget()).isEqualTo(900);
        assertThat(aws.getCurrency()).isEqualTo("USD");
    }

    @Test
    void getBudgetsByYear_fillsCurrencyForLegacyRowsWithoutCurrency() {
        when(budgetDao.selectBudgetByYear(anyMap())).thenReturn(List.of(
                item("GCP", 3, 140000, null),
                item("AWS", 3, 100, "")));

        List<BudgetResModel> res = service.getBudgetsByYear(2026, "ns01");

        assertThat(res.get(0).getCurrency()).isEqualTo("KRW");
        assertThat(res.get(0).getBudget()).isEqualTo(140000);
        assertThat(res.get(1).getCurrency()).isEqualTo("USD");
    }

    @Test
    void upsertBudgets_storesKrwAsEnteredAndEchoesStoredValue() {
        BudgetReqModel req = new BudgetReqModel();
        req.setBudgets(List.of(item("Azure", 5, 700000, null)));

        List<BudgetResModel> res = service.upsertBudgets(req);

        verify(budgetDao).upsertBudget(req.getBudgets().get(0));
        assertThat(req.getBudgets().get(0).getCurrency()).isEqualTo("KRW");
        assertThat(res.get(0).getBudget()).isEqualTo(700000);
        assertThat(res.get(0).getCurrency()).isEqualTo("KRW");
    }

    @Test
    void getBudgetComparison_stillConvertsKrwBudgetsToUsd() {
        when(budgetDao.selectBudgetByYear(anyMap())).thenReturn(List.of(item("NCP", 2, 700000, "KRW")));
        when(budgetDao.selectActualUsageByYear(anyMap())).thenReturn(List.of());

        BudgetComparisonResModel res = service.getBudgetComparison(2026, "ns01");

        assertThat(res.getMonths().get(1).getBudget().getNCP()).isEqualTo(500.0);
        assertThat(res.getMonths().get(1).getBudget().getTotal()).isEqualTo(500.0);
    }
}
