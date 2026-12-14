package com.popeye.backend.popup.dto;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

public record PopupPageResponse(
        @Schema(description = "현재 페이지의 팝업 목록") List<PopupSummaryResponse> content,
        @Schema(description = "요청한 페이지 번호", example = "0") int page,
        @Schema(description = "요청한 페이지 크기", example = "20") int size,
        @Schema(description = "조회 대상의 전체 페이지 수. 조회 대상이 없으면 0", example = "23") long totalPages) {}
