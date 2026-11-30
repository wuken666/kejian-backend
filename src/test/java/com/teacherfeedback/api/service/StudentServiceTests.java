package com.teacherfeedback.api.service;

import com.teacherfeedback.api.dao.LessonDraftRepository;
import com.teacherfeedback.api.dao.FeedbackRepository;
import com.teacherfeedback.api.dao.LessonRecordRepository;
import com.teacherfeedback.api.dao.StudentRepository;
import com.teacherfeedback.api.dto.TeacherFeedbackDtos.StudentResponse;
import com.teacherfeedback.api.dto.TeacherFeedbackDtos.SaveLessonDraftRequest;
import com.teacherfeedback.api.dto.TeacherFeedbackDtos.UpdateStudentRequest;
import com.teacherfeedback.api.model.LessonDraft;
import com.teacherfeedback.api.model.Student;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class StudentServiceTests {

    @Test
    void storesBirthdayAndPreservesOmittedValueWhileAllowingExplicitClear() {
        when(studentRepository.save(any(Student.class))).thenAnswer(call -> call.getArgument(0));
        LocalDate birthday = LocalDate.of(2014, 12, 15);
        var created = service().createStudent(new com.teacherfeedback.api.dto.TeacherFeedbackDtos.CreateStudentRequest(
            "Birthday student", "Grade 8", "English", "", "", null, birthday));
        assertEquals(birthday, created.birthday());
        Student student = new Student("Birthday student", "Grade 8", "English", "");
        student.setBirthday(birthday);
        when(studentRepository.findById(2L)).thenReturn(Optional.of(student));
        assertEquals(birthday, service().updateStudent(2L,
            new UpdateStudentRequest("Birthday student", "Grade 8", "English", "")).birthday());
        LocalDate changed = birthday.plusDays(1);
        assertEquals(changed, service().updateStudent(2L,
            new UpdateStudentRequest("Birthday student", "Grade 8", "English", "", "", null, false, changed, false)).birthday());
        assertEquals(null, service().updateStudent(2L,
            new UpdateStudentRequest("Birthday student", "Grade 8", "English", "", "", null, false, null, true)).birthday());
    }

    @Test
    void rejectsFutureBirthdaysButAllowsMissingAndCurrentDates() {
        try (var factory = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            var future = new com.teacherfeedback.api.dto.TeacherFeedbackDtos.CreateStudentRequest(
                "Student", "Grade 8", "English", "", "", null, LocalDate.now().plusDays(1));
            org.junit.jupiter.api.Assertions.assertFalse(validator.validate(future).isEmpty());
            var today = new com.teacherfeedback.api.dto.TeacherFeedbackDtos.CreateStudentRequest(
                "Student", "Grade 8", "English", "", "", null, LocalDate.now());
            org.junit.jupiter.api.Assertions.assertTrue(validator.validate(today).isEmpty());
            org.junit.jupiter.api.Assertions.assertTrue(validator.validate(new UpdateStudentRequest(
                "Student", "Grade 8", "English", "")).isEmpty());
        }
    }

    @Test
    void batchesStudentListMetadataAndKeepsActualLessonCount() {
        var students = java.util.stream.LongStream.rangeClosed(1, 20).mapToObj(id -> {
            var student = new Student(7L, "Student " + id, "Grade 8", "English", "");
            org.springframework.test.util.ReflectionTestUtils.setField(student, "id", id);
            return student;
        }).toList();
        var ids = students.stream().map(Student::getId).toList();
        var count = mock(LessonRecordRepository.StudentLessonCount.class);
        when(count.getStudentId()).thenReturn(1L);
        when(count.getLessonCount()).thenReturn(40L);
        var preview = mock(LessonRecordRepository.StudentLessonPreview.class);
        when(preview.getStudentId()).thenReturn(1L);
        when(preview.getId()).thenReturn(40L);
        when(preview.getTitle()).thenReturn("Recent lesson");
        when(preview.getDate()).thenReturn(LocalDate.of(2026, 11, 30));
        when(preview.getSummary()).thenReturn("Reviewed grammar");
        when(studentRepository.findAllByTeacherId(7L)).thenReturn(students);
        when(lessonRecordRepository.countLessonsByStudentIds(ids)).thenReturn(List.of(count));
        when(lessonRecordRepository.findRecentPreviewsByStudentIds(ids)).thenReturn(List.of(preview));
        com.teacherfeedback.api.auth.TeacherContext.set(7L);
        try {
            var result = service().findStudents(true);
            assertEquals(20, result.size());
            assertEquals(40, result.getFirst().lessonCount());
            assertEquals(1, result.getFirst().records().size());
            assertEquals(0, result.get(1).lessonCount());
            verify(studentRepository, never()).findAll();
            verify(lessonRecordRepository).countLessonsByStudentIds(ids);
            verify(lessonRecordRepository).findRecentPreviewsByStudentIds(ids);
            verify(lessonDraftRepository).findSummariesByStudentIds(ids);
            verify(feedbackRepository).findLatestSummariesByStudentIds(ids);
            verify(lessonRecordRepository, never()).findByStudentIdOrderByLessonDateDescIdDesc(any());
            verify(lessonDraftRepository, never()).findByStudentId(any());
            verify(feedbackRepository, never()).findFirstByLessonRecordStudentIdOrderByCreatedAtDesc(any());
        } finally { com.teacherfeedback.api.auth.TeacherContext.clear(); }
    }

    @Test
    void emptyStudentListDoesNotQueryHistory() {
        when(studentRepository.findAll()).thenReturn(List.of());
        assertEquals(List.of(), service().findStudents(true));
        verifyNoInteractions(lessonRecordRepository, lessonDraftRepository, feedbackRepository);
    }

    @Test
    void storesFeeAndPreservesOmittedFeeWhileAllowingExplicitClear() {
        Student student = new Student("小雨", "初二", "英语", "");
        when(studentRepository.findById(2L)).thenReturn(Optional.of(student));
        assertEquals(new BigDecimal("150.25"), service().updateStudent(2L,
            new UpdateStudentRequest("小雨", "初二", "英语", "", "", new BigDecimal("150.25"))).lessonFee());
        assertEquals(new BigDecimal("150.25"), service().updateStudent(2L,
            new UpdateStudentRequest("小雨", "初二", "英语", "")).lessonFee());
        assertEquals(null, service().updateStudent(2L,
            new UpdateStudentRequest("小雨", "初二", "英语", "", "", null, true)).lessonFee());
        assertEquals(BigDecimal.ZERO, service().updateStudent(2L,
            new UpdateStudentRequest("小雨", "初二", "英语", "", "", BigDecimal.ZERO)).lessonFee());
    }

    @Test
    void validatesFeePrecisionAndRange() {
        try (var factory = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            for (String invalid : List.of("-1", "1.001", "1000000")) {
                var request = new com.teacherfeedback.api.dto.TeacherFeedbackDtos.CreateStudentRequest(
                    "小雨", "初二", "英语", "", "", new BigDecimal(invalid));
                org.junit.jupiter.api.Assertions.assertFalse(validator.validate(request).isEmpty());
            }
            var request = new com.teacherfeedback.api.dto.TeacherFeedbackDtos.CreateStudentRequest(
                "小雨", "初二", "英语", "", "", new BigDecimal("999999.99"));
            org.junit.jupiter.api.Assertions.assertTrue(validator.validate(request).isEmpty());
        }
    }

    @Mock
    private StudentRepository studentRepository;
    @Mock
    private LessonRecordRepository lessonRecordRepository;
    @Mock
    private LessonDraftRepository lessonDraftRepository;
    @Mock
    private FeedbackRepository feedbackRepository;

    @Test
    void createsStudentWithOptionalTrimmedAddress() {
        when(studentRepository.save(org.mockito.ArgumentMatchers.any(Student.class)))
            .thenAnswer(call -> call.getArgument(0));
        var response = service().createStudent(
            new com.teacherfeedback.api.dto.TeacherFeedbackDtos.CreateStudentRequest("小雨", "初二", "英语", "", " 测试小区 1 号 "));
        assertEquals("测试小区 1 号", response.address());
        var withoutAddress = service().createStudent(
            new com.teacherfeedback.api.dto.TeacherFeedbackDtos.CreateStudentRequest("小林", "初二", "英语", ""));
        assertEquals("", withoutAddress.address());
    }

    @Test
    void updatesClearsAndPreservesOmittedAddress() {
        Student student = new Student("小雨", "初二", "英语", "");
        when(studentRepository.findById(2L)).thenReturn(Optional.of(student));
        var service = service();
        assertEquals("测试街道", service.updateStudent(2L,
            new UpdateStudentRequest("小雨", "初二", "英语", "", " 测试街道 ")).address());
        assertEquals("测试街道", service.updateStudent(2L,
            new UpdateStudentRequest("小雨", "初二", "英语", "")).address());
        assertEquals("", service.updateStudent(2L,
            new UpdateStudentRequest("小雨", "初二", "英语", "", " ")).address());
    }

    @Test
    void updatesProfileUsedByFutureAiCalls() {
        Student student = new Student("小雨", "初二", "英语", "巩固语法");
        when(studentRepository.findById(2L)).thenReturn(Optional.of(student));
        when(lessonRecordRepository.findByStudentIdOrderByLessonDateDescIdDesc(null))
            .thenReturn(List.of());
        when(lessonDraftRepository.findByStudentId(null)).thenReturn(Optional.empty());

        StudentResponse response = service().updateStudent(
            2L,
            new UpdateStudentRequest(
                " 小雨 ",
                " 初三 ",
                " 英语 ",
                " 提升长难句分析和写作表达 "
            )
        );

        assertEquals("小雨", response.name());
        assertEquals("初三", response.grade());
        assertEquals("英语", response.subject());
        assertEquals("提升长难句分析和写作表达", response.goal());
    }

    @Test
    void rejectsMissingStudent() {
        when(studentRepository.findById(99L)).thenReturn(Optional.empty());

        assertThrows(
            ResponseStatusException.class,
            () -> service().updateStudent(
                99L,
                new UpdateStudentRequest("小雨", "初三", "英语", "学习目标")
            )
        );
    }

    @Test
    void acceptsAnOmittedLearningGoal() {
        Student student = new Student("小雨", "初二", "英语", null);

        assertEquals("", student.getLearningGoal());
    }

    @Test
    void includesUnfinishedDraftSummaryInStudentResponse() {
        Student student = new Student("小雨", "初二", "英语", "巩固语法");
        LessonDraft draft = new LessonDraft(
            student,
            new SaveLessonDraftRequest(
                "定语从句复习",
                60,
                "复习关系代词",
                "",
                "",
                LocalDate.of(2026, 7, 22),
                null
            )
        );
        when(studentRepository.findById(3L)).thenReturn(Optional.of(student));
        when(lessonDraftRepository.findByStudentId(null)).thenReturn(Optional.of(draft));
        when(lessonRecordRepository.findByStudentIdOrderByLessonDateDescIdDesc(null))
            .thenReturn(List.of());

        StudentResponse response = service().updateStudent(
            3L,
            new UpdateStudentRequest("小雨", "初二", "英语", "巩固语法")
        );

        assertEquals("定语从句复习", response.draftTitle());
        assertEquals(draft.getUpdatedAt(), response.draftUpdatedAt());
    }

    private StudentService service() {
        return new StudentService(
            studentRepository,
            lessonRecordRepository,
            lessonDraftRepository,
            feedbackRepository
        );
    }

    @Test
    void graduatesAndRestoresWithoutDeletingHistory() {
        Student student = new Student("小雨", "初二", "英语", "巩固语法");
        student.recordLessonOn(LocalDate.of(2026, 11, 5));
        when(studentRepository.findById(2L)).thenReturn(Optional.of(student));
        assertEquals(false, student.isGraduated());
        assertEquals(true, service().setGraduated(2L, true).graduated());
        assertEquals(false, service().setGraduated(2L, false).graduated());
        assertEquals(LocalDate.of(2026, 11, 5), student.getLastLessonDate());
        assertEquals("巩固语法", student.getLearningGoal());
        org.mockito.Mockito.verify(studentRepository, org.mockito.Mockito.never()).delete(student);
    }

    @Test
    void rejectsGraduationOfAnotherTeachersStudent() {
        Student student = new Student(1L, "小雨", "初二", "英语", "");
        when(studentRepository.findById(2L)).thenReturn(Optional.of(student));
        com.teacherfeedback.api.auth.TeacherContext.set(99L);
        try {
            assertThrows(ResponseStatusException.class, () -> service().setGraduated(2L, true));
            assertEquals(false, student.isGraduated());
        } finally {
            com.teacherfeedback.api.auth.TeacherContext.clear();
        }
    }
}
