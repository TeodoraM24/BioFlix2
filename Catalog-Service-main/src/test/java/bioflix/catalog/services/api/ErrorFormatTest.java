package bioflix.catalog.services.api;

import bioflix.catalog.controller.HallController;
import bioflix.catalog.controller.MovieController;
import bioflix.catalog.exception.NotFoundException;
import bioflix.catalog.service.HallService;
import bioflix.catalog.service.MovieService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Every error – from catalog's own code and from Spring MVC itself – uses the same problem-detail format
 * (application/problem+json with status, title and detail), which the frontend reads.
 */
@WebMvcTest(controllers = {MovieController.class, HallController.class})
class ErrorFormatTest {

    private static final String ADMIN = "11111111-1111-4111-8111-111111111111";

    @Autowired MockMvc mvc;
    @MockitoBean MovieService movieService;
    @MockitoBean HallService hallService;

    private static void isProblem(ResultActions result, int status) throws Exception {
        result.andExpect(status().is(status))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(status))
                .andExpect(jsonPath("$.title").exists());
    }

    @Test
    @DisplayName("404 from catalog's own code is a problem detail")
    void notFound_isProblem() throws Exception {
        when(movieService.get("m1")).thenThrow(new NotFoundException("Movie", "m1"));

        ResultActions result = mvc.perform(get("/api/v1/movies/m1"));

        isProblem(result, 404);
        result.andExpect(jsonPath("$.detail").value("Movie not found: m1"));
    }

    @Test
    @DisplayName("Broken JSON in the body is a 400 problem detail, not Spring Boot's default error JSON")
    void unreadableJson_isProblem() throws Exception {
        isProblem(mvc.perform(post("/api/v1/movies")
                .header("X-User-Id", ADMIN).header("X-User-Role", "ADMIN")
                .contentType(MediaType.APPLICATION_JSON).content("{not json")), 400);
    }

    @Test
    @DisplayName("A wrong parameter value (?status=FOO) is a 400 problem detail")
    void wrongParameterType_isProblem() throws Exception {
        isProblem(mvc.perform(get("/api/v1/movies").param("status", "FOO")), 400);
    }

    @Test
    @DisplayName("A validation error is a 400 problem detail that names the invalid fields")
    void validationError_listsFields() throws Exception {
        // a readable body with one invalid field (a blank title). NB: "{}" would not get this far – Jackson refuses
        // the missing primitive durationMinutes while reading, which is the "broken JSON" case above.
        ResultActions result = mvc.perform(post("/api/v1/movies")
                .header("X-User-Id", ADMIN).header("X-User-Role", "ADMIN")
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"title":"","slug":"neon-harbor","durationMinutes":120,"ageRating":"AGE_11",
                         "status":"NOW_SHOWING"}
                        """));

        isProblem(result, 400);
        result.andExpect(jsonPath("$.detail").value(containsString("title")));
    }

    @Test
    @DisplayName("A wrong HTTP method is a 405 problem detail")
    void wrongMethod_isProblem() throws Exception {
        isProblem(mvc.perform(delete("/api/v1/halls")), 405);
    }
}
