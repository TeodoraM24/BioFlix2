package bioflix.notification.service;

import bioflix.notification.entity.Recipient;
import bioflix.notification.repository.RecipientRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Commutative handling of user.* events: the final state is the same whatever order they arrive in. */
class RecipientServiceTest {

    private static final UUID USER = UUID.fromString("a91e44f0-1111-4c55-9a43-5d1b7f0e9a21");
    private static final Instant T1 = Instant.parse("2026-11-01T10:00:00Z");
    private static final Instant T2 = T1.plusSeconds(60);
    private static final Instant T3 = T1.plusSeconds(120);

    private final Map<UUID, Recipient> table = new HashMap<>();
    private RecipientService service;

    @BeforeEach
    void setUp() {
        RecipientRepository repository = mock(RecipientRepository.class);
        when(repository.findById(any())).thenAnswer(inv -> Optional.ofNullable(table.get(inv.<UUID>getArgument(0))));
        when(repository.save(any(Recipient.class))).thenAnswer(inv -> {
            Recipient r = inv.getArgument(0);
            table.put(r.getUserId(), r);
            return r;
        });
        service = new RecipientService(repository);
    }

    @Test
    void newerUpdateWins() {
        service.upsert(USER, "old@example.com", "Anna", null, false, T1);
        service.upsert(USER, "new@example.com", "Anna Hansen", "+45 12345678", true, T2);

        Recipient r = table.get(USER);
        assertThat(r.getEmail()).isEqualTo("new@example.com");
        assertThat(r.canReceiveSms()).isTrue();
        assertThat(r.getLastEventAt()).isEqualTo(T2);
    }

    @Test
    void olderUpdateArrivingLateIsIgnored() {
        service.upsert(USER, "new@example.com", "Anna Hansen", null, false, T2);
        service.upsert(USER, "old@example.com", "Anna", null, false, T1);

        assertThat(table.get(USER).getEmail()).isEqualTo("new@example.com");
        assertThat(table.get(USER).getLastEventAt()).isEqualTo(T2);
    }

    @Test
    void sameEventsInEitherOrderGiveTheSameState() {
        service.upsert(USER, "a@example.com", "A", null, false, T1);
        service.upsert(USER, "b@example.com", "B", null, false, T2);
        Recipient inOrder = table.remove(USER);

        service.upsert(USER, "b@example.com", "B", null, false, T2);
        service.upsert(USER, "a@example.com", "A", null, false, T1);
        Recipient reversed = table.get(USER);

        assertThat(reversed.getEmail()).isEqualTo(inOrder.getEmail());
        assertThat(reversed.getFullName()).isEqualTo(inOrder.getFullName());
        assertThat(reversed.getLastEventAt()).isEqualTo(inOrder.getLastEventAt());
    }

    @Test
    void deleteIsATombstoneThatLaterUpdatesCannotRevive() {
        service.upsert(USER, "anna@example.com", "Anna", "+45 12345678", true, T1);
        service.markDeleted(USER, T2);
        service.upsert(USER, "anna@example.com", "Anna", null, false, T3);

        Recipient r = table.get(USER);
        assertThat(r.isDeleted()).isTrue();
        assertThat(r.getEmail()).isNull();
        assertThat(r.getPhone()).isNull();
        assertThat(r.canReceiveSms()).isFalse();
    }

    @Test
    void deleteBeforeRegisterStillEndsDeleted() {
        service.markDeleted(USER, T2);
        service.upsert(USER, "anna@example.com", "Anna", null, false, T1);

        assertThat(table.get(USER).isDeleted()).isTrue();
        assertThat(table.get(USER).getEmail()).isNull();
    }

    @Test
    void smsNeedsOptInAndAPhoneNumber() {
        service.upsert(USER, "anna@example.com", "Anna", null, true, T1);
        assertThat(table.get(USER).canReceiveSms()).isFalse();

        service.upsert(USER, "anna@example.com", "Anna", "+45 12345678", false, T2);
        assertThat(table.get(USER).canReceiveSms()).isFalse();
    }

    @Test
    void unknownUserIsEmpty() {
        assertThat(service.find(UUID.randomUUID())).isEmpty();
    }
}
