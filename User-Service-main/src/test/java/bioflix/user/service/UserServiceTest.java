package bioflix.user.service;

import bioflix.user.dto.TokenValidationResponse;
import bioflix.user.dto.UpdateUserRequest;
import bioflix.user.dto.UserResponse;
import bioflix.user.entity.Role;
import bioflix.user.entity.User;
import bioflix.user.exception.ConflictException;
import bioflix.user.exception.ForbiddenException;
import bioflix.user.exception.InvalidTokenException;
import bioflix.user.exception.NotFoundException;
import bioflix.user.outbox.UserEvents;
import bioflix.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class UserServiceTest {

    private static final String EMAIL_CLAIM = "https://cinema.local/email";
    private static final String NAME_CLAIM = "https://cinema.local/name";

    private UserRepository repository;
    private UserEvents events;
    private UserService service;

    @BeforeEach
    void setUp() {
        repository = mock(UserRepository.class);
        events = mock(UserEvents.class);
        service = new UserService(repository, events, mock(PlatformTransactionManager.class),
                EMAIL_CLAIM, NAME_CLAIM, " Admin@BioFlix.local , boss@bioflix.local");
        when(repository.saveAndFlush(any(User.class))).thenAnswer(inv -> withId(inv.getArgument(0)));
    }

    // ---- first login / token validation

    @Test
    void firstLoginCreatesCustomerAndPublishesRegistered() {
        when(repository.findByAuth0Sub("auth0|anna")).thenReturn(Optional.empty());

        User user = service.getOrCreate(jwt("auth0|anna", "anna@example.com", "Anna Hansen"));

        assertThat(user.getEmail()).isEqualTo("anna@example.com");
        assertThat(user.getFullName()).isEqualTo("Anna Hansen");
        assertThat(user.getRole()).isEqualTo(Role.CUSTOMER);
        verify(events).registered(user);
    }

    @Test
    void knownUserIsReturnedWithoutNewEvent() {
        User existing = withId(new User("auth0|anna", "anna@example.com", "Anna"));
        when(repository.findByAuth0Sub("auth0|anna")).thenReturn(Optional.of(existing));

        assertThat(service.getOrCreate(jwt("auth0|anna", "anna@example.com", "Anna"))).isSameAs(existing);
        verify(repository, never()).saveAndFlush(any());
        verifyNoInteractions(events);
    }

    @Test
    void adminEmailsAreMatchedIgnoringCaseAndSpaces() {
        when(repository.findByAuth0Sub(anyString())).thenReturn(Optional.empty());

        User admin = service.getOrCreate(jwt("auth0|boss", "ADMIN@bioflix.local", "Boss"));

        assertThat(admin.getRole()).isEqualTo(Role.ADMIN);
    }

    @Test
    void missingNameFallsBackToEmail() {
        when(repository.findByAuth0Sub(anyString())).thenReturn(Optional.empty());

        User user = service.getOrCreate(jwt("auth0|x", "x@example.com", null));

        assertThat(user.getFullName()).isEqualTo("x@example.com");
    }

    @Test
    void tokenWithoutEmailClaimIsRejected() {
        when(repository.findByAuth0Sub(anyString())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getOrCreate(jwt("auth0|x", null, "X")))
                .isInstanceOf(InvalidTokenException.class);
        verifyNoInteractions(events);
    }

    @Test
    void deletedUserIsForbidden() {
        User deleted = withId(new User("auth0|gone", "gone@example.com", "Gone"));
        deleted.markDeleted();
        when(repository.findByAuth0Sub("auth0|gone")).thenReturn(Optional.of(deleted));

        assertThatThrownBy(() -> service.getOrCreate(jwt("auth0|gone", "gone@example.com", "Gone")))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    void parallelFirstLoginReturnsTheUserTheOtherRequestCreated() {
        User createdByOther = withId(new User("auth0|anna", "anna@example.com", "Anna"));
        when(repository.findByAuth0Sub("auth0|anna"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(createdByOther));
        when(repository.saveAndFlush(any(User.class))).thenThrow(new DataIntegrityViolationException("duplicate"));

        assertThat(service.getOrCreate(jwt("auth0|anna", "anna@example.com", "Anna"))).isSameAs(createdByOther);
    }

    @Test
    void emailTakenOnFirstLoginGivesConflict() {
        when(repository.findByAuth0Sub("auth0|copy")).thenReturn(Optional.empty());
        when(repository.saveAndFlush(any(User.class))).thenThrow(new DataIntegrityViolationException("duplicate"));

        assertThatThrownBy(() -> service.getOrCreate(jwt("auth0|copy", "anna@example.com", "Copy")))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void validateReturnsOurOwnIdAndRole() {
        User existing = withId(new User("auth0|anna", "anna@example.com", "Anna"));
        when(repository.findByAuth0Sub("auth0|anna")).thenReturn(Optional.of(existing));

        TokenValidationResponse response = service.validate(jwt("auth0|anna", "anna@example.com", "Anna"));

        assertThat(response.userId()).isEqualTo(existing.getId());
        assertThat(response.auth0Sub()).isEqualTo("auth0|anna");
        assertThat(response.role()).isEqualTo(Role.CUSTOMER);
    }

    // ---- profile changes

    @Test
    void updateWithChangesSavesAndPublishesUpdated() {
        User anna = stored(new User("auth0|anna", "anna@example.com", "Anna"));

        UserResponse response = service.update(anna.getId(),
                new UpdateUserRequest("anna.h@example.com", "Anna Hansen", "+45 12345678", true));

        assertThat(response.email()).isEqualTo("anna.h@example.com");
        assertThat(response.smsOptIn()).isTrue();
        verify(events).updated(anna);
    }

    @Test
    void updateWithoutChangesPublishesNothing() {
        User anna = stored(new User("auth0|anna", "anna@example.com", "Anna"));

        service.update(anna.getId(), new UpdateUserRequest("anna@example.com", "Anna", "  ", false));

        verifyNoInteractions(events);
    }

    @Test
    void updateToEmailOfAnotherActiveUserIsAConflict() {
        User anna = stored(new User("auth0|anna", "anna@example.com", "Anna"));
        when(repository.existsByEmailIgnoreCaseAndDeletedAtIsNullAndIdNot("bob@example.com", anna.getId()))
                .thenReturn(true);

        assertThatThrownBy(() -> service.update(anna.getId(),
                new UpdateUserRequest("bob@example.com", "Anna", null, false)))
                .isInstanceOf(ConflictException.class);
        verifyNoInteractions(events);
    }

    @Test
    void updatingAnUnknownUserIsNotFound() {
        UUID unknown = UUID.randomUUID();
        when(repository.findById(unknown)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.update(unknown, new UpdateUserRequest("a@b.dk", "A", null, false)))
                .isInstanceOf(NotFoundException.class);
    }

    // ---- delete and roles

    @Test
    void deleteAnonymisesAndPublishesDeleted() {
        User anna = stored(new User("auth0|anna", "anna@example.com", "Anna"));
        anna.setPhone("+45 12345678");

        service.delete(anna.getId());

        assertThat(anna.isDeleted()).isTrue();
        assertThat(anna.getEmail()).isEqualTo("deleted-" + anna.getId() + "@deleted.invalid");
        assertThat(anna.getFullName()).isEqualTo("Deleted user");
        assertThat(anna.getPhone()).isNull();
        ArgumentCaptor<UUID> deletedId = ArgumentCaptor.forClass(UUID.class);
        verify(events).deleted(deletedId.capture());
        assertThat(deletedId.getValue()).isEqualTo(anna.getId());
    }

    @Test
    void deletedUserCannotBeFetched() {
        User anna = stored(new User("auth0|anna", "anna@example.com", "Anna"));
        anna.markDeleted();

        assertThatThrownBy(() -> service.getById(anna.getId())).isInstanceOf(NotFoundException.class);
    }

    @Test
    void changeRoleSetsTheNewRole() {
        User anna = stored(new User("auth0|anna", "anna@example.com", "Anna"));

        assertThat(service.changeRole(anna.getId(), Role.ADMIN).role()).isEqualTo(Role.ADMIN);
    }

    @Test
    void requireAdminRejectsCustomers() {
        User customer = withId(new User("auth0|anna", "anna@example.com", "Anna"));
        User admin = withId(new User("auth0|boss", "boss@bioflix.local", "Boss"));
        admin.setRole(Role.ADMIN);

        assertThatThrownBy(() -> service.requireAdmin(customer)).isInstanceOf(ForbiddenException.class);
        service.requireAdmin(admin);
    }

    // ---- helpers

    private User stored(User user) {
        withId(user);
        when(repository.findById(user.getId())).thenReturn(Optional.of(user));
        return user;
    }

    private static User withId(User user) {
        if (user.getId() == null) {
            ReflectionTestUtils.setField(user, "id", UUID.randomUUID());
        }
        return user;
    }

    private static Jwt jwt(String sub, String email, String name) {
        Jwt.Builder builder = Jwt.withTokenValue("token").header("alg", "none").subject(sub);
        if (email != null) {
            builder.claim(EMAIL_CLAIM, email);
        }
        if (name != null) {
            builder.claim(NAME_CLAIM, name);
        }
        return builder.build();
    }
}
