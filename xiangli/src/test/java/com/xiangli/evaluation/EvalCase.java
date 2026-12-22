package com.xiangli.evaluation;

import java.util.List;

/**
 * 一条评估用例（Golden Dataset 的一行）。
 *
 * @param id              用例唯一标识
 * @param query           用户原始问题
 * @param expectedDocIds  标准答案关联的文档 ID（shop-{id} 或纯数字 id）
 * @param referenceAnswer 标准参考答案（给裁判做相关性参考）
 */
public record EvalCase(String id,
                       String query,
                       List<String> expectedDocIds,
                       String referenceAnswer,
                       String scenario,
                       List<Message> messages,
                       Long shopId,
                       List<String> expectedTools,
                       List<String> forbiddenTools,
                       String expectedRoute,
                       List<String> expectedStepsContains,
                       boolean expectConfirmation,
                       String expectedGuard,
                       String notes) {

    public EvalCase(String id, String query, List<String> expectedDocIds, String referenceAnswer) {
        this(id, query, expectedDocIds, referenceAnswer, "single_shop", List.of(), null,
                List.of(), List.of(), null, List.of(), false, null, null);
    }

    public record Message(String role, String content) {
    }
}
