package dev.tkachuk.adnet.contracts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import dev.tkachuk.adnet.contracts.Loans.Loan;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LoansTest {

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void aLoanIsNeverNothing(long micros) {
        assertThatIllegalArgumentException().isThrownBy(() -> new Loan(1, 20_810, micros));
    }

    @Test
    void aLoanCanBeSmall() {
        assertThat(new Loan(1, 20_810, 1).micros()).isEqualTo(1);
    }
}
