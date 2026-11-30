package com.teacherfeedback.api.controller;

import com.teacherfeedback.api.service.FeedbackJobService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import java.util.List;

@RestController
public class TeacherFeedbackJobController {
    private final FeedbackJobService jobs;
    public TeacherFeedbackJobController(FeedbackJobService jobs) { this.jobs = jobs; }

    @GetMapping("/api/feedback-jobs")
    public List<FeedbackJobService.Job> list() { return jobs.listCurrentTeacher(); }
}
