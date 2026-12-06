package com.stock.dashboard.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import com.stock.dashboard.dto.ImageDto;
import com.stock.dashboard.dto.StoredImageDto;

class AttachmentServiceTest {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0};

    private static MockMultipartFile png(String name) {
        return new MockMultipartFile("images", name, "image/png", PNG);
    }

    @Test
    @DisplayName("남길 이미지와 새 이미지를 합쳐 3장을 넘으면 하나도 올리지 않고 거부")
    void rejectsOverLimit() throws Exception {
        S3Service s3 = mock(S3Service.class);
        AttachmentService service = new AttachmentService(s3);
        assertThatThrownBy(() -> service.upload(List.of(png("a.png"), png("b.png")), "inquiries", 2))
                .hasMessageContaining("3장까지");
        verify(s3, never()).uploadPrivate(any(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("이미지가 아닌 파일(SVG)이 하나라도 섞이면 아무것도 올리지 않는다")
    void rejectsNonImageBeforeUpload() throws Exception {
        S3Service s3 = mock(S3Service.class);
        AttachmentService service = new AttachmentService(s3);
        MockMultipartFile svg = new MockMultipartFile("images", "x.png", "image/png", "<svg onload=alert(1)>".getBytes());
        assertThatThrownBy(() -> service.upload(List.of(png("a.png"), svg), "inquiries", 0))
                .hasMessageContaining("이미지만");
        verify(s3, never()).uploadPrivate(any(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("두 번째 파일 업로드가 실패하면 먼저 올린 파일을 지운다")
    void cleansUpPartialUpload() throws Exception {
        S3Service s3 = mock(S3Service.class);
        when(s3.uploadPrivate(any(), anyString(), anyString(), anyString()))
                .thenReturn("inquiries/first.png")
                .thenThrow(new RuntimeException("s3 down"));
        AttachmentService service = new AttachmentService(s3);
        assertThatThrownBy(() -> service.upload(List.of(png("a.png"), png("b.png")), "inquiries", 0)).hasMessage("s3 down");
        verify(s3).deleteKey("inquiries/first.png");
    }

    @Test
    @DisplayName("빈 파일은 건너뛰고, 응답에는 키 대신 서명 주소를 준다")
    void uploadsAndPresigns() throws Exception {
        S3Service s3 = mock(S3Service.class);
        when(s3.uploadPrivate(any(), anyString(), anyString(), anyString())).thenReturn("notices/k.png");
        when(s3.presignedUrl("notices/k.png")).thenReturn("https://signed");
        AttachmentService service = new AttachmentService(s3);

        assertThat(service.upload(List.of(png("a.png"), new MockMultipartFile("images", new byte[0])), "notices", 0))
                .containsExactly("notices/k.png");
        StoredImageDto row = new StoredImageDto();
        row.setImageId(9);
        row.setS3Key("notices/k.png");
        assertThat(service.toDtos(List.of(row))).containsExactly(new ImageDto(9, "https://signed"));
    }
}
