package com.teacherfeedback.api.dao;

import com.teacherfeedback.api.model.Feedback;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.time.LocalDateTime;

public interface FeedbackRepository extends JpaRepository<Feedback, Long> {
    interface StudentFeedbackSummary {
        Long getStudentId();
        Long getId();
        LocalDateTime getConfirmedAt();
        LocalDateTime getRevision();
        boolean getNeedsUpdate();
    }

    @org.springframework.data.jpa.repository.Query(value = "SELECT studentId,id,confirmedAt,revision,needsUpdate FROM ("
        + "SELECT l.student_id AS studentId,f.id,f.confirmed_at AS confirmedAt,COALESCE(f.revised_at,f.created_at) AS revision,f.needs_update AS needsUpdate,"
        + "ROW_NUMBER() OVER (PARTITION BY l.student_id ORDER BY f.created_at DESC,f.id DESC) AS position_in_student "
        + "FROM feedbacks f JOIN lesson_records l ON l.id=f.lesson_record_id WHERE l.student_id IN (:ids)) recent WHERE position_in_student=1", nativeQuery = true)
    List<StudentFeedbackSummary> findLatestSummariesByStudentIds(@org.springframework.data.repository.query.Param("ids") List<Long> ids);

    List<Feedback> findByLessonRecordStudentIdOrderByCreatedAtDesc(Long studentId);
    Optional<Feedback> findByIdAndLessonRecordStudentId(Long id, Long studentId);
    Optional<Feedback> findFirstByLessonRecordIdOrderByIdDesc(Long lessonId);
    Optional<Feedback> findFirstByLessonRecordStudentIdOrderByCreatedAtDesc(Long studentId);
}
