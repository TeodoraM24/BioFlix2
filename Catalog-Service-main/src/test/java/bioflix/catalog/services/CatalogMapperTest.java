package bioflix.catalog.services;

import bioflix.catalog.dto.HallRequest;
import bioflix.catalog.dto.MovieRequest;
import bioflix.catalog.entity.AgeRating;
import bioflix.catalog.entity.Hall;
import bioflix.catalog.entity.Movie;
import bioflix.catalog.entity.MovieStatus;
import bioflix.catalog.entity.SeatType;
import bioflix.catalog.mapper.CatalogMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CatalogMapperTest {

    private final CatalogMapper mapper = new CatalogMapper();

    private static MovieRequest movieRequest() {
        return new MovieRequest("Neon Harbor", "neon-harbor", "Demo", 120, AgeRating.AGE_15,
                List.of("Action", "Thriller"), "en", LocalDate.of(2026, 12, 1),
                "https://example.com/p.jpg", MovieStatus.NOW_SHOWING);
    }

    @Test
    @DisplayName("toEntity(MovieRequest) copies every field and leaves the id empty")
    void toEntity_movie_copiesAllFields() {
        Movie movie = mapper.toEntity(movieRequest());

        assertEquals(null, movie.getId());
        assertEquals("Neon Harbor", movie.getTitle());
        assertEquals("neon-harbor", movie.getSlug());
        assertEquals(120, movie.getDurationMinutes());
        assertEquals(AgeRating.AGE_15, movie.getAgeRating());
        assertEquals(List.of("Action", "Thriller"), movie.getGenres());
        assertEquals(LocalDate.of(2026, 12, 1), movie.getReleaseDate());
        assertEquals(MovieStatus.NOW_SHOWING, movie.getStatus());
    }

    @Test
    @DisplayName("update overwrites the fields of an existing movie but keeps its id")
    void update_movie_overwritesFieldsKeepsId() {
        Movie existing = Movie.builder().id("m1").title("Old").slug("old").durationMinutes(90)
                .ageRating(AgeRating.A).status(MovieStatus.COMING_SOON).build();

        mapper.update(existing, movieRequest());

        assertEquals("m1", existing.getId());
        assertEquals("Neon Harbor", existing.getTitle());
        assertEquals("neon-harbor", existing.getSlug());
        assertEquals(120, existing.getDurationMinutes());
        assertEquals(MovieStatus.NOW_SHOWING, existing.getStatus());
    }

    @Test
    @DisplayName("toEntity(HallRequest) builds the seat layout and computes the capacity")
    void toEntity_hall_computesCapacity() {
        HallRequest request = new HallRequest("Sal 1", "Bioflix Nørreport", "København", List.of(
                new HallRequest.RowDto("A", List.of(
                        new HallRequest.SeatDto(1, SeatType.WHEELCHAIR),
                        new HallRequest.SeatDto(2, SeatType.STANDARD))),
                new HallRequest.RowDto("B", List.of(new HallRequest.SeatDto(1, SeatType.VIP)))));

        Hall hall = mapper.toEntity(request);

        assertEquals(3, hall.getCapacity());
        assertEquals("København", hall.getCinema().getCity());
        assertEquals(2, hall.getRows().size());
        assertEquals(SeatType.WHEELCHAIR, hall.getRows().get(0).getSeats().get(0).getType());
    }
}
