package bioflix.catalog.entity;


import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

@Document(collection = "movies")
@CompoundIndex(name = "status_release", def = "{'status': 1, 'releaseDate': -1}")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Movie {

    @Id
    private String id;

    @Field("title")
    private String title;

    @Indexed(unique = true)
    @Field("slug")
    private String slug;

    @Field("description")
    private String description;

    @Field("durationMinutes")
    private int durationMinutes;

    @Field("ageRating")
    private AgeRating ageRating;

    @Field("genres")
    private List<String> genres;

    @Field("originalLanguage")
    private String originalLanguage;

    @Field("releaseDate")
    private LocalDate releaseDate;

    @Field("posterUrl")
    private String posterUrl;

    @Field("status")
    private MovieStatus status;

    /**
     * Tombstone: set when the movie is deleted. The document is kept, so showtimes and bookings that point to
     * it stay valid, but the movie is hidden from all public reads and cannot get new showtimes.
     * null = not deleted.
     */
    @Field("deletedAt")
    private Instant deletedAt;

    public boolean isDeleted() {
        return deletedAt != null;
    }
}