package dev.tkachuk.adnet.contracts;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class KeywordsTest {

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "'  Running   Shoes '|running shoes",
                "Кросівки ДЛЯ бігу|кросівки для бігу",
                "'a\tb'|a b",
                "'Cafe\u0301'|caf\u00e9",
            })
    void bringsBothSidesIntoOneForm(String typed, String normal) {
        assertThat(Keywords.normalize(typed)).isEqualTo(normal);
    }

    /** The two ways to a number, the short one for ASCII and the one through a String, may never disagree. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "shoes",
                "  Running \t Shoes ",
                "A",
                "a-1_b",
                "Кросівки ДЛЯ  бігу ",
                "КРОСІВКИ",
                "İstanbul",
                "Straße",
                "cafe\u0301"
            })
    void hashesRawBytesAsItHashesTheNormalForm(String typed) {
        byte[] bytes = ("<<" + typed + ">").getBytes(UTF_8);
        assertThat(Keywords.hashOfRaw(bytes, 2, bytes.length - 1)).isEqualTo(Keywords.hash(Keywords.normalize(typed)));
    }

    @Test
    void agreesOnAnyTextOfAsciiCharacters() {
        Random random = new Random(4);
        for (int i = 0; i < 20_000; i++) {
            byte[] typed = new byte[random.nextInt(8)];
            for (int at = 0; at < typed.length; at++) {
                // Half of them around the spaces and the letters, where the borders are.
                typed[at] = (byte)
                        (random.nextBoolean()
                                ? random.nextInt(128)
                                : "\b\t\n\r\016 @AZ[`az{".charAt(random.nextInt(14)));
            }
            String text = new String(typed, UTF_8);
            assertThat(Keywords.hashOfRaw(typed, 0, typed.length))
                    .as(() -> Arrays.toString(typed))
                    .isEqualTo(Keywords.hash(Keywords.normalize(text)));
        }
    }

    /** Every character there is, so that no advertiser can save a keyword that the servers then refuse. */
    @Test
    void doesNotChangeAKeywordASecondTime() {
        for (int character = 0; character <= Character.MAX_CODE_POINT; character++) {
            if (character < Character.MIN_SURROGATE || character > Character.MAX_SURROGATE) {
                String once = Keywords.normalize("a" + Character.toString(character) + "b");
                if (!Keywords.normalize(once).equals(once)) {
                    fail("U+%04X changes twice", character);
                }
            }
        }
    }

    @Test
    void nothingHasItsOwnNumber() {
        assertThat(Keywords.hash("")).isEqualTo(Keywords.NONE);
        assertThat(Keywords.hashOfRaw(" \t ".getBytes(UTF_8), 0, 3)).isEqualTo(Keywords.NONE);
        assertThat(Keywords.hash("a")).isNotEqualTo(Keywords.NONE).isNotEqualTo(Keywords.hash("b"));
    }
}
