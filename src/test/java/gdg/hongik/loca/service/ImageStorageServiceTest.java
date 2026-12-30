package gdg.hongik.loca.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class ImageStorageServiceTest {

    private static final String BASE = "https://test.supabase.co";
    private static final String FILE = "03c3386a-234b-46c8-bbef-06137899347c.jpg";

    private MockRestServiceServer server;
    private ImageStorageService service;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
        server = MockRestServiceServer.bindTo(builder).build();
        service = new ImageStorageService(builder.build());
        ReflectionTestUtils.setField(service, "supabaseUrl", BASE);
        ReflectionTestUtils.setField(service, "bucket", "loca-images");
    }

    @Test
    @DisplayName("본인이 올린 리뷰 이미지는 삭제한다")
    void deletesOwnImage() {
        server.expect(requestTo(BASE + "/storage/v1/object/loca-images/reviews/1/" + FILE))
                .andExpect(method(HttpMethod.DELETE))
                .andRespond(withSuccess());

        service.deleteReviewImage(1, url("reviews/1/" + FILE));

        server.verify();
    }

    // 아래 세 테스트는 삭제 요청이 나가면 실패한다

    @Test
    @DisplayName("다른 사용자의 이미지는 삭제하지 않는다")
    void ignoresOtherUsersImage() {
        service.deleteReviewImage(1, url("reviews/2/" + FILE));
    }

    @Test
    @DisplayName("장소 대표 이미지는 삭제하지 않는다")
    void ignoresPublicPlaceImage() {
        service.deleteReviewImage(1, url("public-places/" + FILE));
    }

    @Test
    @DisplayName("경로를 조작한 주소는 삭제하지 않는다")
    void ignoresPathTraversal() {
        service.deleteReviewImage(1, url("reviews/1/../2/" + FILE));
    }

    private String url(String path) {
        return BASE + "/storage/v1/object/public/loca-images/" + path;
    }
}