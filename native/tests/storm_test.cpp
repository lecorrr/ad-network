#include "storm.hpp"

#include <arpa/inet.h>
#include <gtest/gtest.h>
#include <poll.h>
#include <sys/socket.h>
#include <unistd.h>

#include <atomic>
#include <chrono>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>

namespace adstorm {
namespace {

using namespace std::chrono_literals;

// A server of one thread that answers at once, except that it stands still for a while after some number of requests.
class StallingServer {
public:
    StallingServer(std::string answer, std::uint64_t stall_after, std::chrono::milliseconds stall)
        : answer_(std::move(answer)),
          stall_after_(stall_after),
          stall_(stall),
          listener_(socket(AF_INET, SOCK_STREAM, 0)) {
        sockaddr_in address{};
        address.sin_family = AF_INET;
        address.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        socklen_t length = sizeof(address);
        if (bind(listener_, reinterpret_cast<sockaddr*>(&address), length) != 0 || listen(listener_, 128) != 0 ||
            getsockname(listener_, reinterpret_cast<sockaddr*>(&address), &length) != 0) {
            throw std::runtime_error("the test server cannot listen");
        }
        address_ = address;
        thread_ = std::jthread([this](const std::stop_token& stop) { serve(stop); });
    }
    StallingServer(const StallingServer&) = delete;
    StallingServer& operator=(const StallingServer&) = delete;
    ~StallingServer() {
        thread_.request_stop();
        thread_.join();
        for (const pollfd& client : sockets_) {
            close(client.fd);
        }
    }

    [[nodiscard]] sockaddr_in address() const { return address_; }
    [[nodiscard]] std::uint64_t requests() const { return requests_; }

private:
    void serve(const std::stop_token& stop) {
        sockets_.push_back({listener_, POLLIN, 0});
        while (!stop.stop_requested()) {
            poll(sockets_.data(), sockets_.size(), 5);
            if ((sockets_[0].revents & POLLIN) != 0) {
                sockets_.push_back({accept(listener_, nullptr, nullptr), POLLIN, 0});
            }
            for (std::size_t i = 1; i < sockets_.size(); i++) {
                if ((sockets_[i].revents & POLLIN) != 0) {
                    answer(sockets_[i]);
                }
            }
        }
    }

    void answer(pollfd& client) {
        char request[4096];
        const ssize_t received = recv(client.fd, request, sizeof(request), 0);
        if (received <= 0) {
            close(client.fd);
            client.fd = -1;  // poll passes over it
            return;
        }
        if (++requests_ == stall_after_) {
            std::this_thread::sleep_for(stall_);
        }
        send(client.fd, answer_.data(), answer_.size(), MSG_NOSIGNAL);
    }

    std::string answer_;
    std::uint64_t stall_after_;
    std::chrono::milliseconds stall_;
    int listener_;
    sockaddr_in address_{};
    std::vector<pollfd> sockets_;
    std::atomic<std::uint64_t> requests_ = 0;
    std::jthread thread_;
};

const std::string kAnswer = "HTTP/1.1 200 OK\r\ncontent-length: 5\r\n\r\nhello";

Plan plan(const StallingServer& server, double rate, std::chrono::nanoseconds duration) {
    Plan plan;
    plan.target = server.address();
    plan.rate = rate;
    plan.duration = duration;
    plan.connections = 8;
    plan.threads = 2;
    plan.requests = {"GET / HTTP/1.1\r\nHost: test\r\n\r\n"};
    plan.patience = 5s;
    return plan;
}

TEST(Storm, SendsAsManyRequestsAsThePlanSays) {
    const StallingServer server(kAnswer, 0, 0ms);

    const Outcome outcome = run(plan(server, 2000, 500ms));

    EXPECT_NEAR(static_cast<double>(outcome.due), 1000, 2);
    EXPECT_EQ(outcome.answered, outcome.due);
    EXPECT_EQ(outcome.answered, server.requests());
    EXPECT_EQ(outcome.by_class[2], outcome.answered);
    EXPECT_EQ(outcome.connection_errors, 0U);
    EXPECT_EQ(outcome.bytes, outcome.answered * kAnswer.size());
}

// The reason for this tool. The server stands still for 300 ms, and 600 requests are due in that time. All of them
// wait, 150 ms on average. Measured from the moment they were sent, only the 8 on the 8 connections did.
TEST(Storm, CountsEveryRequestThatHadToWaitForAPause) {
    const StallingServer server(kAnswer, 500, 300ms);

    const Outcome outcome = run(plan(server, 2000, 1s));

    EXPECT_EQ(outcome.answered, outcome.due);
    EXPECT_GE(outcome.since_due.at_share(0.80), std::chrono::nanoseconds(50ms).count());
    EXPECT_LT(outcome.since_sent.at_share(0.98), std::chrono::nanoseconds(50ms).count());
    EXPECT_GE(outcome.since_sent.max(), std::chrono::nanoseconds(290ms).count());
}

TEST(Storm, SaysHowManyRequestsWereNeverAnswered) {
    const StallingServer server(kAnswer, 100, 1500ms);
    Plan impatient = plan(server, 1000, 500ms);
    impatient.patience = 100ms;

    const Outcome outcome = run(impatient);

    EXPECT_NEAR(static_cast<double>(outcome.due), 500, 2);
    EXPECT_LT(outcome.answered, 150U);
}

TEST(Storm, SendsAsFastAsAnswersComeWithoutARate) {
    const StallingServer server(kAnswer, 0, 0ms);

    const Outcome outcome = run(plan(server, 0, 300ms));

    EXPECT_GT(outcome.answered, 500U);
    EXPECT_EQ(outcome.answered, outcome.due);
}

TEST(Storm, CountsAnswersByTheirStatus) {
    const StallingServer server("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\n\r\n", 0, 0ms);

    const Outcome outcome = run(plan(server, 1000, 200ms));

    EXPECT_EQ(outcome.by_class[5], outcome.answered);
    EXPECT_GT(outcome.answered, 0U);
}

TEST(Storm, DoesNotTakeWhatItCannotMeasure) {
    const StallingServer no_length("HTTP/1.1 200 OK\r\n\r\n", 0, 0ms);
    const StallingServer too_long(kAnswer + "!", 0, 0ms);
    const StallingServer other_protocol("SSH-2.0-OpenSSH\r\n\r\n", 0, 0ms);

    EXPECT_THROW(run(plan(no_length, 1000, 200ms)), std::runtime_error);
    EXPECT_THROW(run(plan(too_long, 1000, 200ms)), std::runtime_error);
    EXPECT_THROW(run(plan(other_protocol, 1000, 200ms)), std::runtime_error);
}

TEST(Storm, SaysWhenNobodyListens) {
    Plan nobody;
    nobody.target.sin_family = AF_INET;
    nobody.target.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    nobody.target.sin_port = htons(1);
    nobody.requests = {"x"};
    EXPECT_THROW(run(nobody), std::system_error);
}

}  // namespace
}  // namespace adstorm
