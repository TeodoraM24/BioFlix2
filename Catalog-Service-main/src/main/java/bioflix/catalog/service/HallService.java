package bioflix.catalog.service;

import bioflix.catalog.dto.HallRequest;
import bioflix.catalog.dto.HallResponse;
import bioflix.catalog.entity.Hall;
import bioflix.catalog.exception.BusinessRuleException;
import bioflix.catalog.exception.NotFoundException;
import bioflix.catalog.mapper.CatalogMapper;
import bioflix.catalog.repository.HallRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class HallService {

    private final HallRepository halls;
    private final CatalogMapper mapper;
    private final CatalogValidation validation;

    public List<HallResponse> list(String city) {
        List<Hall> result = city == null ? halls.findAll() : halls.findByCinemaCity(city);
        return result.stream().map(mapper::toResponse).toList();
    }

    public HallResponse get(String id) {
        return mapper.toResponse(find(id));
    }

    public HallResponse create(HallRequest request) {
        Hall hall = mapper.toEntity(request);
        List<String> errors = validation.validateSeatLayout(hall.getRows());
        if (!errors.isEmpty()) {
            throw new BusinessRuleException(String.join("; ", errors));
        }
        Hall saved = halls.save(hall);
        log.info("Hall created: id={} name={} capacity={}", saved.getId(), saved.getName(), saved.getCapacity());
        return mapper.toResponse(saved);
    }

    /** Halls cannot be changed once created, so this is cached without any eviction. */
    @Cacheable(cacheNames = "halls", key = "#id")
    public Hall find(String id) {
        return halls.findById(id).orElseThrow(() -> new NotFoundException("Hall", id));
    }
}