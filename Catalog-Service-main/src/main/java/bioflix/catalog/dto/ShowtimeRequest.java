package bioflix.catalog.dto;

import bioflix.catalog.entity.SeatType;
import bioflix.catalog.entity.ShowFormat;
import jakarta.validation.constraints.Future;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.Map;

import static bioflix.catalog.dto.InputRules.*;

public record ShowtimeRequest(
        @NotBlank @Size(max = ID_MAX) String movieId,
        @NotBlank @Size(max = ID_MAX) String hallId,
        @NotNull @Future Instant startsAt,
        @NotNull ShowFormat format,
        @NotBlank @Size(max = SHORT_TEXT_MAX) @Pattern(regexp = SINGLE_LINE, message = SINGLE_LINE_MESSAGE) String language,
        @Size(max = SHORT_TEXT_MAX) @Pattern(regexp = SINGLE_LINE, message = SINGLE_LINE_MESSAGE) String subtitles,
        @NotEmpty Map<SeatType, @NotNull @Positive @Max(PRICE_MAX) Integer> prices
) {}
