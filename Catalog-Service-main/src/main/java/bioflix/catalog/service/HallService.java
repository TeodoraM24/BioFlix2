package bioflix.catalog.service;

import bioflix.catalog.dto.HallRequest;
import bioflix.catalog.dto.HallResponse;
import bioflix.catalog.entity.Hall;
import bioflix.catalog.exception.BusinessRuleException;
import bioflix.catalog.exception.ConflictException;
import bioflix.catalog.exception.NotFoundException;
import bioflix.catalog.mapper.CatalogMapper;
import bioflix.catalog.repository.HallRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class HallService {

    private static final String HALL = "Hall";

    private final HallRepository halls;
    private final CatalogMapper mapper;
    private final CatalogValidation validation;

    public List<HallResponse> list(String city) {
        List<Hall> result = city == null ? halls.findAll() : halls.findByCinemaCity(city);
        return result.stream().map(mapper::toResponse).toList();
    }

    /** Public read: straight from the database (see load). */
    public HallResponse get(String id) {
        return mapper.toResponse(load(id));
    }

    public HallResponse create(HallRequest request) {
        Hall hall = mapper.toEntity(request);
        List<String> errors = validation.validateSeatLayout(hall.getRows());
        if (!errors.isEmpty()) {
            throw new BusinessRuleException(String.join("; ", errors));
        }
        // A hall name is unique within a cinema, so repeating the same POST cannot create a second hall
        if (halls.existsByCinema_NameAndName(request.cinemaName(), request.name())) {
            throw duplicate(request);
        }
        Hall saved;
        try {
            saved = halls.save(hall);
        } catch (DuplicateKeyException e) {
            throw duplicate(request);   // two identical requests at the same moment: the unique index stopped one
        }
        log.info("Hall created: id={} name={} capacity={}", saved.getId(), saved.getName(), saved.getCapacity());
        return mapper.toResponse(saved);
    }

    private static ConflictException duplicate(HallRequest request) {
        return new ConflictException("Hall " + request.name() + " already exists in " + request.cinemaName());
    }

    /**
     * Cached lookup for the other services (ShowtimeService, so also the gRPC call). Halls cannot be changed once
     * created, so this is cached without any eviction. Only calls from other beans go through Spring's cache proxy,
     * which is why get() above uses load() and never calls this method itself.
     */
    @Cacheable(cacheNames = "halls", key = "#id")
    public Hall find(String id) {
        return load(id);
    }

    private Hall load(String id) {
        return halls.findById(Ids.require(id, HALL)).orElseThrow(() -> new NotFoundException(HALL, id));
    }
}