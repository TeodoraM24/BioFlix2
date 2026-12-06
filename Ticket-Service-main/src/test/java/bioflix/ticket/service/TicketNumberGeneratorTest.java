package bioflix.ticket.service;

import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TicketNumberGeneratorTest {

    private final TicketNumberGenerator generator = new TicketNumberGenerator();

    @RepeatedTest(20)
    void ticketNumbersHaveTheDesignFormat() {
        // Arrange – a new random number each repetition

        // Act
        String ticketNumber = generator.next();

        // Assert – TK-, 4 characters, -, 4 characters, 12 in total
        assertThat(ticketNumber).hasSize(12).matches("TK-[2-9A-HJ-NP-Z]{4}-[2-9A-HJ-NP-Z]{4}");
    }

    @Test
    void lookAlikeCharactersAreNeverUsed() {
        // Arrange
        StringBuilder all = new StringBuilder();

        // Act
        for (int i = 0; i < 2_000; i++) {
            all.append(generator.next().substring(3).replace("-", ""));
        }

        // Assert – 0/O and 1/I are hard to tell apart when read out at the door
        assertThat(all.toString()).doesNotContain("0", "1", "O", "I");
    }

    @Test
    void numbersAreSpreadOutEnoughToRarelyCollide() {
        // Arrange
        Set<String> seen = new HashSet<>();

        // Act
        for (int i = 0; i < 10_000; i++) {
            seen.add(generator.next());
        }

        // Assert – 32^8 ≈ 10^12 possibilities, so 10 000 numbers should all differ
        assertThat(seen).hasSize(10_000);
    }
}
