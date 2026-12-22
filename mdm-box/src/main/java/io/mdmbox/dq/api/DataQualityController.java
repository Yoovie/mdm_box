package io.mdmbox.dq.api;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.mdmbox.dq.service.DataQualityService;
import io.mdmbox.dq.service.DataQualityService.FindingPage;
import io.mdmbox.dq.service.DataQualityService.RuleRequest;
import io.mdmbox.dq.service.DataQualityService.RuleView;
import io.mdmbox.dq.service.DataQualityService.RunRequest;
import io.mdmbox.dq.service.DataQualityService.RunSummary;

@RestController
@RequestMapping("/api/checks")
public class DataQualityController {

    private final DataQualityService checks;

    public DataQualityController(DataQualityService checks) {
        this.checks = checks;
    }

    @GetMapping("/rules")
    public List<RuleView> rules(@RequestParam(name = "entity_code", required = false) String entityCode,
                                @RequestParam(required = false) String status) {
        return checks.listRules(entityCode, status);
    }

    @PostMapping("/rules")
    public ResponseEntity<RuleView> createRule(@RequestBody RuleRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(checks.createRule(request));
    }

    @PutMapping("/rules/{code}")
    public RuleView updateRule(@PathVariable String code, @RequestBody RuleRequest request) {
        return checks.updateRule(code, request);
    }

    @DeleteMapping("/rules/{code}")
    public ResponseEntity<Void> archiveRule(@PathVariable String code) {
        checks.archiveRule(code);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/runs")
    public ResponseEntity<RunSummary> run(@RequestBody(required = false) RunRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(checks.run(request));
    }

    @GetMapping("/runs")
    public List<RunSummary> runs(@RequestParam(name = "entity_code", required = false) String entityCode,
                                 @RequestParam(defaultValue = "20") int limit) {
        return checks.history(entityCode, limit);
    }

    @GetMapping("/runs/{id}")
    public RunSummary run(@PathVariable UUID id) {
        return checks.getRun(id);
    }

    @GetMapping("/runs/{id}/findings")
    public FindingPage findings(@PathVariable UUID id,
                                @RequestParam(defaultValue = "100") int limit,
                                @RequestParam(required = false) Long cursor) {
        return checks.findings(id, limit, cursor);
    }
}
