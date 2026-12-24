package dev.tkachuk.adnet.campaigns;

import dev.tkachuk.adnet.contracts.Loans;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The addresses for ad servers, see {@link Loans}. */
@RestController
class LoanController {

    private final Lender lender;

    LoanController(Lender lender) {
        this.lender = lender;
    }

    @PostMapping(Loans.REQUEST_PATH)
    Loans.Reply lend(@RequestBody Loans.Request request) {
        return lender.lend(request);
    }

    @PostMapping(Loans.RETURN_PATH)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void takeBack(@RequestBody Loans.Return unspent) {
        lender.takeBack(unspent);
    }
}
