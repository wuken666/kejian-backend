ALTER TABLE feedbacks
    ADD COLUMN needs_update BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN row_version BIGINT NOT NULL DEFAULT 0;

ALTER TABLE feedback_jobs
    ADD COLUMN job_type VARCHAR(16) NOT NULL DEFAULT 'CREATE',
    ADD COLUMN failure_reason VARCHAR(255) NULL,
    ADD INDEX idx_feedback_job_lesson (student_id, lesson_id, status);
