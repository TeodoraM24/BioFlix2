package bioflix.gateway.auth;

import java.util.UUID;

public record Identity(UUID userId, String role) {
}
