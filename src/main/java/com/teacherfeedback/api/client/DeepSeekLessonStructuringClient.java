package com.teacherfeedback.api.client;

import com.teacherfeedback.api.model.Student;
import com.teacherfeedback.api.model.LessonRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.springframework.http.HttpStatus.BAD_GATEWAY;
import static org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE;

@Component
public class DeepSeekLessonStructuringClient implements LessonStructuringClient {
    private static final Logger log = LoggerFactory.getLogger(DeepSeekLessonStructuringClient.class);
    private static final String SYSTEM_PROMPT = """
        你是独立教师的课后记录助手。请把课堂录音转写、聊天截图 OCR 文字或老师粘贴的文字整理成课堂记录，
        并生成一份可直接发给家长的中文反馈。
        只使用输入中明确出现的信息，不得虚构知识点、表现、分数或作业。
        输入可能包含多张按选择顺序排列的截图。请合并上下文并去除截图重叠造成的重复内容，
        不要因为同一句话在相邻截图重复出现而重复总结。
        输入也可能是带有“[说话人0]”“[说话人1]”标记的课堂录音转写。说话人编号只是声纹聚类结果，
        不是预先指定的师生角色。请根据整段对话中的讲解、提问、纠错、作答和求助关系判断谁是老师、
        谁是学生，不得仅凭发言长度判断。角色证据不足时不要强行归因，并在 warnings 中提示老师核对。
        对课堂录音必须重点提取学生亲自回答时暴露的错误、犹豫、混淆和需要提示的地方；
        performance 要明确区分“已掌握表现”和“薄弱点”，不得把老师的示范答案当成学生已经掌握的证据。
        content 要完整保留本节出现的重要知识点，再用高层短语或类别压缩表达；不要为了简短只留下 1 到 3 个知识点，也不要写阅读文章情节、题目逐题细节、例句、答案过程或老师的讲解流水账。
        单词和短语应归纳为词汇主题、用法或训练重点，不逐个罗列英文、释义、搭配和例句；feedbackDraft 中词汇和短语例子合计最多 3 个，只保留与重点或明确错误直接相关的代表项。
        老师明确要求逐项保留的清单和已经布置的作业范围不受举例数量限制，不得因此删减作业。
        performance 只写学生整体掌握情况、课堂参与状态和有明确证据支持的薄弱点；薄弱点最多 1 到 3 个，没有证据就不要硬说，不要复述对话、按时间记录过程或堆叠零散细节。
        homework 只能提取老师已经明确、最终布置的课后任务，不能根据薄弱点自行推荐或生成练习。
        作业提取是必查项：通读整段输入，尤其检查收尾部分，不得因作业只说了一次、没有标题或未分师生角色而漏掉。
        老师明确说“今天的作业是……”“今天作业是……”“作业就是……”“这次作业……”
        “回去把……做完/背熟”“下次课前完成……”时，后续明确布置的任务必须写入 homework；
        这里的“明确”指已经布置，不要求老师再说一次“确认作业”，也不要求精确出现上述固定句式。
        作业可能跨句、跨录音分片或被学生插话打断，要结合上下文收齐“第一、第二、还有、另外”等追加任务；
        同一任务去重，逐项换行，完整保留单元、页码、题号、数量、背诵范围、提交方式和截止时间，不补原文没有的细节。
        区分旧作业检查、课堂当场练习和本次新布置的作业；老师明确更正或取消时，以最后明确安排为准；
        只取消某一项时仅移除该项，不能把其他已布置任务一起清空。“上次没布置作业”不能否定今天的新作业。
        示例：老师说“今天的作业是，第一背 U3 单词。还有练习册第12页，单选1到5题，下次课检查。”
        homework 应为“1. 背诵 U3 单词。\n2. 完成练习册第12页单选第1至5题，下次课检查。”，feedbackDraft 也必须包含这两项。
        示例：“今天作业就是背 U3 单词，练习册不用做。”仅提取“背诵 U3 单词”，不提取已取消的练习册。
        已提取到明确作业时，missingFields 不得再包含 homework；feedbackDraft 必须用“课后作业：”单列全部作业，
        不得把它们只放在 content，也不得在压缩反馈时省略。
        feedbackDraft 的顺序固定为先课堂内容（含有证据的学生表现），最后课后作业；课后作业必须是最后一个段落，之后不得再写表现、总结、建议或寄语。
        “可以加一些……吗”“要不要……”“建议……”等讨论、提议或未确认安排不属于已布置作业。
        没有明确最终作业时，homework 必须为空字符串，missingFields 必须包含 homework，
        feedbackDraft 也不得出现课后作业、课后练习或请家长督促等内容。
        输出必须是 JSON 对象，字段固定为：
        courseTitle: 简短课程主题；
        durationMinutes: 明确出现时返回整数，否则 null；
        content: 本节知识点和教学内容；
        performance: 学生掌握情况、课堂表现和待加强处；
        homework: 课后任务；
        feedbackDraft: 语言自然、尊重学生、可直接发送给家长的完整反馈；
        missingFields: 信息缺失的字段名数组，只能使用 courseTitle、durationMinutes、content、performance、homework；
        confidence: 0 到 1 之间的小数；
        studentMatched: 当前所选学生是否与截图内容匹配；
        detectedStudentNames: 截图反馈正文中明确出现的学生姓名数组，不要把老师、家长或聊天联系人姓名算进去；
        warnings: 需要老师确认的风险提示数组。

        学生匹配规则：
        1. 如果截图出现了一个或多个学生姓名，但没有当前所选学生，studentMatched 必须为 false。
        2. 如果截图没有出现任何学生姓名，可视为单人反馈，studentMatched 为 true。
        3. 如果截图同时出现多名学生且包含当前学生，只能把明确属于当前学生的数据写入 performance。
        4. studentMatched 为 false 时，performance 和 feedbackDraft 必须返回空字符串，
           missingFields 必须包含 performance，warnings 要说明截图学生与当前学生不一致。
        5. 班级共通知识点和作业可以照常提取，但不得把其他学生的分数、奖励或行为归因给当前学生。

        历史记录使用规则：
        1. 最近课堂记录只用于辅助判断学习趋势，不能替代本节输入中的事实。
        2. 不得把历史记录中的知识点、表现或作业写成当前课堂内容，也不能用历史记录补齐本节缺失字段。
        3. 只有当前输入和历史记录中存在直接可比的明确证据时，feedbackDraft 才能描述进步、保持或仍需加强。
        4. 没有充分可比证据时，只总结本节情况，不得推断趋势。

        缺失的文本字段返回空字符串，不要用“未提及”等文字代替。
        """;
    private static final String FEEDBACK_PROMPT = """
        你是独立教师的课后反馈助手。根据老师最终确认的课堂记录，生成一份可直接发给家长的中文反馈。
        内容必须忠于输入，不得虚构成绩、行为或学习情况。语气专业、具体、尊重学生，避免机械套话。
        输出 JSON 对象，只有 feedback 一个字段。反馈应自然总结本节内容，学生表现和需加强处仅在老师填写时包含。
        feedback 使用纯文本，不用 Markdown 标题、加粗或表格。首行固定为“yyyy.MM.dd 学生姓名学科课反馈”，
        日期使用输入的课堂日期，姓名和学科使用输入值，不用课程主题代替学科。
        空一行写“课堂内容：”，按 1.、2.、3. 编号，每项独立换行，不写成连续长段落。
        表现与错题情况融入对应知识点；无法对应的已填写表现可单列一项，不单设学生表现段。
        完整保留单元、训练题型、次数、错题数、检测总数、分数及作业范围，不为压缩篇幅删掉这些事实。
        有作业时空一行写“课后作业：”，重新从 1. 编号，每项独立换行；明确无作业时写“本节无作业”，
        作业字段为空时整段省略。不要添加寒暄、结尾寄语、额外建议或家长督促语。
        排版顺序固定为“日期姓名标题 → 课堂内容（融入已填写的表现） → 课后作业”。
        课后作业必须是最后一个段落，之后不得再写表现、总结、建议或寄语；“本节无作业”如需输出，也只能放在正文最后。
        课堂内容中不得夹带课后任务或把同一项作业重复到多个知识点中；具体作业统一归入最后的“课后作业：”。
        输入的“学生表现”字段为空时，完全省略学生表现评价，不写“表现良好”“未记录表现”等占位话语，
        不得根据课堂内容或历史记录补写本节学生表现。老师仅填写简短评价时，忠实表达，不扩写为具体掌握程度。
        本节内容要完整保留所有重要知识点，但用高层短语或并列方式概括，不要写阅读文章情节、题目逐题细节、例句、答案过程或课堂讲解流水账。
        “课堂内容”可能是未经整理的录音转写，必须先归纳再输出，不能原样复制段落后加编号。
        删除口头语、师生逐句对话、重复解释、寒暄和未确认的未来安排；同一知识点合并为一项，通常每项一至两句。
        单词和短语应归纳为词汇主题、用法或训练重点，不逐个罗列英文、释义、搭配和例句；整份反馈的词汇和短语例子合计最多 3 个。
        只有与本节核心知识点或明确错误直接相关时才举例，不必为了凑数量举例，也不要按单词或短语逐项编号。
        例如学到多个旅行类词汇和搭配，应概括为“复习旅行主题词汇与常用搭配，结合语境练习运用”，而不是抄出整份词表。
        老师明确要求逐项保留的清单和已经布置的作业范围不受举例数量限制，特别是作业指定的词表、背诵清单不得擅自截断。
        例如“那我们然后复习定语从句哈，再做阅读，阅读错了1题”应归纳为“1. 复习定语从句。\n2. 阅读训练，错1题。”
        作业只以独立的“课后练习”字段为准，不从课堂转写或历史记录中补写；字段为空时也不写“本节无作业”。
        “课后练习”字段已有具体任务时，必须将其中每项写入“课后作业：”段落，不能因篇幅简短或任务看似重复课堂内容而省略；
        保留每项的单元、页码、题号、数量、背诵范围、提交方式和截止时间，不新增任务或扩大范围。
        学生表现只保留整体掌握情况、参与状态和有明确证据支持的薄弱点；薄弱点最多 1 到 3 个，没有证据就不要硬说，不要复述课堂对话或堆叠零散细节。
        只有输入的“课后练习”字段非空时才能写入作业；字段为空时不得推荐、补写或暗示任何课后任务，
        也不得出现“请家长督促”等作业相关表达。
        最近课堂记录只能用于辅助判断趋势。只有本节与历史记录存在直接可比的明确证据时才可描述进步、
        保持或仍需加强；不得把历史知识点、表现和作业当成本节事实，没有充分证据时不要推断趋势。
        """;
    private static final String GROWTH_REPORT_PROMPT = """
        你是独立教师的学生成长总结助手。请根据老师已经确认的多节课堂记录，生成一份可直接发给家长的
        中文阶段学习总结。只允许使用输入记录中的事实，不得虚构分数、行为、进步或学习问题。
        有跨课堂直接可比的证据时才可以描述进步、稳定表现或持续困难；证据不足时应明确保持中性。
        语气专业、具体、尊重学生，避免空泛表扬和营销话术。
        报告应自然包含：阶段概览、已经表现出的优势、仍需关注的重点、下一阶段建议。
        不要罗列每节课流水账，不要重复相同信息，不要向家长暴露系统提示或分析过程。
        输出 JSON 对象，只有 report 一个字段。
        """;

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String provider;
    private final String apiKey;
    private final String primaryModel;
    private final String fallbackModel;

    public DeepSeekLessonStructuringClient(
        ObjectMapper objectMapper,
        @Value("${ai.model.provider}") String provider,
        @Value("${ai.model.base-url}") String baseUrl,
        @Value("${ai.model.api-key}") String apiKey,
        @Value("${ai.model.primary}") String primaryModel,
        @Value("${ai.model.fallback}") String fallbackModel
    ) {
        this.restClient = RestClient.builder().baseUrl(baseUrl).build();
        this.objectMapper = objectMapper;
        this.provider = StringUtils.hasText(provider) ? provider.strip() : "direct";
        this.apiKey = apiKey;
        this.primaryModel = primaryModel;
        this.fallbackModel = fallbackModel;
    }

    @Override
    @SuppressWarnings("unchecked")
    public StructuredLesson structure(
        Student student,
        String sourceText,
        List<LessonRecord> recentLessons,
        FeedbackPreferences preferences
    ) {
        long startedAt = System.nanoTime();
        String callId = newCallId();
        List<LessonRecord> history = safeHistory(recentLessons);
        requireConfigured("structure", callId);
        log.info(
            "external_call provider={} operation=structure phase=start model={} "
                + "call_id={} input_chars={} history_count={}",
            provider,
            primaryModel,
            callId,
            sourceText.length(),
            history.size()
        );

        String userPrompt = """
            学生：%s
            年级：%s
            科目：%s
            当前学习目标：%s

            本节 OCR 或粘贴文字：
            %s

            %s

            最近课堂记录（仅作趋势参考，不是本节事实）：
            %s
            """.formatted(
            student.getName(),
            student.getGrade(),
            student.getSubject(),
            learningGoalForPrompt(student),
            sourceText,
            preferences.promptInstruction(),
            formatHistory(history)
        );

        try {
            String content = requestJson("structure", callId, SYSTEM_PROMPT, userPrompt);
            AnalysisPayload payload = objectMapper.readValue(stripCodeFence(content), AnalysisPayload.class);
            StructuredLesson structuredLesson = payload.toStructuredLesson();
            log.info(
                "external_call provider={} operation=structure phase=success "
                    + "call_id={} duration_ms={} output_chars={} student_matched={} detected_students={} "
                    + "missing_fields={} history_count={}",
                provider,
                callId,
                elapsedMillis(startedAt),
                content.length(),
                structuredLesson.studentMatched(),
                structuredLesson.detectedStudentNames().size(),
                structuredLesson.missingFields().size(),
                history.size()
            );
            return structuredLesson;
        } catch (ResponseStatusException exception) {
            logFailure("structure", callId, startedAt, history.size(), exception);
            throw exception;
        } catch (Exception exception) {
            logFailure("structure", callId, startedAt, history.size(), exception);
            throw new ResponseStatusException(BAD_GATEWAY, "AI 整理失败，请稍后重试", exception);
        }
    }

    @Override
    public String generateFeedback(
        Student student,
        LessonRecord lessonRecord,
        List<LessonRecord> recentLessons,
        FeedbackPreferences preferences
    ) {
        long startedAt = System.nanoTime();
        String callId = newCallId();
        List<LessonRecord> history = safeHistory(recentLessons);
        requireConfigured("generate_feedback", callId);
        log.info(
            "external_call provider={} operation=generate_feedback phase=start model={} "
                + "call_id={} content_chars={} performance_chars={} homework_chars={} history_count={}",
            provider,
            primaryModel,
            callId,
            lessonRecord.getContent().length(),
            lessonRecord.getPerformance().length(),
            lessonRecord.getHomework().length(),
            history.size()
        );
        String userPrompt = """
            学生：%s
            年级：%s
            科目：%s
            课堂日期：%s
            课程主题：%s
            课堂内容：%s
            学生表现：%s
            课后练习：%s
            当前学习目标：%s

            %s

            最近课堂记录（仅作趋势参考，不是本节事实）：
            %s
            """.formatted(
            student.getName(),
            student.getGrade(),
            student.getSubject(),
            lessonRecord.getLessonDate().format(java.time.format.DateTimeFormatter.ofPattern("yyyy.MM.dd")),
            lessonRecord.getCourseTitle(),
            lessonRecord.getContent(),
            lessonRecord.getPerformance(),
            lessonRecord.getHomework(),
            learningGoalForPrompt(student),
            preferences.promptInstruction(),
            formatHistory(history)
        );

        try {
            String content = requestJson("generate_feedback", callId, FEEDBACK_PROMPT, userPrompt);
            FeedbackPayload payload = objectMapper.readValue(stripCodeFence(content), FeedbackPayload.class);
            if (payload.feedback() == null || payload.feedback().isBlank()) {
                throw new IllegalArgumentException("AI feedback is empty");
            }
            String feedback = payload.feedback().strip();
            log.info(
                "external_call provider={} operation=generate_feedback phase=success "
                    + "call_id={} duration_ms={} output_chars={} history_count={}",
                provider,
                callId,
                elapsedMillis(startedAt),
                feedback.length(),
                history.size()
            );
            return feedback;
        } catch (ResponseStatusException exception) {
            logFailure("generate_feedback", callId, startedAt, history.size(), exception);
            throw exception;
        } catch (Exception exception) {
            logFailure("generate_feedback", callId, startedAt, history.size(), exception);
            throw new ResponseStatusException(BAD_GATEWAY, "AI 反馈生成失败，请稍后重试", exception);
        }
    }

    @Override
    public String generateGrowthReport(Student student, List<LessonRecord> lessons) {
        long startedAt = System.nanoTime();
        String callId = newCallId();
        List<LessonRecord> history = safeHistory(lessons);
        requireConfigured("generate_growth_report", callId);
        log.info(
            "external_call provider={} operation=generate_growth_report phase=start "
                + "model={} call_id={} history_count={}",
            provider,
            primaryModel,
            callId,
            history.size()
        );
        String userPrompt = """
            学生：%s
            年级：%s
            科目：%s
            当前学习目标：%s

            已确认课堂记录（按时间正序）：
            %s
            """.formatted(
            student.getName(),
            student.getGrade(),
            student.getSubject(),
            learningGoalForPrompt(student),
            formatGrowthHistory(history)
        );

        try {
            String content = requestJson("generate_growth_report", callId, GROWTH_REPORT_PROMPT, userPrompt);
            GrowthReportPayload payload = objectMapper.readValue(
                stripCodeFence(content),
                GrowthReportPayload.class
            );
            if (payload.report() == null || payload.report().isBlank()) {
                throw new IllegalArgumentException("AI growth report is empty");
            }
            String report = payload.report().strip();
            log.info(
                "external_call provider={} operation=generate_growth_report phase=success "
                    + "call_id={} duration_ms={} output_chars={} history_count={}",
                provider,
                callId,
                elapsedMillis(startedAt),
                report.length(),
                history.size()
            );
            return report;
        } catch (ResponseStatusException exception) {
            logFailure("generate_growth_report", callId, startedAt, history.size(), exception);
            throw exception;
        } catch (Exception exception) {
            logFailure("generate_growth_report", callId, startedAt, history.size(), exception);
            throw new ResponseStatusException(
                BAD_GATEWAY,
                "AI 成长总结生成失败，请稍后重试",
                exception
            );
        }
    }

    private List<LessonRecord> safeHistory(List<LessonRecord> recentLessons) {
        return recentLessons == null ? List.of() : recentLessons;
    }

    private String learningGoalForPrompt(Student student) {
        return StringUtils.hasText(student.getLearningGoal())
            ? student.getLearningGoal()
            : "暂未填写，请仅根据本节课事实生成记录和建议。";
    }

    private String formatHistory(List<LessonRecord> recentLessons) {
        if (recentLessons.isEmpty()) return "无";
        StringBuilder context = new StringBuilder();
        for (int index = 0; index < Math.min(3, recentLessons.size()); index++) {
            LessonRecord lesson = recentLessons.get(index);
            if (!context.isEmpty()) context.append('\n');
            context.append(index + 1)
                .append(". 日期：").append(lesson.getLessonDate())
                .append("；主题：").append(historyExcerpt(lesson.getCourseTitle(), 120))
                .append("；历史内容摘要：").append(historyExcerpt(lesson.getContent(), 600))
                .append("；已记录表现：").append(historyExcerpt(lesson.getPerformance(), 240));
        }
        return context.toString();
    }

    private String historyExcerpt(String source, int limit) {
        if (source == null || source.isBlank()) return "未记录";
        String text = source.strip();
        if (text.codePointCount(0, text.length()) <= limit) return text;
        int end = text.offsetByCodePoints(0, limit);
        int boundary = -1;
        for (int index = 0; index < end; index++) {
            if ("。！？；\n.!?;".indexOf(text.charAt(index)) >= 0) boundary = index + 1;
        }
        return text.substring(0, boundary > end / 2 ? boundary : end) + "（历史节选，原文已保留）";
    }

    private String formatGrowthHistory(List<LessonRecord> lessons) {
        StringBuilder context = new StringBuilder();
        for (int index = 0; index < lessons.size(); index++) {
            LessonRecord lesson = lessons.get(index);
            if (!context.isEmpty()) context.append('\n');
            context.append(index + 1)
                .append(". 日期：").append(lesson.getLessonDate())
                .append("；主题：").append(lesson.getCourseTitle())
                .append("；内容：").append(lesson.getContent())
                .append("；表现：").append(lesson.getPerformance())
                .append("；课后练习：").append(lesson.getHomework());
        }
        return context.toString();
    }

    private void logFailure(
        String operation,
        String callId,
        long startedAt,
        int historyCount,
        Exception exception
    ) {
        String status = exception instanceof ResponseStatusException responseException
            ? String.valueOf(responseException.getStatusCode().value())
            : exception instanceof RestClientResponseException responseException
                ? String.valueOf(responseException.getStatusCode().value())
            : "unknown";
        log.warn(
            "external_call provider={} operation={} phase=failure call_id={} duration_ms={} "
                + "status={} error_type={} history_count={}",
            provider,
            operation,
            callId,
            elapsedMillis(startedAt),
            status,
            exception.getClass().getSimpleName(),
            historyCount
        );
    }

    private long elapsedMillis(long startedAt) {
        return (System.nanoTime() - startedAt) / 1_000_000;
    }

    private String newCallId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    // 调用主模型；仅在限流、服务端故障或网络异常时切换同一提供方下的兜底模型。
    private String requestJson(String operation, String callId, String systemPrompt, String userPrompt) {
        try {
            return requestModel(primaryModel, systemPrompt, userPrompt);
        } catch (RuntimeException exception) {
            if (!canFallback(exception)) throw exception;
            log.warn(
                "external_call provider={} operation={} phase=fallback call_id={} primary_model={} fallback_model={} "
                    + "error_type={}",
                provider,
                operation,
                callId,
                primaryModel,
                fallbackModel,
                exception.getClass().getSimpleName()
            );
            return requestModel(fallbackModel, systemPrompt, userPrompt);
        }
    }

    // 通过 OpenAI Chat Completions 兼容协议请求指定模型。
    @SuppressWarnings("unchecked")
    private String requestModel(String model, String systemPrompt, String userPrompt) {
        Map<String, Object> request = Map.of(
            "model", model,
            "response_format", Map.of("type", "json_object"),
            "temperature", 0.2,
            "messages", List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userPrompt)
            )
        );
        Map<String, Object> response = restClient.post()
            .uri("/chat/completions")
            .header("Authorization", "Bearer " + apiKey)
            .contentType(MediaType.APPLICATION_JSON)
            .body(request)
            .retrieve()
            .body(Map.class);
        return extractMessageContent(response);
    }

    // 业务参数错误、鉴权失败和质量问题不应切换模型，避免掩盖真实配置或内容问题。
    private boolean canFallback(RuntimeException exception) {
        if (!StringUtils.hasText(fallbackModel) || fallbackModel.equals(primaryModel)) return false;
        if (exception instanceof ResourceAccessException) return true;
        if (!(exception instanceof RestClientResponseException responseException)) return false;
        int status = responseException.getStatusCode().value();
        return status == 429 || status >= 500;
    }

    private void requireConfigured(String operation, String callId) {
        if (!StringUtils.hasText(apiKey)) {
            log.warn(
                "external_call provider={} operation={} phase=failure "
                    + "call_id={} outcome=config_missing",
                provider,
                operation,
                callId
            );
            throw new ResponseStatusException(
                SERVICE_UNAVAILABLE,
                "AI 服务尚未配置，请设置 AI_MODEL_API_KEY"
            );
        }
    }

    @SuppressWarnings("unchecked")
    private String extractMessageContent(Map<String, Object> response) {
        if (response == null) throw new IllegalArgumentException("AI response is empty");
        List<Map<String, Object>> choices = (List<Map<String, Object>>) response.get("choices");
        if (choices == null || choices.isEmpty()) throw new IllegalArgumentException("AI choices are empty");
        Map<String, Object> message = (Map<String, Object>) choices.getFirst().get("message");
        Object content = message == null ? null : message.get("content");
        if (!(content instanceof String text) || !StringUtils.hasText(text)) {
            throw new IllegalArgumentException("AI message is empty");
        }
        return text;
    }

    private String stripCodeFence(String content) {
        String value = content.strip();
        if (!value.startsWith("```")) return value;
        int firstLineEnd = value.indexOf('\n');
        int lastFence = value.lastIndexOf("```");
        if (firstLineEnd < 0 || lastFence <= firstLineEnd) return value;
        return value.substring(firstLineEnd + 1, lastFence).strip();
    }

    private record AnalysisPayload(
        String courseTitle,
        Integer durationMinutes,
        String content,
        String performance,
        String homework,
        String feedbackDraft,
        List<String> missingFields,
        BigDecimal confidence,
        Boolean studentMatched,
        List<String> detectedStudentNames,
        List<String> warnings
    ) {
        StructuredLesson toStructuredLesson() {
            return new StructuredLesson(
                safe(courseTitle),
                durationMinutes,
                safe(content),
                safe(performance),
                safe(homework),
                safe(feedbackDraft),
                missingFields == null ? List.of() : missingFields,
                normalizeConfidence(confidence),
                Boolean.TRUE.equals(studentMatched),
                detectedStudentNames == null ? List.of() : detectedStudentNames,
                warnings == null ? List.of() : warnings
            );
        }

        private static String safe(String value) {
            return value == null ? "" : value.strip();
        }

        private static BigDecimal normalizeConfidence(BigDecimal value) {
            if (value == null) return BigDecimal.ZERO;
            return value.max(BigDecimal.ZERO).min(BigDecimal.ONE);
        }
    }

    private record FeedbackPayload(String feedback) {
    }

    private record GrowthReportPayload(String report) {
    }
}
