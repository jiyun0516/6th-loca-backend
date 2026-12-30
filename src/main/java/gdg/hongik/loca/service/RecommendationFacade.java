package gdg.hongik.loca.service;

import gdg.hongik.loca.dto.common.SliceResponse;
import gdg.hongik.loca.dto.recommendation.ForYouRecommendationResponse;
import gdg.hongik.loca.dto.recommendation.RecommendationResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

// 재집계를 끝낸 뒤 추천을 조회
// - @Transactional을 붙이지 말 것: 붙이면 요청 하나가 커넥션 2개를 점유해 풀이 고갈됨
@Service
@RequiredArgsConstructor
public class RecommendationFacade {

    private final PlacePreferenceUpdater placePreferenceUpdater;
    private final RecommendationService recommendationService;

    public SliceResponse<RecommendationResponse> explore(Integer userId, List<Integer> tagIds, int page) {
        // 스크롤 중 순위가 바뀌지 않도록 첫 페이지에서만 재집계
        if (page <= 0) {
            placePreferenceUpdater.refreshDirty();
        }
        return recommendationService.explore(userId, tagIds, page);
    }

    public List<ForYouRecommendationResponse> forYou(Integer userId) {
        placePreferenceUpdater.refreshDirty();
        return recommendationService.forYou(userId);
    }
}