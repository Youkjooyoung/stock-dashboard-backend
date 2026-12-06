package com.stock.dashboard.service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import com.stock.dashboard.dto.ImageDto;
import com.stock.dashboard.dto.StoredImageDto;
import com.stock.dashboard.exception.BusinessException;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 문의·답변·공지 첨부 이미지. 글 하나에 MAX_IMAGES 장까지, 장당 5MB, PNG·JPG·GIF·WEBP(파일 내용으로 확인).
 * S3 에는 비공개로 올리고 DB 에는 키만 둔다. 화면에는 1시간짜리 서명 주소를 준다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AttachmentService {

    public static final int MAX_IMAGES = 3;

    private final S3Service s3Service;

    /**
     * 모두 검사한 뒤 올리고 S3 키를 돌려준다. kept 는 이미 붙어 있다가 남기는 이미지 수다.
     * 호출한 트랜잭션이 롤백되면 올린 파일을 지운다(DB 에 없는 파일이 S3 에 남지 않게).
     */
    public List<String> upload(List<MultipartFile> files, String folder, int kept) {
        List<MultipartFile> list = files == null ? List.of() : files.stream().filter(f -> f != null && !f.isEmpty()).toList();
        if (kept + list.size() > MAX_IMAGES)
            throw new BusinessException("이미지는 " + MAX_IMAGES + "장까지 첨부할 수 있습니다.");
        List<String> keys = new ArrayList<>();
        try {
            List<UserService.ImageType> types = new ArrayList<>();
            for (MultipartFile f : list) types.add(UserService.validateImageFile(f));
            for (int i = 0; i < list.size(); i++)
                keys.add(s3Service.uploadPrivate(list.get(i), folder, types.get(i).ext(), types.get(i).contentType()));
        } catch (IOException e) {
            deleteQuietly(keys);
            throw new UncheckedIOException(e);
        } catch (RuntimeException e) {
            deleteQuietly(keys);
            throw e;
        }
        if (!keys.isEmpty() && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == STATUS_ROLLED_BACK) deleteQuietly(keys);
                }
            });
        }
        return keys;
    }

    /** DB 에서 뺀 이미지 파일을 커밋 뒤에 지운다(롤백되면 그대로 둔다). */
    public void deleteAfterCommit(List<String> keys) {
        if (keys.isEmpty()) return;
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            deleteQuietly(keys);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                deleteQuietly(keys);
            }
        });
    }

    public List<ImageDto> toDtos(List<StoredImageDto> rows) {
        return rows.stream().map(r -> new ImageDto(r.getImageId(), s3Service.presignedUrl(r.getS3Key()))).toList();
    }

    // 파일 삭제는 실패해도 글 저장·파기는 끝난 것이다. 키는 이미 DB 에서 빠져 아무도 연결할 수 없다.
    void deleteQuietly(List<String> keys) {
        for (String key : keys) {
            try {
                s3Service.deleteKey(key);
            } catch (Exception e) {
                log.warn("[첨부] S3 파일 삭제 실패 key={}: {}", key, e.getMessage());
            }
        }
    }
}
