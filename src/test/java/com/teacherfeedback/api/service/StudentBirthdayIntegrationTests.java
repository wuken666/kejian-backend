package com.teacherfeedback.api.service;

import com.teacherfeedback.api.auth.TeacherContext;
import com.teacherfeedback.api.client.LessonStructuringClient;
import com.teacherfeedback.api.dao.StudentRepository;
import com.teacherfeedback.api.dto.TeacherFeedbackDtos.CreateStudentRequest;
import com.teacherfeedback.api.dto.TeacherFeedbackDtos.UpdateStudentRequest;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = "auth.require-teacher-token=false")
@Transactional
class StudentBirthdayIntegrationTests {
    @Autowired StudentService service;
    @Autowired StudentRepository students;
    @Autowired EntityManager entities;
    @MockitoBean LessonStructuringClient ai;

    @AfterEach void clearTeacher() { TeacherContext.clear(); }

    @Test void persistsBirthdayThroughCompactListEditOmissionAndClear() {
        TeacherContext.set(1L);
        LocalDate birthday = LocalDate.of(2014, 12, 15);
        Long id = service.createStudent(new CreateStudentRequest("Birthday test", "Grade 8", "English", "", "", null, birthday)).id();
        entities.flush();
        entities.clear();
        assertEquals(birthday, students.findById(id).orElseThrow().getBirthday());
        assertEquals(birthday, service.findStudents(true).stream().filter(student -> student.id().equals(id)).findFirst().orElseThrow().birthday());
        service.updateStudent(id, new UpdateStudentRequest("Birthday test", "Grade 8", "English", ""));
        entities.flush();
        entities.clear();
        assertEquals(birthday, students.findById(id).orElseThrow().getBirthday());
        LocalDate changed = birthday.plusDays(1);
        service.updateStudent(id, new UpdateStudentRequest("Birthday test", "Grade 8", "English", "", "", null, false, changed, false));
        entities.flush();
        entities.clear();
        assertEquals(changed, students.findById(id).orElseThrow().getBirthday());
        TeacherContext.set(99999L);
        assertTrue(service.findStudents(true).isEmpty());
        assertThrows(ResponseStatusException.class, () -> service.updateStudent(id,
            new UpdateStudentRequest("Birthday test", "Grade 8", "English", "", "", null, false, null, true)));
        TeacherContext.set(1L);
        service.updateStudent(id, new UpdateStudentRequest("Birthday test", "Grade 8", "English", "", "", null, false, null, true));
        entities.flush();
        entities.clear();
        assertNull(students.findById(id).orElseThrow().getBirthday());
    }
}
