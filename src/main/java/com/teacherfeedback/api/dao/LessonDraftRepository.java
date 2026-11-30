package com.teacherfeedback.api.dao;

import com.teacherfeedback.api.model.LessonDraft;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.List;
import java.time.LocalDateTime;

public interface LessonDraftRepository extends JpaRepository<LessonDraft, Long> {
    interface StudentDraftSummary {
        Long getStudentId();
        String getCourseTitle();
        LocalDateTime getUpdatedAt();
    }

    @org.springframework.data.jpa.repository.Query("SELECT d.student.id AS studentId,d.courseTitle AS courseTitle,d.updatedAt AS updatedAt FROM LessonDraft d WHERE d.student.id IN :ids")
    List<StudentDraftSummary> findSummariesByStudentIds(@org.springframework.data.repository.query.Param("ids") List<Long> ids);

    Optional<LessonDraft> findByStudentId(Long studentId);
    void deleteByStudentId(Long studentId);
}
