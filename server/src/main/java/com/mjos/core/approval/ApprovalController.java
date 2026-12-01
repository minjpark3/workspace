package com.mjos.core.approval;

import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/approvals")
public class ApprovalController {

    private final ApprovalService approvals;

    public ApprovalController(ApprovalService approvals) {
        this.approvals = approvals;
    }

    @GetMapping
    public List<ApprovalService.Approval> open() {
        return approvals.open();
    }

    @PostMapping("/{id}/{decision}")
    public java.util.Map<String, String> decide(@PathVariable long id, @PathVariable ApprovalService.Decision decision) {
        return java.util.Map.of("message", approvals.decide(id, decision));
    }
}
