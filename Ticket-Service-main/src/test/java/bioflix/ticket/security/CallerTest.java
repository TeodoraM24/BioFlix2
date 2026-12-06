package bioflix.ticket.security;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class CallerTest {

    private static final String ALICE = "11111111-1111-4111-8111-111111111111";
    private static final String BOB = "22222222-2222-4222-8222-222222222222";

    @ParameterizedTest(name = "role \"{0}\" is admin")
    @ValueSource(strings = {"ADMIN", "admin", "Admin", " ADMIN ", "\tADMIN\n"})
    void adminRoleIsRecognisedWhateverTheCaseAndWhitespace(String role) {
        // Arrange
        Caller caller = new Caller(ALICE, role);

        // Act
        boolean admin = caller.isAdmin();

        // Assert
        assertThat(admin).isTrue();
    }

    @ParameterizedTest(name = "role \"{0}\" is not admin")
    @NullAndEmptySource
    @ValueSource(strings = {" ", "CUSTOMER", "ADMINS", "ADMI", "AD MIN", "SUPERADMIN"})
    void anyOtherRoleIsNotAdmin(String role) {
        // Arrange
        Caller caller = new Caller(ALICE, role);

        // Act
        boolean admin = caller.isAdmin();

        // Assert
        assertThat(admin).isFalse();
    }

    @ParameterizedTest(name = "caller {0} with role {1} looking at a ticket owned by {2} -> {3}")
    @CsvSource(nullValues = "null", value = {
            // caller,  role,       owner, can see
            ALICE + ",  CUSTOMER, " + ALICE + ", true",    // own ticket
            ALICE + ",  null,     " + ALICE + ", true",    // own ticket, no role header
            BOB + ",    CUSTOMER, " + ALICE + ", false",   // someone else's ticket
            BOB + ",    null,     " + ALICE + ", false",
            BOB + ",    ADMIN,    " + ALICE + ", true",    // admins see everything
            "null,      CUSTOMER, " + ALICE + ", false",   // no user id
            "null,      CUSTOMER, null,          false"    // no user id must not match a missing owner
    })
    void canSeeOnlyOwnTicketsUnlessAdmin(String userId, String role, String ownerId, boolean expected) {
        // Arrange
        Caller caller = new Caller(userId, role);

        // Act
        boolean canSee = caller.canSee(ownerId);

        // Assert
        assertThat(canSee).isEqualTo(expected);
    }
}
