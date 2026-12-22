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

import io.mdmbox.records.service.StewardService;
import io.mdmbox.records.store.PendingRequestRepository.PendingRequestRow;

@RestController
@RequestMapping("/api/steward/pending-requests")
public class StewardController {

    public record DecisionRequest(String author, String reason) {}
    public record ReplaceKeyRequest(String author, String reason, Object new_value) {}

    private final StewardService steward;

    public StewardController(StewardService steward) {
        this.steward = steward;
    }

    @GetMapping
    public List<PendingRequestRow> list(@RequestParam(required = false) String status,
                                        @RequestParam(defaultValue = "100") int limit) {
        return steward.list(status == null || status.isBlank() ? "pending" : status, limit);
    }

    @PostMapping("/{id}/reactivate")
    public PendingRequestRow reactivate(@PathVariable UUID id, @RequestBody DecisionRequest request) {
        return steward.reactivate(id, request.author(), request.reason());
    }

    @PostMapping("/{id}/replace-key")
    public PendingRequestRow replaceKey(@PathVariable UUID id, @RequestBody ReplaceKeyRequest request) {
        return steward.replaceKey(id, request.author(), request.reason(), request.new_value());
    }

    @PostMapping("/{id}/reject")
    public PendingRequestRow reject(@PathVariable UUID id, @RequestBody DecisionRequest request) {
        return steward.reject(id, request.author(), request.reason());
    }
}
