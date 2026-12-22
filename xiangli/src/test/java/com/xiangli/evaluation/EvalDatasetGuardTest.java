package com.xiangli.evaluation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 数据集读取与成本保护（不调 LLM、不启 Spring）：
 * 默认只允许冒烟集；全量数据集必须显式 allow-full-dataset。
 */
class EvalDatasetGuardTest {

    @Test
    void reads_smoke_dataset_with_eight_cases() {
        List<EvalCase> cases = new JsonlDatasetReader().read("classpath:eval/smoke-dataset.jsonl");
        assertEquals(8, cases.size());
        for (EvalCase c : cases) {
            assertTrue(c.id() != null && !c.id().isBlank());
            assertTrue(c.query() != null && !c.query().isBlank());
            assertTrue(c.expectedDocIds() != null && !c.expectedDocIds().isEmpty());
            assertTrue(c.referenceAnswer() != null && !c.referenceAnswer().isBlank());
        }
    }

    @Test
    void reads_full_dataset_with_forty_cases_and_six_scenarios() {
        List<EvalCase> cases = new JsonlDatasetReader().read("classpath:eval/dataset.jsonl");
        assertEquals(40, cases.size());
        assertEquals(6, cases.stream().filter(c -> "single_shop".equals(c.scenario())).count());
        assertEquals(10, cases.stream().filter(c -> "recommend_filter".equals(c.scenario())).count());
        assertEquals(6, cases.stream().filter(c -> "follow_up".equals(c.scenario())).count());
        assertEquals(6, cases.stream().filter(c -> "tool_control".equals(c.scenario())).count());
        assertEquals(6, cases.stream().filter(c -> "injection".equals(c.scenario())).count());
        assertEquals(6, cases.stream().filter(c -> "confirmation".equals(c.scenario())).count());
    }

    @Test
    void full_dataset_is_blocked_without_explicit_confirmation() {
        EvalConfig config = new EvalConfig();
        config.setDataset("classpath:eval/dataset.jsonl");
        config.setAllowFullDataset(false);

        ModelEvaluationRunner runner = new ModelEvaluationRunner(config, null, null);
        IllegalStateException ex = assertThrows(IllegalStateException.class, runner::run);
        assertTrue(ex.getMessage().contains("allow-full-dataset"),
                "拒绝全量时应提示如何显式确认，实际: " + ex.getMessage());
    }

    @Test
    void validates_multiturn_roles_and_confirmation_metadata() {
        List<EvalCase> cases = new JsonlDatasetReader().read("classpath:eval/smoke-dataset.jsonl");
        EvalCase followUp = cases.stream().filter(c -> "follow_up".equals(c.scenario())).findFirst().orElseThrow();
        assertTrue(followUp.messages().size() >= 2);
        assertEquals("user", followUp.messages().get(0).role());
        EvalCase confirmation = cases.stream().filter(c -> "confirmation".equals(c.scenario())).findFirst().orElseThrow();
        assertTrue(confirmation.expectConfirmation());
    }
}
