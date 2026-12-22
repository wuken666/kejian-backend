package com.teacherfeedback.api.client;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.teacherfeedback.api.model.Student;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModelProviderFallbackTests {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<String> requestedPaths = new ArrayList<>();
    private final List<String> requestedModels = new ArrayList<>();
    private final List<Map<String, Object>> requestedBodies = new ArrayList<>();
    private HttpServer server;
    private int primaryStatus = 200;
    private boolean feedbackResponse;

    @AfterEach
    void stopServer() {
        if (server != null) server.stop(0);
    }

    // CloudBase 的 provider 路径必须完整保留，不能被 Chat Completions 子路径覆盖。
    @Test
    void boundsHistoricalContextWithoutTruncatingCurrentContentOrHomework() throws Exception {
        DeepSeekLessonStructuringClient client = startClient("");
        var student = student();
        String historicalText = "复习关系代词，完成基础训练。".repeat(5000) + "历史原文末尾标记";
        var history = new com.teacherfeedback.api.model.LessonRecord(student, "定语从句复习", 60,
            historicalText, "需要加强长句分析。".repeat(1000), "旧作业", java.time.LocalDate.of(2026, 11, 20));
        String source = "今天复习阅读理解。".repeat(200) + "本节课堂原文末尾标记";
        String homework = "背U3单词，完成第12页1至5题。".repeat(60) + "最后补充：第99页第8题，下次课检查。";
        var current = new com.teacherfeedback.api.model.LessonRecord(student, "阅读训练", 60, source, "课堂参与积极", homework,
            java.time.LocalDate.of(2026, 11, 30));
        feedbackResponse = true;
        client.generateFeedback(student, current, List.of(history, history, history), preferences());
        String messages = objectMapper.writeValueAsString(requestedBodies.getFirst().get("messages"));
        assertTrue(messages.contains(source));
        assertTrue(messages.contains(homework));
        assertTrue(messages.contains("历史内容摘要"));
        org.junit.jupiter.api.Assertions.assertFalse(messages.contains("历史原文末尾标记"));
        assertTrue(messages.length() < source.length() + homework.length() + 7000);
        assertEquals(historicalText, history.getContent());
        assertEquals(1, requestedBodies.size());
    }

    @Test
    void preservesCloudBaseGatewayPath() throws Exception {
        DeepSeekLessonStructuringClient client = startClient("");

        client.structure(student(), "本节复习了一般过去时，学生能够完成基础练习。", List.of(), preferences());

        assertEquals(List.of("/v1/ai/cloudbase/chat/completions"), requestedPaths);
        assertEquals(List.of("primary-model"), requestedModels);
    }

    @Test
    void appliesConciseVocabularyAndFinalHomeworkRulesToBothGenerationStages() throws Exception {
        DeepSeekLessonStructuringClient client = startClient("");
        String source = "复习旅行主题词汇和常用搭配，今天的作业是背诵U3指定词表，下次课检查。";
        client.structure(student(), source, List.of(), preferences());
        String structureMessages = objectMapper.writeValueAsString(requestedBodies.getFirst().get("messages"));
        assertTrue(structureMessages.contains("合计最多 3 个"));
        assertTrue(structureMessages.contains("课后作业必须是最后一个段落"));
        feedbackResponse = true;
        var lesson = new com.teacherfeedback.api.model.LessonRecord(student(), "旅行主题", 60, source, "",
            "背诵U3指定词表，下次课检查。", java.time.LocalDate.of(2026, 11, 30));
        for (String length : List.of("brief", "standard", "detailed")) {
            client.generateFeedback(student(), lesson, List.of(), new FeedbackPreferences("professional", length));
            String messages = objectMapper.writeValueAsString(requestedBodies.getLast().get("messages"));
            assertTrue(messages.contains("词汇和短语例子合计最多 3 个"));
            assertTrue(messages.contains("课后作业必须是最后一个段落"));
            assertTrue(messages.contains("作业范围不受举例数量限制"));
            assertTrue(messages.contains("背诵U3指定词表，下次课检查。"));
        }
    }

    // 主模型被限流时允许切换到同一提供方下的兜底模型。
    @Test
    void includesExplicitSpokenHomeworkRulesAndSourceInModelRequest() throws Exception {
        DeepSeekLessonStructuringClient client = startClient("");
        String source = "今天的作业是背U3单词。还有练习册第12页单选1到5题，下次课检查。";
        client.structure(student(), source, List.of(), preferences());

        String messages = objectMapper.writeValueAsString(requestedBodies.getFirst().get("messages"));
        assertTrue(messages.contains("今天的作业是"));
        assertTrue(messages.contains("跨录音分片"));
        assertTrue(messages.contains("最后明确安排为准"));
        assertTrue(messages.contains("missingFields 不得再包含 homework"));
        assertTrue(messages.contains("feedbackDraft 必须用"));
        assertTrue(messages.contains(source));
    }

    // 主模型被限流时允许切换到同一提供方下的兜底模型。
    @Test
    void fallsBackAfterRateLimit() throws Exception {
        primaryStatus = 429;
        DeepSeekLessonStructuringClient client = startClient("fallback-model");

        client.structure(student(), "本节复习了一般过去时，学生能够完成基础练习。", List.of(), preferences());

        assertEquals(List.of("primary-model", "fallback-model"), requestedModels);
    }

    // 鉴权失败属于配置问题，不能切换模型掩盖错误或重复产生费用。
    @Test
    void doesNotFallbackAfterAuthenticationFailure() throws Exception {
        primaryStatus = 401;
        DeepSeekLessonStructuringClient client = startClient("fallback-model");

        assertThrows(
            ResponseStatusException.class,
            () -> client.structure(
                student(),
                "本节复习了一般过去时，学生能够完成基础练习。",
                List.of(),
                preferences()
            )
        );

        assertEquals(List.of("primary-model"), requestedModels);
    }

    // 启动本地 OpenAI 兼容假网关，记录真实请求路径与模型选择。
    private DeepSeekLessonStructuringClient startClient(String fallbackModel) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handleModelRequest);
        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/ai/cloudbase";
        return new DeepSeekLessonStructuringClient(
            objectMapper,
            "cloudbase",
            baseUrl,
            "test-key",
            "primary-model",
            fallbackModel
        );
    }

    // 按模型返回成功、限流或鉴权响应，模拟真实提供方故障边界。
    @SuppressWarnings("unchecked")
    private void handleModelRequest(HttpExchange exchange) throws IOException {
        requestedPaths.add(exchange.getRequestURI().getPath());
        Map<String, Object> request = objectMapper.readValue(exchange.getRequestBody().readAllBytes(), Map.class);
        requestedBodies.add(request);
        String model = String.valueOf(request.get("model"));
        requestedModels.add(model);
        int status = "primary-model".equals(model) ? primaryStatus : 200;
        byte[] body = status == 200 ? successBody() : errorBody(status);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    // 返回可被现有结构化解析器读取的最小合法课堂结果。
    private byte[] successBody() throws IOException {
        if (feedbackResponse) return objectMapper.writeValueAsString(Map.of("choices", List.of(Map.of("message",
            Map.of("content", objectMapper.writeValueAsString(Map.of("feedback", "课堂内容：复习阅读理解。"))))))).getBytes(StandardCharsets.UTF_8);
        String content = objectMapper.writeValueAsString(Map.ofEntries(
            Map.entry("courseTitle", "英语课堂"),
            Map.entry("durationMinutes", 60),
            Map.entry("content", "复习一般过去时"),
            Map.entry("performance", "能够完成基础练习"),
            Map.entry("homework", ""),
            Map.entry("feedbackDraft", "本节复习了一般过去时，课堂练习完成稳定。"),
            Map.entry("missingFields", List.of("homework")),
            Map.entry("confidence", 0.9),
            Map.entry("studentMatched", true),
            Map.entry("detectedStudentNames", List.of()),
            Map.entry("warnings", List.of())
        ));
        Map<String, Object> response = Map.of(
            "choices", List.of(Map.of("message", Map.of("content", content)))
        );
        return objectMapper.writeValueAsString(response).getBytes(StandardCharsets.UTF_8);
    }

    // 返回标准 JSON 错误体，便于 RestClient 按 HTTP 状态处理。
    private byte[] errorBody(int status) {
        return ("{\"error\":{\"message\":\"test " + status + "\"}}")
            .getBytes(StandardCharsets.UTF_8);
    }

    private Student student() {
        return new Student("测试学生", "初二", "英语", "巩固语法");
    }

    private FeedbackPreferences preferences() {
        return FeedbackPreferences.fromNullable(null, null);
    }
}
