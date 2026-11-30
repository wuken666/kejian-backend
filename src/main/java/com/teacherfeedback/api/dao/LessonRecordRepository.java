package com.teacherfeedback.api.dao;

import com.teacherfeedback.api.model.LessonRecord;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.time.LocalDate;

public interface LessonRecordRepository extends JpaRepository<LessonRecord, Long> {
    interface StudentLessonCount {
        Long getStudentId();
        long getLessonCount();
    }

    interface StudentLessonPreview {
        Long getStudentId();
        Long getId();
        String getTitle();
        LocalDate getDate();
        String getSummary();
    }

    @org.springframework.data.jpa.repository.Query("SELECT l.student.id AS studentId, COUNT(l.id) AS lessonCount FROM LessonRecord l WHERE l.student.id IN :ids GROUP BY l.student.id")
    List<StudentLessonCount> countLessonsByStudentIds(@org.springframework.data.repository.query.Param("ids") List<Long> ids);

    @org.springframework.data.jpa.repository.Query(value = "SELECT studentId,id,title,lessonDate AS date,summary FROM ("
        + "SELECT student_id AS studentId,id,course_title AS title,lesson_date AS lessonDate,LEFT(performance,180) AS summary,"
        + "ROW_NUMBER() OVER (PARTITION BY student_id ORDER BY lesson_date DESC,id DESC) AS position_in_student "
        + "FROM lesson_records WHERE student_id IN (:ids)) recent WHERE position_in_student<=3 ORDER BY studentId,lessonDate DESC,id DESC", nativeQuery = true)
    List<StudentLessonPreview> findRecentPreviewsByStudentIds(@org.springframework.data.repository.query.Param("ids") List<Long> ids);

    @org.springframework.data.jpa.repository.Query("SELECT l.student.id AS studentId,l.id AS id,l.courseTitle AS title,l.lessonDate AS date,l.performance AS summary FROM LessonRecord l WHERE l.student.id IN :ids ORDER BY l.lessonDate DESC,l.id DESC")
    List<StudentLessonPreview> findPreviewsByStudentIds(@org.springframework.data.repository.query.Param("ids") List<Long> ids);

    List<LessonRecord> findByStudentTeacherIdAndLessonDateBetween(Long teacherId, LocalDate from, LocalDate to);

    List<LessonRecord> findByStudentIdOrderByLessonDateDescIdDesc(Long studentId);

    List<LessonRecord> findTop3ByStudentIdOrderByLessonDateDescIdDesc(Long studentId);

    List<LessonRecord> findTop3ByStudentIdAndIdNotOrderByLessonDateDescIdDesc(Long studentId, Long excludedId);

    List<LessonRecord> findTop8ByStudentIdOrderByLessonDateDescIdDesc(Long studentId);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    Optional<LessonRecord> findByIdAndStudentId(Long id, Long studentId);
}
