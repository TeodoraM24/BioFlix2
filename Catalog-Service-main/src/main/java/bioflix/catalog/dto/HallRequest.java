package bioflix.catalog.dto;

import bioflix.catalog.entity.SeatType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

import static bioflix.catalog.dto.InputRules.*;

/** Row labels and seat numbers are checked in CatalogValidation (422), the sizes here (400). */
public record HallRequest(
        @NotBlank @Size(max = NAME_MAX) @Pattern(regexp = SINGLE_LINE, message = SINGLE_LINE_MESSAGE) String name,
        @NotBlank @Size(max = NAME_MAX) @Pattern(regexp = SINGLE_LINE, message = SINGLE_LINE_MESSAGE) String cinemaName,
        @NotBlank @Size(max = NAME_MAX) @Pattern(regexp = SINGLE_LINE, message = SINGLE_LINE_MESSAGE) String city,
        @NotEmpty @Size(max = ROWS_MAX) List<@NotNull @Valid RowDto> rows
) {
    public record RowDto(@NotBlank String label,
                         @NotEmpty @Size(max = SEATS_PER_ROW_MAX) List<@NotNull @Valid SeatDto> seats) {}

    public record SeatDto(int number, @NotNull SeatType type) {}
}
