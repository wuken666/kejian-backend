package com.teacherfeedback.api.service;

import com.teacherfeedback.api.auth.TeacherContext;
import com.teacherfeedback.api.client.LessonStructuringClient;
import com.teacherfeedback.api.dao.FeedbackRepository;
import com.teacherfeedback.api.dao.LessonRecordRepository;
import com.teacherfeedback.api.dao.StudentRepository;
import com.teacherfeedback.api.dto.TeacherFeedbackDtos.*;
import com.teacherfeedback.api.model.Feedback;
import com.teacherfeedback.api.model.LessonRecord;
import com.teacherfeedback.api.model.Student;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.time.LocalDate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = "auth.require-teacher-token=false")
@Transactional(isolation = Isolation.READ_COMMITTED)
class FeedbackWorkflowIntegrationTests {
    @Autowired StudentRepository students;
    @Autowired LessonRecordRepository lessons;
    @Autowired FeedbackRepository feedbacks;
    @Autowired LessonRecordService lessonService;
    @Autowired FeedbackService feedbackService;
    @Autowired FeedbackJobService jobs;
    @Autowired JdbcTemplate jdbc;
    @Autowired StudentService studentService;
    @Autowired com.teacherfeedback.api.dao.LessonDraftRepository drafts;
    @MockitoBean LessonStructuringClient ai;

    @AfterEach void clearTeacher() { TeacherContext.clear(); }

    private LessonRecord lesson() {
        Student student = students.saveAndFlush(new Student("Workflow student", "Grade 8", "English", ""));
        TeacherContext.set(student.getTeacherId());
        return lessons.saveAndFlush(new LessonRecord(student, "Relative clauses", 60,
            "Review relative pronouns and attributive clauses; practice identifying who, which and that.",
            "", "", LocalDate.now()));
    }

    @Test void lessonChangeInvalidatesPersistedConfirmationButNoOpSaveDoesNot() {
        LessonRecord lesson = lesson();
        Feedback feedback = new Feedback(lesson, "PARENT", "Reviewed relative pronouns.");
        feedback.confirm();
        feedbacks.saveAndFlush(feedback);
        Long studentId = lesson.getStudent().getId();
        lessonService.updateLesson(studentId, lesson.getId(), new UpdateLessonRequest(lesson.getCourseTitle(), 60,
            lesson.getContent(), "", "", lesson.getLessonDate()));
        feedbacks.flush();
        assertNotNull(feedback.getConfirmedAt());
        assertFalse(feedback.isNeedsUpdate());
        lessonService.updateLesson(studentId, lesson.getId(), new UpdateLessonRequest(lesson.getCourseTitle(), 60,
            lesson.getContent(), "", "Complete workbook page 12.", lesson.getLessonDate()));
        feedbacks.flush();
        assertTrue(feedbackService.findFeedbacks(studentId).getFirst().needsUpdate());
        assertNull(feedback.getConfirmedAt());
        assertThrows(ResponseStatusException.class, () -> feedbackService.confirmFeedback(studentId, feedback.getId()));
    }

    @Test void differentRequestsShareOneJobAndWorkerRegeneratesWithoutAnotherLesson() {
        LessonRecord lesson = lesson();
        Long studentId = lesson.getStudent().getId();
        Feedback feedback = feedbacks.saveAndFlush(new Feedback(lesson, "PARENT", "Old feedback."));
        when(ai.generateFeedback(any(), any(), any(), any())).thenReturn("Lesson content: reviewed relative pronouns and practiced sentence structure.");
        var first = jobs.submitGeneration(studentId, lesson.getId(), new GenerateLessonFeedbackRequest("first-device", null, null));
        var second = jobs.submitGeneration(studentId, lesson.getId(), new GenerateLessonFeedbackRequest("second-device", null, null));
        assertEquals(first.id(), second.id());
        assertEquals(1, jobs.list(studentId).size());
        verifyNoInteractions(ai);
        jobs.processNext();
        feedbacks.flush();
        assertEquals("SUCCEEDED", jobs.list(studentId).getFirst().status());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM lesson_records WHERE student_id=?", Integer.class, studentId));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM feedbacks WHERE lesson_record_id=?", Integer.class, lesson.getId()));
        assertTrue(feedback.getContent().contains("sentence structure"));
        assertNull(feedback.getConfirmedAt());
    }

    @Test void deletedFeedbackCanBeRestoredOnOriginalLesson() {
        LessonRecord lesson = lesson();
        Long studentId = lesson.getStudent().getId();
        Feedback feedback = feedbacks.saveAndFlush(new Feedback(lesson, "PARENT", "Old feedback."));
        feedbackService.deleteFeedback(studentId, feedback.getId());
        feedbacks.flush();
        when(ai.generateFeedback(any(), any(), any(), any())).thenReturn("Lesson content: practiced relative clauses and sentence structure.");
        var restored = feedbackService.generateForLesson(studentId, lesson.getId(), new RegenerateFeedbackRequest(null, null));
        feedbacks.flush();
        assertNotEquals(feedback.getId(), restored.id());
        assertEquals(lesson.getId(), restored.lessonRecordId());
        assertNull(restored.confirmedAt());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM lesson_records WHERE student_id=?", Integer.class, studentId));
    }

    @Test void compactStudentListUsesThreePreviewsButPreservesCountsAndFeedbackState() {
        LessonRecord first = lesson();
        Student student = first.getStudent();
        for (int index = 1; index < 12; index++) lessons.save(new LessonRecord(student, "History " + index, 60,
            "Raw transcript marker " + "x".repeat(3000), "Performance " + "x".repeat(1000), "", LocalDate.now().minusDays(index)));
        lessons.flush();
        Feedback feedback = new Feedback(first, "PARENT", "Confirmed feedback");
        feedback.confirm();
        feedbacks.saveAndFlush(feedback);
        drafts.saveAndFlush(new com.teacherfeedback.api.model.LessonDraft(student,
            new SaveLessonDraftRequest("Unfinished lesson", 60, "Large draft content", "", "", LocalDate.now(), null)));
        var compact = studentService.findStudents(true).stream().filter(value -> value.id().equals(student.getId())).findFirst().orElseThrow();
        assertEquals(12, compact.lessonCount());
        assertEquals(3, compact.records().size());
        assertEquals(first.getId(), compact.records().getFirst().id());
        assertTrue(compact.records().stream().allMatch(value -> value.summary() == null || value.summary().length() <= 180));
        assertEquals("Unfinished lesson", compact.draftTitle());
        assertEquals(feedback.getId(), compact.latestFeedbackId());
        assertNotNull(compact.latestFeedbackConfirmedAt());
        assertFalse(compact.latestFeedbackNeedsUpdate());
        feedback.markLessonUpdated();
        feedbacks.flush();
        var updated = studentService.findStudents(true).stream().filter(value -> value.id().equals(student.getId())).findFirst().orElseThrow();
        assertTrue(updated.latestFeedbackNeedsUpdate());
        assertNull(updated.latestFeedbackConfirmedAt());
        var legacy = studentService.findStudents(false).stream().filter(value -> value.id().equals(student.getId())).findFirst().orElseThrow();
        assertEquals(12, legacy.records().size());
        TeacherContext.set(99999L);
        assertTrue(studentService.findStudents(true).isEmpty());
    }
}
