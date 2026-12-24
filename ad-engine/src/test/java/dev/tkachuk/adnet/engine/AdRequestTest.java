package dev.tkachuk.adnet.engine;

import static org.assertj.core.api.Assertions.assertThat;

import dev.tkachuk.adnet.contracts.Device;
import dev.tkachuk.adnet.contracts.Keywords;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class AdRequestTest {

    private final AdRequest request = Samples.request();

    @ParameterizedTest
    @CsvSource({
        "UA, UA",
        "ua, UA",
        "Pl, PL",
        "AA, AA",
        "ZZ, ZZ",
        "'1A', ZZ",
        "'A1', ZZ",
        "'@A', ZZ",
        "'[A', ZZ",
        "'  ', ZZ"
    })
    void keepsACountryOfTwoLettersInEitherCase(String given, String kept) {
        request.setCountry((byte) given.charAt(0), (byte) given.charAt(1));

        assertThat("" + (char) request.countryFirst() + (char) request.countrySecond())
                .isEqualTo(kept);
    }

    @Test
    void doesNotTakeAnUnknownCountryForARealOne() {
        assertThat(AdRequest.countryCode('?', '?')).isGreaterThan(AdRequest.countryCode('Z', 'Z'));
    }

    @Test
    void forgetsTheRequestBefore() {
        request.setCountry((byte) 'U', (byte) 'A');
        request.addKeyword(5);

        request.reset(9, Device.TABLET, 1, Samples.NOW);

        assertThat(request.country()).isEqualTo(AdRequest.UNKNOWN_COUNTRY);
        assertThat(request.keywordCount()).isZero();
        assertThat(request.slot()).isEqualTo(9);
        assertThat(request.device()).isEqualTo(Device.TABLET);
    }

    @Test
    void keepsTheFirstSixteenKeywordsAndNoEmptyOnes() {
        request.addKeyword(Keywords.NONE);
        for (int i = 1; i <= 20; i++) {
            request.addKeyword(i);
        }

        assertThat(request.keywordCount()).isEqualTo(16);
        assertThat(request.keyword(0)).isEqualTo(1);
        assertThat(request.keyword(15)).isEqualTo(16);
    }

    @ParameterizedTest
    @CsvSource({"0, 0, 0", "3599999, 0, 0", "3600000, 0, 1", "86399999, 0, 23", "86400000, 1, 0", "-1, -1, 23"})
    void knowsTheDayAndTheHourInUtc(long millis, int day, int hour) {
        request.reset(1, Device.MOBILE, 1, millis);

        assertThat(request.day()).isEqualTo(day);
        assertThat(request.hourOfDay()).isEqualTo(hour);
    }
}
