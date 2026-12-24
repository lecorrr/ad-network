package dev.tkachuk.adnet.engine;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import dev.tkachuk.adnet.contracts.Device;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class TicketSealTest {

    private final TicketSeal seal = new TicketSeal(key(7));

    @ParameterizedTest
    @EnumSource
    void givesBackTheTicketItSealed(Device device) {
        AdTicket ticket = ticket(device);

        String text = new String(seal.seal(ticket), US_ASCII);

        assertThat(text).hasSize(TicketSeal.TEXT_LENGTH).matches("[A-Za-z0-9_-]+");
        assertThat(seal.open(text)).isEqualTo(ticket);
        assertThat(new TicketSeal(key(7)).open(text)).as("on another loop").isEqualTo(ticket);
    }

    @Test
    void refusesATicketWithAnyCharacterChanged() {
        String text = new String(seal.seal(ticket(Device.MOBILE)), US_ASCII);

        for (int i = 0; i < text.length(); i++) {
            char other = text.charAt(i) == 'A' ? 'Q' : 'A';
            String changed = text.substring(0, i) + other + text.substring(i + 1);
            assertThat(seal.open(changed)).as("character " + i).isNull();
        }
    }

    @Test
    void refusesATicketSealedWithAnotherKey() {
        String text = new String(new TicketSeal(key(8)).seal(ticket(Device.MOBILE)), US_ASCII);

        assertThat(seal.open(text)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "abc"})
    void refusesTextThatIsNoTicket(String text) {
        assertThat(seal.open(text)).isNull();
        assertThat(seal.open("A".repeat(TicketSeal.TEXT_LENGTH))).isNull();
        assertThat(seal.open("%".repeat(TicketSeal.TEXT_LENGTH))).isNull();
        assertThat(seal.open("A".repeat(TicketSeal.TEXT_LENGTH + 1))).isNull();
    }

    @Test
    void worksOnAfterARefusal() {
        AdTicket ticket = ticket(Device.TABLET);
        String text = new String(seal.seal(ticket), US_ASCII);
        seal.open("A".repeat(TicketSeal.TEXT_LENGTH));

        assertThat(seal.open(text)).isEqualTo(ticket);
    }

    @Test
    void wantsAKeyThatCannotBeGuessed() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new TicketSeal(new byte[31]))
                .withMessageContaining("32 bytes");
    }

    @Test
    void writesACountryAsTwoLetters() {
        short country = AdTicket.country((byte) 'U', (byte) 'A');

        assertThat((char) (country & 0xff)).isEqualTo('U');
        assertThat((char) (country >>> 8)).isEqualTo('A');
    }

    private static AdTicket ticket(Device device) {
        return new AdTicket(
                0x7123_4567_89ab_cdefL,
                1_000_001,
                123_456_789_012L,
                77,
                -5,
                Long.MIN_VALUE,
                0.0123f,
                AdTicket.country((byte) 'U', (byte) 'A'),
                device);
    }

    private static byte[] key(int fill) {
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) fill);
        return key;
    }
}
