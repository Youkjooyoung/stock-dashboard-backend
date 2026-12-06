package com.stock.dashboard.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.UUID;

/** 프로필 이미지(공개 주소)와 문의·공지 첨부 이미지(비공개, 서명 주소)를 AWS S3 에 올리고 지운다. */
@Service
public class S3Service {

    @Value("${cloud.aws.credentials.access-key}")
    private String accessKey;

    @Value("${cloud.aws.credentials.secret-key}")
    private String secretKey;

    @Value("${cloud.aws.s3.bucket}")
    private String bucket;

    @Value("${cloud.aws.region}")
    private String region;

    // 첨부 이미지 서명 주소의 유효 시간. 목록을 열 때마다 새로 만든다.
    static final Duration PRESIGN_TTL = Duration.ofHours(1);

    private S3Client s3Client;
    private S3Presigner presigner;

    @PostConstruct
    public void init() {
        s3Client = S3Client.builder()
                .region(Region.of(region))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(accessKey, secretKey)))
                .build();
        presigner = S3Presigner.builder()
                .region(Region.of(region))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(accessKey, secretKey)))
                .build();
    }

    /** 첨부 이미지를 올리고 S3 키를 돌려준다. 주소는 공개하지 않고 presignedUrl 로만 보여 준다. */
    public String uploadPrivate(MultipartFile file, String folder, String ext, String contentType) throws IOException {
        String key = folder + "/" + UUID.randomUUID() + ext;
        try (InputStream in = file.getInputStream()) {
            s3Client.putObject(PutObjectRequest.builder().bucket(bucket).key(key).contentType(contentType).build(),
                    RequestBody.fromInputStream(in, file.getSize()));
        }
        return key;
    }

    /** 서버에서 서명만 계산한다(S3 호출 없음). */
    public String presignedUrl(String key) {
        return presigner.presignGetObject(GetObjectPresignRequest.builder()
                .signatureDuration(PRESIGN_TTL)
                .getObjectRequest(b -> b.bucket(bucket).key(key))
                .build()).url().toString();
    }

    public void deleteKey(String key) {
        s3Client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
    }

    /**
     * 파일을 올리고 주소를 돌려준다. 확장자와 Content-Type 은 호출한 쪽이 파일 내용으로 확인한 값을 쓴다
     * (클라이언트가 보낸 파일명·Content-Type 을 그대로 쓰면 SVG·HTML 이 이미지인 척 올라갈 수 있다).
     */
    public String upload(MultipartFile file, String folder, String ext, String contentType) throws IOException {
        String key = folder + "/" + UUID.randomUUID() + ext;

        try (InputStream in = file.getInputStream()) {
            s3Client.putObject(
                    PutObjectRequest.builder()
                            .bucket(bucket)
                            .key(key)
                            .contentType(contentType)
                            .build(),
                    RequestBody.fromInputStream(in, file.getSize())
            );
        }

        return "https://" + bucket + ".s3." + region + ".amazonaws.com/" + key;
    }

    /** 우리 S3 주소가 아니면(소셜 프로필 사진 등) 아무것도 하지 않는다. */
    public void delete(String imageUrl) {
        if (imageUrl == null || !imageUrl.contains("amazonaws.com")) return;
        String key = imageUrl.substring(imageUrl.indexOf(".amazonaws.com/") + 15);
        s3Client.deleteObject(DeleteObjectRequest.builder()
                .bucket(bucket)
                .key(key)
                .build());
    }
}
