package com.stock.dashboard.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import com.stock.dashboard.exception.BusinessException;

import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

@DisplayName("S3Service: 업로드 장애")
class S3ServiceTest {

    @Test
    @DisplayName("S3 에 올리지 못하면 500 이 아니라 502 와 안내 문구")
    void uploadFailure_is502() {
        S3Client s3 = mock(S3Client.class);
        when(s3.putObject(any(PutObjectRequest.class), any(RequestBody.class))).thenThrow(SdkClientException.create("down"));
        S3Service service = new S3Service();
        ReflectionTestUtils.setField(service, "s3Client", s3);
        ReflectionTestUtils.setField(service, "bucket", "test-bucket");

        assertThatThrownBy(() -> service.uploadPrivate(new MockMultipartFile("f", new byte[] { 1 }), "inquiries", ".png", "image/png"))
                .hasMessage("이미지를 저장하지 못했습니다. 잠시 후 다시 시도해 주십시오.")
                .extracting(e -> ((BusinessException) e).getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY);
    }
}
