package bioflix.catalog.dto;

import bioflix.catalog.entity.AgeRating;
import bioflix.catalog.entity.MovieStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.List;

import static bioflix.catalog.dto.InputRules.*;

public record MovieRequest(
        @NotBlank @Size(max = TITLE_MAX) @Pattern(regexp = SINGLE_LINE, message = SINGLE_LINE_MESSAGE) String title,
        @NotBlank String slug,   // format and length are checked in CatalogValidation (422)
        @Size(max = DESCRIPTION_MAX) String description,
        @Positive int durationMinutes,
        @NotNull AgeRating ageRating,
        @Size(max = GENRES_MAX)
        List<@NotBlank @Size(max = GENRE_MAX) @Pattern(regexp = SINGLE_LINE, message = SINGLE_LINE_MESSAGE) String> genres,
        @Size(max = SHORT_TEXT_MAX) @Pattern(regexp = SINGLE_LINE, message = SINGLE_LINE_MESSAGE) String originalLanguage,
        LocalDate releaseDate,
        @Size(max = URL_MAX) @Pattern(regexp = HTTPS_URL, message = "must be an https:// URL") String posterUrl,
        @NotNull MovieStatus status
) {}
