package dev.tkachuk.adnet.engine;

import static org.openjdk.jcstress.annotations.Expect.ACCEPTABLE;

import org.openjdk.jcstress.annotations.Actor;
import org.openjdk.jcstress.annotations.Arbiter;
import org.openjdk.jcstress.annotations.JCStressTest;
import org.openjdk.jcstress.annotations.Outcome;
import org.openjdk.jcstress.annotations.State;
import org.openjdk.jcstress.infra.results.ZI_Result;
import org.openjdk.jcstress.infra.results.ZZI_Result;

/** The money of a campaign. All loops of a server take from it, and one thread borrows and gives back. */
public final class BudgetStress {

    private static final int DAY = 20_000;

    private BudgetStress() {}

    @JCStressTest
    @Outcome(id = "true, false, 40", expect = ACCEPTABLE, desc = "The first click is paid.")
    @Outcome(id = "false, true, 40", expect = ACCEPTABLE, desc = "The second click is paid.")
    @State
    public static class MoneyForOneClick {
        private final Budget budget = new Budget();

        public MoneyForOneClick() {
            budget.lend(DAY, 100);
        }

        @Actor
        public void first(ZZI_Result result) {
            result.r1 = budget.charge(DAY, 60);
        }

        @Actor
        public void second(ZZI_Result result) {
            result.r2 = budget.charge(DAY, 60);
        }

        @Arbiter
        public void left(ZZI_Result result) {
            result.r3 = (int) budget.left(DAY);
        }
    }

    /** A click while the server stops. What it paid must not be given back as well. */
    @JCStressTest
    @Outcome(id = "true, 40", expect = ACCEPTABLE, desc = "The click is paid, the rest goes back.")
    @Outcome(id = "false, 100", expect = ACCEPTABLE, desc = "All of it goes back, the click is not paid.")
    @State
    public static class AClickWhileTheMoneyGoesBack {
        private final Budget budget = new Budget();

        public AClickWhileTheMoneyGoesBack() {
            budget.lend(DAY, 100);
        }

        @Actor
        public void click(ZI_Result result) {
            result.r1 = budget.charge(DAY, 60);
        }

        @Actor
        public void giveBack(ZI_Result result) {
            result.r2 = (int) budget.takeBack(DAY);
        }
    }

    /** There is enough for the click, so the order does not matter, and the sum has to be right. */
    @JCStressTest
    @Outcome(id = "true, 90", expect = ACCEPTABLE, desc = "100 and 50 lent, 60 paid.")
    @State
    public static class AClickWhileALoanComes {
        private final Budget budget = new Budget();

        public AClickWhileALoanComes() {
            budget.lend(DAY, 100);
        }

        @Actor
        public void loan() {
            budget.lend(DAY, 50);
        }

        @Actor
        public void click(ZI_Result result) {
            result.r1 = budget.charge(DAY, 60);
        }

        @Arbiter
        public void left(ZI_Result result) {
            result.r2 = (int) budget.left(DAY);
        }
    }

    /** A late click of yesterday and the first loan of today. */
    @JCStressTest
    @Outcome(id = "true, 50", expect = ACCEPTABLE, desc = "The click is paid with yesterday's money.")
    @Outcome(id = "false, 50", expect = ACCEPTABLE, desc = "Yesterday's money is gone, and today's is not touched.")
    @State
    public static class AClickWhileTheDayChanges {
        private final Budget budget = new Budget();

        public AClickWhileTheDayChanges() {
            budget.lend(DAY, 100);
        }

        @Actor
        public void loan() {
            budget.lend(DAY + 1, 50);
        }

        @Actor
        public void click(ZI_Result result) {
            result.r1 = budget.charge(DAY, 60);
        }

        @Arbiter
        public void left(ZI_Result result) {
            result.r2 = (int) budget.left(DAY + 1);
        }
    }
}
