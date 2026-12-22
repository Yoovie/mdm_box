package io.mdmbox.records.api;

import java.util.List;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.mdmbox.records.service.StewardTaskService;
import io.mdmbox.records.service.StewardTaskService.TaskView;

@RestController
@RequestMapping("/api/steward/tasks")
public class StewardTaskController {

    public record DecisionRequest(String author, String reason) {}

    private final StewardTaskService tasks;

    public StewardTaskController(StewardTaskService tasks) {
        this.tasks = tasks;
    }

    @GetMapping
    public List<TaskView> list(@RequestParam(required = false) String status,
                               @RequestParam(name = "task_type", required = false) String taskType,
                               @RequestParam(defaultValue = "100") int limit) {
        return tasks.list(status, taskType, limit);
    }

    @PostMapping("/{id}/resolve")
    public TaskView resolve(@PathVariable UUID id, @RequestBody DecisionRequest request) {
        return tasks.resolve(id, request.author(), request.reason());
    }

    @PostMapping("/{id}/reject")
    public TaskView reject(@PathVariable UUID id, @RequestBody DecisionRequest request) {
        return tasks.reject(id, request.author(), request.reason());
    }
}
