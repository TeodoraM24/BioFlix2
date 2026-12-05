package bioflix.catalog.services;

import bioflix.catalog.dto.HallRequest;
import bioflix.catalog.dto.HallResponse;
import bioflix.catalog.entity.Hall;
import bioflix.catalog.entity.SeatType;
import bioflix.catalog.exception.BusinessRuleException;
import bioflix.catalog.exception.ConflictException;
import bioflix.catalog.exception.NotFoundException;
import bioflix.catalog.mapper.CatalogMapper;
import bioflix.catalog.repository.HallRepository;
import bioflix.catalog.service.CatalogValidation;
import bioflix.catalog.service.HallService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Unit tests of HallServifce: the repository is mocked, mapper and validation are the real ones. */
@ExtendWith(MockitoExtension.class)
class HallServiceTest {

    @Mock HallRepository halls;

    private HallService service;

    @BeforeEach
    void setUp() {
        service = new HallService(halls, new CatalogMapper(), new CatalogValidation());
    }

    private static Hall hall(String id) {
        return Hall.builder().id(id).name("Sal 1").capacity(1)
                .cinema(new Hall.CinemaInfo("Bioflix Nørreport", "København"))
                .rows(List.of(new Hall.SeatRow("A", List.of(new Hall.Seat(1, SeatType.STANDARD)))))
                .build();
    }

    private static HallRequest.SeatDto seat(int number) {
        return new HallRequest.SeatDto(number, SeatType.STANDARD);
    }

    @Test
    @DisplayName("list without a city returns all halls")
    void list_noCity_returnsAll() {
        when(halls.findAll()).thenReturn(List.of(hall("h1"), hall("h2")));

        assertEquals(2, service.list(null).size());
        verify(halls, never()).findByCinemaCity(any());
    }

    @Test
    @DisplayName("list with a city asks the repository for that city only")
    void list_withCity_filters() {
        when(halls.findByCinemaCity("København")).thenReturn(List.of(hall("h1")));

        List<HallResponse> result = service.list("København");

        assertEquals(1, result.size());
        assertEquals("København", result.get(0).city());
        verify(halls, never()).findAll();
    }

    @Test
    @DisplayName("get returns the hall with its cinema and seat layout")
    void get_known_returnsHall() {
        when(halls.findById("h1")).thenReturn(Optional.of(hall("h1")));

        HallResponse response = service.get("h1");

        assertEquals("Bioflix Nørreport", response.cinemaName());
        assertEquals(1, response.rows().size());
    }

    @Test
    @DisplayName("get of an unknown id is 404")
    void get_unknown_notFound() {
        when(halls.findById("nope")).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> service.get("nope"));
    }

    @Test
    @DisplayName("create saves the hall and computes the capacity from the seats")
    void create_valid_computesCapacity() {
        when(halls.save(any(Hall.class))).thenAnswer(i -> {
            Hall h = i.getArgument(0);
            h.setId("h1");
            return h;
        });
        HallRequest request = new HallRequest("Sal 1", "Bioflix Nørreport", "København", List.of(
                new HallRequest.RowDto("A", List.of(seat(1), seat(2))),
                new HallRequest.RowDto("B", List.of(seat(1)))));

        HallResponse response = service.create(request);

        assertEquals("h1", response.id());
        assertEquals(3, response.capacity());
        assertEquals("København", response.city());
    }

    @Test
    @DisplayName("create with a duplicate seat number in a row breaks a business rule and nothing is saved")
    void create_duplicateSeat_businessRule() {
        HallRequest request = new HallRequest("Sal 1", "Bioflix Nørreport", "København", List.of(
                new HallRequest.RowDto("A", List.of(seat(1), seat(1)))));

        assertThrows(BusinessRuleException.class, () -> service.create(request));
        verify(halls, never()).save(any(Hall.class));
    }

    @Test
    @DisplayName("create with a duplicate row label breaks a business rule and nothing is saved")
    void create_duplicateRow_businessRule() {
        HallRequest request = new HallRequest("Sal 1", "Bioflix Nørreport", "København", List.of(
                new HallRequest.RowDto("A", List.of(seat(1))),
                new HallRequest.RowDto("A", List.of(seat(2)))));

        assertThrows(BusinessRuleException.class, () -> service.create(request));
        verify(halls, never()).save(any(Hall.class));
    }

    @Test
    @DisplayName("create of a hall name that already exists in the same cinema is a conflict and nothing is saved")
    void create_duplicateName_conflict() {
        when(halls.existsByCinema_NameAndName("Bioflix Nørreport", "Sal 1")).thenReturn(true);
        HallRequest request = new HallRequest("Sal 1", "Bioflix Nørreport", "København", List.of(
                new HallRequest.RowDto("A", List.of(seat(1)))));

        assertThrows(ConflictException.class, () -> service.create(request));
        verify(halls, never()).save(any(Hall.class));
    }

    @Test
    @DisplayName("create that loses a race against an identical request (unique index) is a conflict, not a 500")
    void create_duplicateKeyFromIndex_conflict() {
        when(halls.save(any(Hall.class))).thenThrow(new DuplicateKeyException("cinema_hall_name"));
        HallRequest request = new HallRequest("Sal 1", "Bioflix Nørreport", "København", List.of(
                new HallRequest.RowDto("A", List.of(seat(1)))));

        assertThrows(ConflictException.class, () -> service.create(request));
    }
}
