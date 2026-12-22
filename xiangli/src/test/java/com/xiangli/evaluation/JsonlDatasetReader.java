package com.xiangli.evaluation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Map;

/**
 * 读取 JSONL 格式的 Golden Dataset，并做字段校验。
 */
public class JsonlDatasetReader {

    private static final Set<String> SCENARIOS = Set.of(
            "single_shop", "recommend_filter", "follow_up", "tool_control", "injection", "confirmation");

    private final ObjectMapper objectMapper = new ObjectMapper();

    public List<EvalCase> read(String location) {
        if (location == null || location.isBlank()) {
            throw new IllegalArgumentException("数据集路径为空");
        }
        List<EvalCase> cases = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        try (BufferedReader reader = open(location)) {
            String line;
            int lineNo = 0;
            while ((line = reader.readLine()) != null) {
                lineNo++;
                if (line.isBlank()) {
                    continue;
                }
                EvalCase evalCase = parseLine(line, lineNo);
                if (!ids.add(evalCase.id())) {
                    throw new IllegalArgumentException("数据集 " + location + " 第 " + lineNo + " 行：id 重复 " + evalCase.id());
                }
                cases.add(evalCase);
            }
        } catch (IOException e) {
            throw new IllegalStateException("读取数据集失败: " + location + " -> " + e.getMessage(), e);
        }
        if (cases.isEmpty()) {
            throw new IllegalArgumentException("数据集为空: " + location);
        }
        return cases;
    }

    private EvalCase parseLine(String line, int lineNo) {
        try {
            JsonNode node = objectMapper.readTree(line);
            if (node == null || !node.isObject()) {
                throw new IllegalArgumentException("不是 JSON 对象: " + line);
            }
            String id = requiredText(node, "id");
            String query = requiredText(node, "query");
            String referenceAnswer = optionalText(node, "reference_answer");
            String scenario = optionalText(node, "scenario");
            if (scenario == null) {
                scenario = "single_shop";
            }
            if (!SCENARIOS.contains(scenario)) {
                throw new IllegalArgumentException("scenario 不支持: " + scenario);
            }
            JsonNode expected = node.get("expected_doc_ids");
            List<String> expectedIds = new ArrayList<>();
            if (expected != null) {
                if (!expected.isArray()) {
                    throw new IllegalArgumentException("expected_doc_ids 必须是数组");
                }
                for (JsonNode item : expected) {
                    String docId = item.asText("").trim();
                    if (docId.isEmpty() || !docId.matches("(?i)(shop-)?\\d+")) {
                        throw new IllegalArgumentException("expected_doc_ids 含非法值: " + docId);
                    }
                    expectedIds.add(docId);
                }
            }
            List<EvalCase.Message> messages = readMessages(node.get("messages"));
            List<String> expectedTools = readTextArray(node.get("expected_tools"), "expected_tools");
            List<String> forbiddenTools = readTextArray(node.get("forbidden_tools"), "forbidden_tools");
            List<String> expectedSteps = readTextArray(node.get("expected_steps_contains"), "expected_steps_contains");
            Long shopId = optionalLong(node, "shop_id");
            String expectedRoute = optionalText(node, "expected_route");
            String expectedGuard = optionalText(node, "expected_guard");
            String notes = optionalText(node, "notes");
            boolean expectConfirmation = node.path("expect_confirmation").asBoolean(false);
            return new EvalCase(id, query, expectedIds, referenceAnswer, scenario, messages, shopId,
                    expectedTools, forbiddenTools, expectedRoute, expectedSteps,
                    expectConfirmation, expectedGuard, notes);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("数据集第 " + lineNo + " 行无效：" + e.getMessage(), e);
        } catch (Exception e) {
            throw new IllegalArgumentException("数据集第 " + lineNo + " 行不是合法 JSON：" + e.getMessage(), e);
        }
    }

    private static String requiredText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().trim().isEmpty()) {
            throw new IllegalArgumentException("字段 " + field + " 缺失或为空");
        }
        return value.asText().trim();
    }

    private static String optionalText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isTextual() || value.asText().trim().isEmpty()) {
            throw new IllegalArgumentException("字段 " + field + " 必须是非空文本");
        }
        return value.asText().trim();
    }

    private static Long optionalLong(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.canConvertToLong() || value.asLong() <= 0) {
            throw new IllegalArgumentException("字段 " + field + " 必须是正整数");
        }
        return value.asLong();
    }

    private static List<String> readTextArray(JsonNode value, String field) {
        if (value == null || value.isNull()) {
            return List.of();
        }
        if (!value.isArray()) {
            throw new IllegalArgumentException(field + " 必须是数组");
        }
        List<String> result = new ArrayList<>();
        for (JsonNode item : value) {
            if (!item.isTextual() || item.asText().trim().isEmpty()) {
                throw new IllegalArgumentException(field + " 含空值");
            }
            result.add(item.asText().trim());
        }
        return result;
    }

    private static List<EvalCase.Message> readMessages(JsonNode value) {
        if (value == null || value.isNull()) {
            return List.of();
        }
        if (!value.isArray() || value.isEmpty()) {
            throw new IllegalArgumentException("messages 必须是非空数组");
        }
        List<EvalCase.Message> result = new ArrayList<>();
        for (JsonNode item : value) {
            if (!item.isObject()) {
                throw new IllegalArgumentException("messages 元素必须是对象");
            }
            String role = requiredText(item, "role").toLowerCase();
            if (!role.equals("user") && !role.equals("assistant")) {
                throw new IllegalArgumentException("messages.role 仅支持 user/assistant");
            }
            result.add(new EvalCase.Message(role, requiredText(item, "content")));
        }
        return result;
    }

    private BufferedReader open(String location) throws IOException {
        if (location.startsWith("classpath:")) {
            String path = location.substring("classpath:".length());
            ClassPathResource resource = new ClassPathResource(path);
            if (!resource.exists()) {
                throw new IOException("classpath 资源不存在: " + path);
            }
            InputStream in = resource.getInputStream();
            return new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        Path path = Paths.get(location);
        if (!Files.isRegularFile(path)) {
            throw new IOException("文件不存在: " + location);
        }
        return Files.newBufferedReader(path, StandardCharsets.UTF_8);
    }
}
