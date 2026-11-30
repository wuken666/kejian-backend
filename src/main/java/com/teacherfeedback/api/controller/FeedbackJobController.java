package com.teacherfeedback.api.controller;

import com.teacherfeedback.api.service.FeedbackJobService;
import com.teacherfeedback.api.dto.TeacherFeedbackDtos.CreateLessonRequest;
import com.teacherfeedback.api.dto.TeacherFeedbackDtos.GenerateLessonFeedbackRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/students/{studentId}/feedback-jobs")
public class FeedbackJobController {
    private final FeedbackJobService jobs;
    public FeedbackJobController(FeedbackJobService jobs) { this.jobs = jobs; }
    @PostMapping
    @ResponseStatus(org.springframework.http.HttpStatus.ACCEPTED)
    public FeedbackJobService.Job submit(@PathVariable Long studentId, @Valid @RequestBody CreateLessonRequest request) {
        return jobs.submit(studentId, request);
    }
    @GetMapping
    public List<FeedbackJobService.Job> list(@PathVariable Long studentId) { return jobs.list(studentId); }
    @PostMapping("/lesson/{lessonId}")
    @ResponseStatus(org.springframework.http.HttpStatus.ACCEPTED)
    public FeedbackJobService.Job generate(@PathVariable Long studentId, @PathVariable Long lessonId,
                                          @Valid @RequestBody GenerateLessonFeedbackRequest request) {
        return jobs.submitGeneration(studentId, lessonId, request);
    }
    @GetMapping("/{jobId}/request")
    public CreateLessonRequest request(@PathVariable Long studentId, @PathVariable String jobId) {
        return jobs.getFailedRequest(studentId, jobId);
    }
    @PatchMapping("/{jobId}/request")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    public void repair(@PathVariable Long studentId, @PathVariable String jobId, @Valid @RequestBody CreateLessonRequest request) {
        jobs.repair(studentId, jobId, request);
    }
    @PostMapping("/{jobId}/retry")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    public void retry(@PathVariable Long studentId, @PathVariable String jobId) { jobs.retry(studentId, jobId); }
}
