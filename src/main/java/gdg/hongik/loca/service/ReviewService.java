package gdg.hongik.loca.service;

import gdg.hongik.loca.dto.common.SliceResponse;
import gdg.hongik.loca.dto.review.PlaceReviewResponse;
import gdg.hongik.loca.dto.review.ReviewCreateRequest;
import gdg.hongik.loca.dto.review.ReviewResponse;
import gdg.hongik.loca.dto.review.ReviewUpdateRequest;
import gdg.hongik.loca.entity.PublicPlace;
import gdg.hongik.loca.entity.Tag;
import gdg.hongik.loca.entity.VisitRecord;
import gdg.hongik.loca.entity.VisitTag;
import gdg.hongik.loca.exception.PlaceNotFoundException;
import gdg.hongik.loca.exception.TagNotFoundException;
import gdg.hongik.loca.exception.VisitRecordNotFoundException;
import gdg.hongik.loca.repository.CustomPlaceRepository;
import gdg.hongik.loca.repository.PublicPlaceRepository;
import gdg.hongik.loca.repository.TagRepository;
import gdg.hongik.loca.repository.VisitRecordRepository;
import gdg.hongik.loca.repository.VisitTagRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

// 방문 후기(리뷰) 도메인 서비스 계층
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ReviewService {

    private final VisitRecordRepository visitRecordRepository;
    private final VisitTagRepository visitTagRepository;
    private final TagRepository tagRepository;
    private final PublicPlaceRepository publicPlaceRepository;
    private final CustomPlaceRepository customPlaceRepository;
    private final UserPreferenceUpdater userPreferenceUpdater;
    private final PlacePreferenceUpdater placePreferenceUpdater;
    private final ImageStorageService imageStorageService;

    // 장소 타입 표기
    private static final String PLACE_TYPE_PUBLIC = "PUBLIC";
    private static final String PLACE_TYPE_CUSTOM = "CUSTOM";

    // 장소별 리뷰 페이지 크기
    private static final int PLACE_REVIEW_PAGE_SIZE = 20;

    // 장소별 리뷰 정렬
    // - visitedAt 단독은 동점이 남음. 페이지 경계에서 중복/누락이 생기므로 visitId 로 확정 정렬
    private static final Sort PLACE_REVIEW_SORT = Sort.by(Sort.Direction.DESC, "visitedAt")
            .and(Sort.by(Sort.Direction.DESC, "visitId"));



    // 방문 후기 생성
    // - 순서 : 장소 검증 -> 리뷰 저장 -> 리뷰 태그 저장 -> 선호도 갱신
    // - visitedAt 미수신 시 기록 시각으로 대체
    @Transactional
    public ReviewResponse create(Integer userId, ReviewCreateRequest request) {
        // 장소 검증
        // - public : 활성 행이면 누구나 허용
        // - custom : 소유한 활성 행만 허용. 담기(place_list_items)와 달리 is_shareable 타인 장소는 불허
        //   (리뷰는 visit_tags 를 만들어 user_preferences 로 집계되므로 검증되지 않은 타인 좌표에 붙으면 안 됨)
        // - 둘 다 아니면 PlaceNotFoundException 발생
        boolean isPublicPlace = publicPlaceRepository.existsByPlaceIdAndDeletedAtIsNull(request.placeId());
        if (!isPublicPlace
                && !customPlaceRepository.existsByPlaceIdAndUserIdAndDeletedAtIsNull(request.placeId(), userId)) {
            throw new PlaceNotFoundException(request.placeId());
        }

        VisitRecord record = VisitRecord.builder()
                .userId(userId)
                .placeId(request.placeId())
                .title(request.title())
                .content(request.content())
                .companion(request.companion())
                .keywords(toSet(request.keywords()))
                .imageUrls(toList(request.imageUrls()))
                .visitedAt(request.visitedAt() == null ? OffsetDateTime.now() : request.visitedAt())
                .build();
        VisitRecord saved = visitRecordRepository.save(record);

        List<Integer> tagIds = saveTags(saved.getVisitId(), request.tagIds());
        refreshPreferences(userId, saved.getPlaceId());

        return ReviewResponse.from(saved, tagIds, isPublicPlace ? PLACE_TYPE_PUBLIC : PLACE_TYPE_CUSTOM);
    }

    // 내 방문 후기 목록
    // - visitedAt 내림차순
    public List<ReviewResponse> list(Integer userId) {
        List<VisitRecord> records = visitRecordRepository.findByUserIdOrderByVisitedAtDesc(userId);
        if (records.isEmpty()) {
            return List.of();
        }

        Map<Long, List<Integer>> tagIdsByVisitId = findTagIdsByVisitId(records);

        // 장소 타입 일괄 판정
        List<Integer> placeIds = records.stream()
                .map(VisitRecord::getPlaceId)
                .distinct()
                .toList();
        Set<Integer> publicPlaceIds = publicPlaceRepository.findAllById(placeIds).stream()
                .map(PublicPlace::getPlaceId)
                .collect(Collectors.toSet());

        return records.stream()
                .map(r -> ReviewResponse.from(
                        r,
                        tagIdsByVisitId.getOrDefault(r.getVisitId(), List.of()),
                        publicPlaceIds.contains(r.getPlaceId()) ? PLACE_TYPE_PUBLIC : PLACE_TYPE_CUSTOM))
                .toList();
    }

    // 장소별 리뷰 목록
    // - 불충족은 전부 PlaceNotFoundException. 미존재/삭제됨/타인 custom 을 구분하지 않음 (403 은 존재를 흘림)
    public SliceResponse<PlaceReviewResponse> listByPlace(Integer userId, Integer placeId, int page) {
        boolean visible = publicPlaceRepository.existsByPlaceIdAndDeletedAtIsNull(placeId)
                || (userId != null
                && customPlaceRepository.existsByPlaceIdAndUserIdAndDeletedAtIsNull(placeId, userId));
        if (!visible) {
            throw new PlaceNotFoundException(placeId);
        }

        // 음수 page는 500 에러 발생으로 인해 0으로 전환
        PageRequest pageRequest = PageRequest.of(
                Math.max(page, 0), PLACE_REVIEW_PAGE_SIZE, PLACE_REVIEW_SORT);

        Slice<VisitRecord> slice = visitRecordRepository.findByPlaceId(placeId, pageRequest);
        Map<Long, List<Integer>> tagIdsByVisitId = findTagIdsByVisitId(slice.getContent());

        return SliceResponse.from(slice.map(record -> PlaceReviewResponse.from(
                record,
                tagIdsByVisitId.getOrDefault(record.getVisitId(), List.of()))));
    }

    // 내 방문 후기 상세
    // - 키워드/태그/이미지 포함
    public ReviewResponse detail(Integer userId, Long visitId) {
        VisitRecord record = findOwned(visitId, userId);
        return ReviewResponse.from(record, findTagIds(visitId), placeTypeOf(record.getPlaceId()));
    }

    // 내 방문 후기 수정
    // - 모든 필드는 null이면 기존 값 유지
    // - 컬렉션은 null이면 유지, []이면 전체 삭제
    // - 컬렉션은 참조를 바꾸지 않고 내용만 교체
    @Transactional
    public ReviewResponse update(Integer userId, Long visitId, ReviewUpdateRequest request) {
        VisitRecord record = findOwned(visitId, userId);

        // 필드별 업데이트
        if (request.title() != null) {
            record.setTitle(request.title());
        }
        if (request.content() != null) {
            record.setContent(request.content());
        }
        if (request.companion() != null) {
            record.setCompanion(request.companion());
        }
        if (request.visitedAt() != null) {
            record.setVisitedAt(request.visitedAt());
        }
        if (request.keywords() != null) {
            record.getKeywords().clear();
            record.getKeywords().addAll(request.keywords());
        }
        if (request.imageUrls() != null) {
            List<String> removedImageUrls = record.getImageUrls().stream()
                    .filter(url -> !request.imageUrls().contains(url))
                    .toList();

            record.getImageUrls().clear();
            record.getImageUrls().addAll(request.imageUrls());

            removedImageUrls.forEach(url -> imageStorageService.deleteReviewImage(userId, url));
        }

        // 태그가 그대로면 선호도 값이 변할 수 없으므로 재집계를 건너뜀
        List<Integer> tagIds;
        if (request.tagIds() == null) {
            tagIds = findTagIds(visitId);
        } else {
            visitTagRepository.deleteByVisitId(visitId);
            tagIds = saveTags(visitId, request.tagIds());
            refreshPreferences(userId, record.getPlaceId());
        }

        return ReviewResponse.from(record, tagIds, placeTypeOf(record.getPlaceId()));
    }

    // 내 방문 후기 삭제
    @Transactional
    public void delete(Integer userId, Long visitId) {
        VisitRecord record = findOwned(visitId, userId);
        Integer placeId = record.getPlaceId();
        List<String> imageUrls = List.copyOf(record.getImageUrls());

        visitTagRepository.deleteByVisitId(visitId);
        visitRecordRepository.delete(record);
        refreshPreferences(userId, placeId);

        imageUrls.forEach(url -> imageStorageService.deleteReviewImage(userId, url));
    }

    // 리뷰 소유 단건 조회
    // - visitId가 존재하지 않거나 소유자가 불일치할 시 VisitRecordNotFoundException 발생
    private VisitRecord findOwned(Long visitId, Integer userId) {
        return visitRecordRepository
                .findByVisitIdAndUserId(visitId, userId)
                .orElseThrow(() -> new VisitRecordNotFoundException(visitId));
    }

    // 선택 태그 저장
    // - 같은 리뷰 안의 중복 tagId는 하나로 합침
    // - tagId가 존재하지 않을 시 TagNotFoundException 발생
    private List<Integer> saveTags(Long visitId, List<Integer> tagIds) {
        if (tagIds == null || tagIds.isEmpty()) {
            return List.of();
        }

        List<Integer> distinctIds = tagIds.stream().distinct().toList();

        // tagId 검증
        Set<Integer> found = tagRepository.findAllById(distinctIds).stream()
                .map(Tag::getTagId)
                .collect(Collectors.toSet());
        List<Integer> missing = distinctIds.stream()
                .filter(id -> !found.contains(id))
                .toList();
        if (!missing.isEmpty()) {
            throw new TagNotFoundException(missing);
        }

        List<VisitTag> rows = distinctIds.stream()
                .map(tagId -> VisitTag.builder()
                        .visitId(visitId)
                        .tagId(tagId)
                        .build())
                .toList();
        visitTagRepository.saveAll(rows);
        return distinctIds;
    }

    // 장소 타입 판정
    // - public_places 에 행이 있으면 PUBLIC, 없으면 CUSTOM
    private String placeTypeOf(Integer placeId) {
        return publicPlaceRepository.existsById(placeId) ? PLACE_TYPE_PUBLIC : PLACE_TYPE_CUSTOM;
    }

    // 방문 기록 목록의 태그 ID 일괄 조회
    // - 기록마다 조회하면 N+1 이므로 visitId 를 모아 한 번에 가져옴
    // - 빈 목록이면 in () 쿼리를 만들지 않도록 즉시 반환
    private Map<Long, List<Integer>> findTagIdsByVisitId(List<VisitRecord> records) {
        if (records.isEmpty()) {
            return Map.of();
        }

        List<Long> visitIds = records.stream()
                .map(VisitRecord::getVisitId)
                .toList();

        return visitTagRepository.findByVisitIdIn(visitIds).stream()
                .collect(Collectors.groupingBy(
                        VisitTag::getVisitId,
                        Collectors.mapping(VisitTag::getTagId, Collectors.toList())));
    }

    // 방문 기록의 태그 ID 목록 조회
    private List<Integer> findTagIds(Long visitId) {
        return visitTagRepository.findByVisitId(visitId).stream()
                .map(VisitTag::getTagId)
                .toList();
    }

    // 선호도 갱신 (생성/수정/삭제 공통 지점)
    // - user_preferences: 즉시 재집계 (flush는 updater 내부에서 수행)
    // - place_preferences: dirty 표시만. 실제 재집계는 추천 조회 시
    private void refreshPreferences(
            Integer userId,
            Integer placeId
    ) {
        userPreferenceUpdater.refresh(userId);
        placePreferenceUpdater.markDirty(placeId);
    }

    // List -> Set 변환 (null 시 빈 집합)
    private Set<String> toSet(List<String> values) {
        return values == null ? new LinkedHashSet<>() : new LinkedHashSet<>(values);
    }

    // List 방어적 복사 (null 시 빈 리스트, 순서 유지)
    private List<String> toList(List<String> values) {
        return values == null ? new ArrayList<>() : new ArrayList<>(values);
    }
}
