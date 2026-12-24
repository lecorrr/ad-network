package dev.tkachuk.adnet.server;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import dev.tkachuk.adnet.contracts.Loans;
import dev.tkachuk.adnet.contracts.Loans.Loan;
import dev.tkachuk.adnet.service.Secret;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class HttpBankTest {

    private static final UUID ID = UUID.fromString("00000000-0000-0000-0000-000000000005");

    private final List<String> received = new CopyOnWriteArrayList<>();
    private HttpServer campaignService;
    private HttpBank bank;
    private int status = 200;
    private String answer = "";

    @BeforeEach
    void start() throws IOException {
        campaignService = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        campaignService.createContext("/", exchange -> {
            received.add(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " "
                    + exchange.getRequestHeaders().getFirst("Authorization") + " "
                    + new String(exchange.getRequestBody().readAllBytes(), UTF_8));
            byte[] body = answer.getBytes(UTF_8);
            exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        campaignService.start();
        bank = new HttpBank(
                URI.create("http://127.0.0.1:" + campaignService.getAddress().getPort()), new Secret("key"));
    }

    @AfterEach
    void stop() {
        bank.close();
        campaignService.stop(0);
    }

    @Test
    void asksForLoans() throws Exception {
        answer = "{\"loans\":[{\"campaignId\":4,\"day\":20810,\"micros\":5000}]}";
        Loans.Reply reply = bank.borrow(new Loans.Request(ID, 7, List.of(4, 9)));
        assertThat(reply.loans()).containsExactly(new Loan(4, 20_810, 5_000));
        assertThat(received)
                .containsExactly("POST /internal/loans Bearer key"
                        + " {\"requestId\":\"00000000-0000-0000-0000-000000000005\",\"server\":7,\"campaigns\":[4,9]}");
    }

    @Test
    void givesLoansBack() throws Exception {
        status = 204;
        bank.giveBack(new Loans.Return(ID, 7, List.of(new Loan(4, 20_810, 5_000))));
        assertThat(received)
                .containsExactly("POST /internal/loans/returns Bearer key"
                        + " {\"requestId\":\"00000000-0000-0000-0000-000000000005\",\"server\":7,"
                        + "\"unspent\":[{\"campaignId\":4,\"day\":20810,\"micros\":5000}]}");
    }

    @Test
    void saysWhenTheAnswerIsNoAnswer() {
        Loans.Request request = new Loans.Request(ID, 7, List.of(4));
        status = 503;
        assertThatThrownBy(() -> bank.borrow(request))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("503");
        status = 200;
        answer = "<html>";
        assertThatThrownBy(() -> bank.borrow(request)).isInstanceOf(IOException.class);
        answer = "{\"loans\":[{\"campaignId\":4,\"day\":20810,\"micros\":-1}]}";
        assertThatThrownBy(() -> bank.borrow(request)).isInstanceOf(IOException.class);
    }
}
