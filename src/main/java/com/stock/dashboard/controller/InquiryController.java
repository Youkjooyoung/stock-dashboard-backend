package com.stock.dashboard.controller;

import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.stock.dashboard.dto.InquiryDto;
import com.stock.dashboard.service.InquiryService;

import lombok.RequiredArgsConstructor;

/** 1:1 문의(본인 것만). 답변은 AdminContentController 의 /api/admin/inquiries. */
@RestController
@RequestMapping("/api/inquiries")
@RequiredArgsConstructor
public class InquiryController {

    private final InquiryService inquiryService;

    @PostMapping
    public ResponseEntity<InquiryDto> create(@AuthenticationPrincipal String email, @RequestBody Map<String, String> body) {
        return ResponseEntity.ok(inquiryService.create(email, body.get("title"), body.get("content")));
    }

    @GetMapping
    public ResponseEntity<List<InquiryDto>> mine(@AuthenticationPrincipal String email) {
        return ResponseEntity.ok(inquiryService.mine(email));
    }
}
