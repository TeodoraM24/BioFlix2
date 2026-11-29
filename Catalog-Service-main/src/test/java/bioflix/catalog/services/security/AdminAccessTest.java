package bioflix.catalog.services.security;


import bioflix.catalog.controller.HallController;
import bioflix.catalog.controller.MovieController;
import bioflix.catalog.controller.ShowtimeController;
import bioflix.catalog.service.HallService;
import bioflix.catalog.service.MovieService;
import bioflix.catalog.service.ShowtimeService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Security test: the admin endpoints must refuse callers without a valid user id (401)
 * and callers who are not admins (403); read endpoints stay public.
 * The gateway sets X-User-Id / X-User-Role, so the tests send them by hand.
 */
@WebMvcTest(controllers = {MovieController.class, HallController.class, ShowtimeController.class})
class AdminAccessTest {

    private static final String USER = UUID.fromString("11111111-1111-4111-8111-111111111111").toString();
    private static final String ID = "66f000000000000000000c01";

    @Autowired MockMvc mvc;
    @MockitoBean MovieService movieService;
    @MockitoBean HallService hallService;
    @MockitoBean ShowtimeService showtimeService;

    static Stream<Arguments> adminEndpoints() {
        return Stream.of(
                Arguments.of(HttpMethod.POST, "/api/v1/movies"),
                Arguments.of(HttpMethod.PUT, "/api/v1/movies/" + ID),
                Arguments.of(HttpMethod.DELETE, "/api/v1/movies/" + ID),
                Arguments.of(HttpMethod.POST, "/api/v1/halls"),
                Arguments.of(HttpMethod.POST, "/api/v1/showtimes"),
                Arguments.of(HttpMethod.POST, "/api/v1/showtimes/" + ID + "/cancel"));
    }

    @ParameterizedTest
    @MethodSource("adminEndpoints")
    void noHeaders_is401(HttpMethod method, String path) throws Exception {
        mvc.perform(request(method, path).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(movieService, hallService, showtimeService);
    }

    @ParameterizedTest
    @MethodSource("adminEndpoints")
    void userIdThatIsNotAUuid_is401(HttpMethod method, String path) throws Exception {
        mvc.perform(request(method, path).header("X-User-Id", "42").header("X-User-Role", "ADMIN")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(movieService, hallService, showtimeService);
    }

    @ParameterizedTest
    @MethodSource("adminEndpoints")
    void userWithoutRole_is403(HttpMethod method, String path) throws Exception {
        mvc.perform(request(method, path).header("X-User-Id", USER)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(movieService, hallService, showtimeService);
    }

    @ParameterizedTest
    @MethodSource("adminEndpoints")
    void customer_is403(HttpMethod method, String path) throws Exception {
        mvc.perform(request(method, path).header("X-User-Id", USER).header("X-User-Role", "CUSTOMER")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(movieService, hallService, showtimeService);
    }

    @ParameterizedTest
    @MethodSource("adminEndpoints")
    void admin_passesTheGuard(HttpMethod method, String path) throws Exception {
        int status = mvc.perform(request(method, path).header("X-User-Id", USER).header("X-User-Role", "ADMIN")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andReturn().getResponse().getStatus();

        // The empty body may still be rejected as 400 by validation; what matters is that the guard let it through.
        assertThat(status).isNotIn(401, 403);
    }

    @Test
    void roleIsNotCaseSensitive() throws Exception {
        int status = mvc.perform(request(HttpMethod.DELETE, "/api/v1/movies/" + ID)
                        .header("X-User-Id", USER).header("X-User-Role", "admin"))
                .andReturn().getResponse().getStatus();

        assertThat(status).isNotIn(401, 403);
    }

    @Test
    void readEndpointsArePublic() throws Exception {
        mvc.perform(get("/api/v1/movies")).andExpect(status().isOk());
        mvc.perform(get("/api/v1/halls")).andExpect(status().isOk());
        mvc.perform(get("/api/v1/movies/" + ID + "/showtimes")).andExpect(status().isOk());
    }
}