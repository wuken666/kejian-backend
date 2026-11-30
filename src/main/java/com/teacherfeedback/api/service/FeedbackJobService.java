package com.teacherfeedback.api.service;

import com.teacherfeedback.api.auth.TeacherContext;
import com.teacherfeedback.api.dao.StudentRepository;
import com.teacherfeedback.api.dto.TeacherFeedbackDtos.CreateLessonRequest;
import com.teacherfeedback.api.dto.TeacherFeedbackDtos.GenerateLessonFeedbackRequest;
import com.teacherfeedback.api.dto.TeacherFeedbackDtos.RegenerateFeedbackRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import static org.springframework.http.HttpStatus.*;

@Service
@EnableScheduling
public class FeedbackJobService {
    public record Job(String id, String courseTitle, String status, Long lessonId,
                      Long studentId, Long scheduledLessonId, String lessonDate, String failureReason) {
        public Job(String id, String courseTitle, String status, Long lessonId) {
            this(id, courseTitle, status, lessonId, null, null, null, null);
        }
    }
    private static final String JOB_SELECT = "SELECT j.id,j.course_title,j.status,j.lesson_id,j.student_id,"
        + "COALESCE(l.scheduled_lesson_id,CAST(NULLIF(JSON_UNQUOTE(JSON_EXTRACT(j.request_json,'$.scheduledLessonId')),'null') AS UNSIGNED)) scheduled_id,"
        + "COALESCE(CAST(l.lesson_date AS CHAR),NULLIF(JSON_UNQUOTE(JSON_EXTRACT(j.request_json,'$.lessonDate')),'null')) lesson_date,j.failure_reason "
        + "FROM feedback_jobs j LEFT JOIN lesson_records l ON l.id=j.lesson_id ";
    private static final org.springframework.jdbc.core.RowMapper<Job> JOB_MAPPER = (rs, row) -> new Job(
        rs.getString(1), rs.getString(2), rs.getString(3), rs.getObject(4, Long.class),
        rs.getObject(5, Long.class), rs.getObject(6, Long.class), rs.getString(7), rs.getString(8));
    private final JdbcTemplate jdbc;
    private final StudentRepository students;
    private final LessonRecordService lessons;
    private final FeedbackService feedbacks;
    private final ObjectMapper mapper;
    private final TransactionTemplate transaction;

    public FeedbackJobService(JdbcTemplate jdbc, StudentRepository students, LessonRecordService lessons,
                              ObjectMapper mapper, PlatformTransactionManager manager, FeedbackService feedbacks) {
        this.jdbc = jdbc;
        this.students = students;
        this.lessons = lessons;
        this.feedbacks = feedbacks;
        this.mapper = mapper;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public Job submit(Long studentId, CreateLessonRequest request) {
        var student = TeacherContext.requireStudent(students, studentId);
        LessonContentQuality.requireMeaningfulLesson(request.courseTitle(), request.content(), request.performance(), request.homework());
        String json = mapper.writeValueAsString(request);
        String identity = request.scheduledLessonId() != null ? "scheduled:" + request.scheduledLessonId()
            : request.analysisId() != null ? "analysis:" + request.analysisId() : json;
        String key;
        try {
            key = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(identity.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
        // The unique key also deduplicates retries after a lost submission response across instances.
        jdbc.update("INSERT INTO feedback_jobs (id,teacher_id,student_id,request_key,request_json,course_title,status) VALUES (?,?,?,?,?,?,'PENDING') ON DUPLICATE KEY UPDATE request_key=request_key",
            UUID.randomUUID().toString(), student.getTeacherId(), studentId, key, json, request.courseTitle());
        return jdbc.queryForObject(JOB_SELECT + "WHERE j.teacher_id=? AND j.student_id=? AND j.request_key=?",
            JOB_MAPPER, student.getTeacherId(), studentId, key);
    }

    public List<Job> list(Long studentId) {
        var student = TeacherContext.requireStudent(students, studentId);
        return jdbc.query(JOB_SELECT + "WHERE j.teacher_id=? AND j.student_id=? ORDER BY j.created_at DESC LIMIT 30",
            JOB_MAPPER, student.getTeacherId(), studentId);
    }

    public List<Job> listCurrentTeacher() {
        Long teacherId = TeacherContext.currentTeacherId();
        if (teacherId == null) throw new ResponseStatusException(UNAUTHORIZED);
        return jdbc.query(JOB_SELECT + "WHERE j.teacher_id=? ORDER BY j.created_at DESC LIMIT 200",
            JOB_MAPPER, teacherId);
    }

    @org.springframework.transaction.annotation.Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Job submitGeneration(Long studentId, Long lessonId, GenerateLessonFeedbackRequest request) {
        var student = TeacherContext.requireStudent(students, studentId);
        var running = jdbc.query(JOB_SELECT + "WHERE j.teacher_id=? AND j.student_id=? AND j.lesson_id=? AND j.status IN ('PENDING','RUNNING') ORDER BY j.created_at DESC LIMIT 1",
            JOB_MAPPER, student.getTeacherId(), studentId, lessonId);
        if (!running.isEmpty()) return running.getFirst();
        var records = jdbc.queryForList("SELECT course_title FROM lesson_records WHERE id=? AND student_id=? FOR UPDATE", lessonId, studentId);
        if (records.isEmpty()) throw new ResponseStatusException(NOT_FOUND, "课堂记录不存在");
        // Serialize submissions on the lesson, so different devices also share one active job.
        var active = jdbc.query(JOB_SELECT + "WHERE j.teacher_id=? AND j.student_id=? AND j.lesson_id=? AND j.status IN ('PENDING','RUNNING') ORDER BY j.created_at DESC LIMIT 1",
            JOB_MAPPER, student.getTeacherId(), studentId, lessonId);
        if (!active.isEmpty()) return active.getFirst();
        String key = digest("generate:" + lessonId + ":" + request.requestId());
        jdbc.update("INSERT INTO feedback_jobs (id,teacher_id,student_id,request_key,request_json,course_title,status,lesson_id,job_type) VALUES (?,?,?,?,?,?,'PENDING',?,'GENERATE') ON DUPLICATE KEY UPDATE request_key=request_key",
            UUID.randomUUID().toString(), student.getTeacherId(), studentId, key, mapper.writeValueAsString(request), records.getFirst().get("course_title"), lessonId);
        return jdbc.queryForObject(JOB_SELECT + "WHERE j.teacher_id=? AND j.student_id=? AND j.request_key=?",
            JOB_MAPPER, student.getTeacherId(), studentId, key);
    }

    public CreateLessonRequest getFailedRequest(Long studentId, String id) {
        var student = TeacherContext.requireStudent(students, studentId);
        var payloads = jdbc.queryForList("SELECT request_json FROM feedback_jobs WHERE id=? AND student_id=? AND teacher_id=? AND status='FAILED' AND job_type='CREATE'",
            String.class, id, studentId, student.getTeacherId());
        if (payloads.isEmpty()) throw new ResponseStatusException(CONFLICT, "任务状态已变更，请刷新后查看");
        return mapper.readValue(payloads.getFirst(), CreateLessonRequest.class);
    }

    public void repair(Long studentId, String id, CreateLessonRequest request) {
        var original = getFailedRequest(studentId, id);
        if (!java.util.Objects.equals(original.scheduledLessonId(), request.scheduledLessonId())
            || !java.util.Objects.equals(original.analysisId(), request.analysisId()))
            throw new ResponseStatusException(BAD_REQUEST, "不能更改课堂归属");
        LessonContentQuality.requireMeaningfulLesson(request.courseTitle(), request.content(), request.performance(), request.homework());
        if (jdbc.update("UPDATE feedback_jobs SET request_json=?,course_title=?,status='PENDING',failure_reason=NULL,updated_at=CURRENT_TIMESTAMP WHERE id=? AND student_id=? AND teacher_id=? AND status='FAILED'",
            mapper.writeValueAsString(request), request.courseTitle(), id, studentId, TeacherContext.currentTeacherId()) != 1)
            throw new ResponseStatusException(CONFLICT, "任务状态已变更，请刷新后查看");
    }

    private String digest(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }

    @org.springframework.transaction.annotation.Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void retry(Long studentId, String id) {
        var student = TeacherContext.requireStudent(students, studentId);
        var targets = jdbc.queryForList("SELECT lesson_id FROM feedback_jobs WHERE id=? AND student_id=? AND teacher_id=? AND job_type='GENERATE'",
            Long.class, id, studentId, student.getTeacherId());
        if (!targets.isEmpty()) {
            Long lessonId = targets.getFirst();
            jdbc.queryForList("SELECT id FROM lesson_records WHERE id=? AND student_id=? FOR UPDATE", Long.class, lessonId, studentId);
            Integer active = jdbc.queryForObject("SELECT COUNT(*) FROM feedback_jobs WHERE student_id=? AND lesson_id=? AND status IN ('PENDING','RUNNING')",
                Integer.class, studentId, lessonId);
            if (active != null && active > 0) throw new ResponseStatusException(CONFLICT, "本节反馈正在生成，请稍后查看");
        }
        if (jdbc.update("UPDATE feedback_jobs SET status='PENDING',failure_reason=NULL,updated_at=CURRENT_TIMESTAMP WHERE id=? AND student_id=? AND teacher_id=? AND status='FAILED'",
            id, studentId, student.getTeacherId()) == 0) throw new ResponseStatusException(CONFLICT, "任务不存在或仍在生成，请刷新后查看");
    }

    @Scheduled(fixedDelay = 2000)
    public void processNext() {
        // A crash rolls back both the lesson and success marker. Stale work becomes visibly retryable.
        jdbc.update("UPDATE feedback_jobs SET status='FAILED',failure_reason='生成中断，课堂内容已保留，可以重试',updated_at=CURRENT_TIMESTAMP WHERE status='RUNNING' AND updated_at < TIMESTAMPADD(MINUTE,-10,CURRENT_TIMESTAMP)");
        var ids = jdbc.queryForList("SELECT id FROM feedback_jobs WHERE status='PENDING' ORDER BY created_at LIMIT 1", String.class);
        if (ids.isEmpty()) return;
        String id = ids.getFirst();
        if (jdbc.update("UPDATE feedback_jobs SET status='RUNNING',updated_at=CURRENT_TIMESTAMP WHERE id=? AND status='PENDING'", id) != 1) return;
        try {
            transaction.executeWithoutResult(tx -> {
                var row = jdbc.queryForMap("SELECT teacher_id,student_id,request_json,job_type,lesson_id FROM feedback_jobs WHERE id=? FOR UPDATE", id);
                TeacherContext.set(((Number) row.get("teacher_id")).longValue());
                if ("GENERATE".equals(row.get("job_type"))) {
                    var preferences = mapper.readValue((String) row.get("request_json"), GenerateLessonFeedbackRequest.class);
                    Long lessonId = ((Number) row.get("lesson_id")).longValue();
                    feedbacks.generateForLesson(((Number) row.get("student_id")).longValue(), lessonId,
                        new RegenerateFeedbackRequest(preferences.feedbackTone(), preferences.feedbackLength()));
                    jdbc.update("UPDATE feedback_jobs SET status='SUCCEEDED',lesson_id=?,updated_at=CURRENT_TIMESTAMP WHERE id=?", lessonId, id);
                    return;
                }
                var request = mapper.readValue((String) row.get("request_json"), CreateLessonRequest.class);
                if (request.scheduledLessonId() != null) {
                    var existing = jdbc.queryForList("SELECT id FROM lesson_records WHERE student_id=? AND scheduled_lesson_id=? ORDER BY id LIMIT 1",
                        Long.class, row.get("student_id"), request.scheduledLessonId());
                    if (!existing.isEmpty()) {
                        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM feedbacks WHERE lesson_record_id=?", Integer.class, existing.getFirst());
                        if (count != null && count == 0) feedbacks.generateForLesson(((Number) row.get("student_id")).longValue(), existing.getFirst(),
                            new RegenerateFeedbackRequest(request.feedbackTone(), request.feedbackLength()));
                        jdbc.update("UPDATE feedback_jobs SET status='SUCCEEDED',lesson_id=?,updated_at=CURRENT_TIMESTAMP WHERE id=?", existing.getFirst(), id);
                        return;
                    }
                }
                var result = lessons.createLesson(((Number) row.get("student_id")).longValue(), request);
                jdbc.update("UPDATE feedback_jobs SET status='SUCCEEDED',lesson_id=?,updated_at=CURRENT_TIMESTAMP WHERE id=?", result.lessonRecord().id(), id);
            });
            org.slf4j.LoggerFactory.getLogger(getClass()).info("feedback_job id={} phase=success", id);
        } catch (Exception error) {
            org.slf4j.LoggerFactory.getLogger(getClass()).warn("feedback_job id={} phase=failure error_type={}", id, error.getClass().getSimpleName());
            String reason = error instanceof ResponseStatusException status && status.getStatusCode().is4xxClientError()
                ? status.getReason() : error instanceof org.springframework.dao.DataIntegrityViolationException
                ? "课堂内容保存失败，请联系管理员处理后重试" : "生成暂未完成，课堂内容已保留，请稍后重试";
            jdbc.update("UPDATE feedback_jobs SET status='FAILED',failure_reason=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                reason == null ? "请稍后重试" : reason.substring(0, Math.min(255, reason.length())), id);
        } finally { TeacherContext.clear(); }
    }
}
