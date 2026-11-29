package bioflix.catalog.services.api;

import bioflix.catalog.controller.MovieController;
import bioflix.catalog.service.MovieService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(MovieController.class)
class ApiVersionTest {

    @Autowired
    MockMvc mvc;

    @MockitoBean
    MovieService movieService;   // returns an empty list by default

    @Test
    void versionedPathWorks() throws Exception {
        mvc.perform(get("/api/v1/movies"))
                .andExpect(status().isOk())
                .andExpect(content().json("[]"));
    }

    @Test
    void unversionedPathIsGone() throws Exception {
        mvc.perform(get("/movies"))
                .andExpect(status().isNotFound());
    }
}
