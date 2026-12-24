package dev.tkachuk.adnet.http;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class TextViewTest {

    @ParameterizedTest
    @CsvSource({"0,0", "7,7", "0042,42", "2147483647,2147483647"})
    void readsNumbers(String text, int number) {
        assertThat(view(text).toInt()).isEqualTo(number);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "-1", "+1", "1a", " 1", "2147483648", "99999999999"})
    void saysWhenSomethingIsNotANumber(String text) {
        assertThat(view(text).toInt()).isEqualTo(-1);
    }

    @ParameterizedTest
    @CsvSource({
        "plain,plain",
        "a+b%2Bc,a b+c",
        "%D0%BA%D1%80%D0%BE%D1%81%D1%96%D0%B2%D0%BA%D0%B8,кросівки",
        "%d0%ba,к",
        "100%25,100%",
    })
    void decodesQueries(String encoded, String decoded) {
        assertThat(view(encoded).decoded()).isEqualTo(decoded);
    }

    @ParameterizedTest
    @ValueSource(strings = {"%", "%2", "a%zz", "%-1"})
    void saysWhenAnEncodingIsBroken(String encoded) {
        assertThat(view(encoded).decoded()).isNull();
    }

    @Test
    void doesNotDecodeIntoATargetThatIsTooSmall() {
        assertThat(view("abc").decode(0, 3, new byte[2])).isEqualTo(-1);
        assertThat(view("abc").decode(0, 3, new byte[3])).isEqualTo(3);
    }

    @Test
    void decodesAPart() {
        TextView list = view("a%2Cb,c+d");
        byte[] target = new byte[8];
        assertThat(list.decode(0, 5, target)).isEqualTo(3);
        assertThat(new String(target, 0, 3, US_ASCII)).isEqualTo("a,b");
        assertThat(list.decode(6, 9, target)).isEqualTo(3);
        assertThat(new String(target, 0, 3, US_ASCII)).isEqualTo("c d");
        assertThat(list.decode(0, 2, target)).as("the encoding is cut").isEqualTo(-1);
        assertThatThrownBy(() -> list.decode(6, 10, target)).isInstanceOf(IndexOutOfBoundsException.class);
    }

    @Test
    void saysWhatStandsWhere() {
        TextView view = view("abc");
        assertThat(view.has("abc", 0)).isTrue();
        assertThat(view.has("bc", 1)).isTrue();
        assertThat(view.has("bc", 0)).isFalse();
        assertThat(view.has("c>", 2)).as("beyond the end").isFalse();
        assertThat(view.has("<a", -1)).as("before the start").isFalse();
    }

    @Test
    void findsAndNarrows() {
        TextView view = view("theme=dark; uid=0011; uid=22");
        int start = view.indexOf("uid=", 0);
        assertThat(start).isEqualTo(12);
        assertThat(view.indexOf("uid=", start + 1)).isEqualTo(22);
        assertThat(view.indexOf("uid=", 23)).isEqualTo(-1);
        view.narrow(start + 4, view.indexOf(";", start));
        assertThat(view).hasToString("0011");
        assertThat(view.is("0011")).isTrue();
        assertThat(view.is("001")).isFalse();
        assertThat(view.at(2)).isEqualTo((byte) '1');
        assertThatThrownBy(() -> view.at(4)).isInstanceOf(IndexOutOfBoundsException.class);
        assertThatThrownBy(() -> view.narrow(0, 5)).isInstanceOf(IndexOutOfBoundsException.class);
        assertThat(new TextView().length()).isZero();
    }

    private static TextView view(String text) {
        ByteBuffer buffer = ByteBuffer.wrap(("<" + text + ">").getBytes(US_ASCII));
        TextView view = new TextView();
        view.set(buffer, 1, 1 + text.length());
        return view;
    }
}
