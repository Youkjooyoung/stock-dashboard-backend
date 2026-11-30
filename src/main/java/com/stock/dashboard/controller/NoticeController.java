package com.stock.dashboard.controller;

import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.stock.dashboard.dto.NoticeDto;
import com.stock.dashboard.service.NoticeService;

import lombok.RequiredArgsConstructor;

/** 공지사항 읽기(로그인 사용자). 쓰기는 AdminController 의 /api/admin/notices. */
@RestController
@RequestMapping("/api/notices")
@RequiredArgsConstructor
public class NoticeController {

    private final NoticeService noticeService;

    @GetMapping
    public ResponseEntity<List<NoticeDto>> list() {
        return ResponseEntity.ok(noticeService.list());
    }

    @GetMapping("/{noticeId}")
    public ResponseEntity<NoticeDto> get(@PathVariable long noticeId) {
        return ResponseEntity.ok(noticeService.get(noticeId));
    }
}
