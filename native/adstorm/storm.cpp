#include "storm.hpp"

#include <fcntl.h>
#include <netinet/tcp.h>
#include <sys/epoll.h>
#include <sys/socket.h>
#include <unistd.h>

#include <algorithm>
#include <cerrno>
#include <charconv>
#include <exception>
#include <memory>
#include <stdexcept>
#include <string_view>
#include <system_error>
#include <thread>
#include <utility>

namespace adstorm {
namespace {

using Clock = std::chrono::steady_clock;
using std::chrono::nanoseconds;

[[noreturn]] void fail(const char* what) {
    throw std::system_error(errno, std::generic_category(), what);
}

class Descriptor {
public:
    explicit Descriptor(int number) : number_(number) {}
    ~Descriptor() {
        if (number_ >= 0) {
            close(number_);
        }
    }
    Descriptor(Descriptor&& other) noexcept : number_(std::exchange(other.number_, -1)) {}
    Descriptor& operator=(Descriptor&& other) noexcept {
        std::swap(number_, other.number_);
        return *this;
    }
    Descriptor(const Descriptor&) = delete;
    Descriptor& operator=(const Descriptor&) = delete;

    [[nodiscard]] int get() const { return number_; }

private:
    int number_;
};

Descriptor connect_to(const sockaddr_in& target) {
    Descriptor socket(::socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC, 0));
    if (socket.get() < 0) {
        fail("cannot open a socket");
    }
    if (connect(socket.get(), reinterpret_cast<const sockaddr*>(&target), sizeof(target)) != 0) {
        fail("cannot connect");
    }
    const int on = 1;
    setsockopt(socket.get(), IPPROTO_TCP, TCP_NODELAY, &on, sizeof(on));
    if (fcntl(socket.get(), F_SETFL, O_NONBLOCK) != 0) {
        fail("cannot make a socket non-blocking");
    }
    return socket;
}

bool equal_ignoring_case(std::string_view a, std::string_view b) {
    return std::equal(a.begin(), a.end(), b.begin(), b.end(), [](char x, char y) { return (x | 0x20) == (y | 0x20); });
}

struct AnswerHead {
    int status;
    std::size_t body_bytes;
};

// Reads "HTTP/1.1 200 OK" and Content-Length. The head is complete and ends with an empty line.
AnswerHead parse_head(std::string_view head) {
    if (!head.starts_with("HTTP/1.1 ") || head.size() < 12) {
        throw std::runtime_error("this is not an answer in HTTP/1.1: " + std::string(head.substr(0, 40)));
    }
    AnswerHead answer{.status = 0, .body_bytes = 0};
    std::from_chars(head.data() + 9, head.data() + 12, answer.status);
    if (answer.status < 100 || answer.status > 599) {
        throw std::runtime_error("an answer has the status " + std::string(head.substr(9, 3)));
    }
    bool has_length = answer.status == 204 || answer.status == 304;
    std::size_t line = head.find("\r\n") + 2;
    while (line < head.size()) {
        const std::size_t end = head.find("\r\n", line);
        const std::string_view header = head.substr(line, end - line);
        const std::size_t colon = header.find(':');
        if (colon != std::string_view::npos && equal_ignoring_case(header.substr(0, colon), "content-length")) {
            const std::string_view value =
                header.substr(std::min(header.find_first_not_of(' ', colon + 1), header.size()));
            const auto [stop, error] = std::from_chars(value.data(), value.data() + value.size(), answer.body_bytes);
            has_length = error == std::errc();
        }
        line = end + 2;
    }
    if (!has_length) {
        throw std::runtime_error("an answer without a Content-Length");
    }
    return answer;
}

struct Connection {
    explicit Connection(Descriptor opened) : socket(std::move(opened)) {}

    Descriptor socket;
    const std::string* request = nullptr;  // the one that has no answer yet
    std::size_t sent = 0;
    Clock::time_point due;
    Clock::time_point sent_at;
    std::string received;
    std::size_t body_left = 0;
    int status = 0;
    bool in_body = false;
};

// One thread with its share of the connections and of the rate.
class Sender {
public:
    Sender(const Plan& plan, int connections, nanoseconds interval, Clock::time_point first, Clock::time_point end,
           std::size_t first_request)
        : plan_(plan),
          interval_(interval),
          next_due_(first),
          end_(end),
          next_request_(first_request),
          epoll_(epoll_create1(EPOLL_CLOEXEC)) {
        if (epoll_.get() < 0) {
            fail("cannot open epoll");
        }
        for (int i = 0; i < connections; i++) {
            connections_.push_back(std::make_unique<Connection>(connect_to(plan.target)));
            watch(*connections_.back(), EPOLL_CTL_ADD);
            free_.push_back(connections_.back().get());
        }
    }

    Outcome run() {
        const Clock::time_point give_up = end_ + plan_.patience;
        while (true) {
            const Clock::time_point now = Clock::now();
            send_what_is_due(now);
            const bool more = next_due_ < end_;
            if ((!more && free_.size() == connections_.size()) || now >= give_up) {
                break;
            }
            // With no free connection there is nothing to do before an answer comes, so the next due moment can wait.
            wait_until(more && !free_.empty() ? next_due_ : give_up);
        }
        if (is_open_loop()) {
            // Also those that were due and never got a connection.
            for (; next_due_ < end_; next_due_ += interval_) {
                outcome_.due++;
            }
        }
        return std::move(outcome_);
    }

private:
    [[nodiscard]] bool is_open_loop() const { return interval_.count() > 0; }

    void watch(Connection& connection, int operation) {
        epoll_event event{};
        event.events = EPOLLIN | EPOLLOUT | EPOLLRDHUP | EPOLLET;
        event.data.ptr = &connection;
        if (epoll_ctl(epoll_.get(), operation, connection.socket.get(), &event) != 0) {
            fail("cannot watch a socket");
        }
    }

    void send_what_is_due(Clock::time_point now) {
        while (!free_.empty() && next_due_ < end_ && next_due_ <= now) {
            Connection& connection = *free_.back();
            free_.pop_back();
            connection.request = &plan_.requests[next_request_];
            next_request_ = (next_request_ + 1) % plan_.requests.size();
            connection.sent = 0;
            connection.due = next_due_;
            connection.sent_at = Clock::now();
            outcome_.due++;
            next_due_ = is_open_loop() ? next_due_ + interval_ : connection.sent_at;
            send_rest(connection);
        }
        if (!is_open_loop()) {
            next_due_ = std::max(next_due_, now);
        }
    }

    void wait_until(Clock::time_point moment) {
        const nanoseconds left =
            std::max(nanoseconds(0), std::chrono::duration_cast<nanoseconds>(moment - Clock::now()));
        const timespec timeout{.tv_sec = static_cast<time_t>(left.count() / 1'000'000'000),
                               .tv_nsec = static_cast<long>(left.count() % 1'000'000'000)};
        std::array<epoll_event, 256> events{};
        const int count = epoll_pwait2(epoll_.get(), events.data(), static_cast<int>(events.size()), &timeout, nullptr);
        if (count < 0 && errno != EINTR) {
            fail("cannot wait for answers");
        }
        for (int i = 0; i < count; i++) {
            Connection& connection = *static_cast<Connection*>(events[static_cast<std::size_t>(i)].data.ptr);
            if ((events[static_cast<std::size_t>(i)].events & EPOLLOUT) != 0) {
                send_rest(connection);
            }
            receive(connection);
        }
    }

    void send_rest(Connection& connection) {
        while (connection.request != nullptr && connection.sent < connection.request->size()) {
            const ssize_t sent = send(connection.socket.get(), connection.request->data() + connection.sent,
                                      connection.request->size() - connection.sent, MSG_NOSIGNAL);
            if (sent < 0) {
                if (errno != EAGAIN && errno != EINTR) {
                    replace(connection);
                }
                return;
            }
            connection.sent += static_cast<std::size_t>(sent);
        }
    }

    // Reads until there is nothing left: epoll says it only once that there is something to read.
    void receive(Connection& connection) {
        std::array<char, 16384> buffer;  // NOLINT(cppcoreguidelines-pro-type-member-init): filled by recv
        while (true) {
            const ssize_t received = recv(connection.socket.get(), buffer.data(), buffer.size(), 0);
            if (received > 0) {
                outcome_.bytes += static_cast<std::uint64_t>(received);
                take({buffer.data(), static_cast<std::size_t>(received)}, connection);
                continue;
            }
            if (received < 0 && (errno == EAGAIN || errno == EINTR)) {
                return;
            }
            replace(connection);
            return;
        }
    }

    void take(std::string_view bytes, Connection& connection) {
        if (connection.request == nullptr) {
            throw std::runtime_error("the server sends more than its answer");
        }
        if (!connection.in_body) {
            connection.received.append(bytes);
            const std::size_t end = connection.received.find("\r\n\r\n");
            if (end == std::string::npos) {
                return;
            }
            const AnswerHead head = parse_head(std::string_view(connection.received).substr(0, end + 2));
            connection.status = head.status;
            connection.in_body = true;
            connection.body_left = head.body_bytes;
            bytes = bytes.substr(bytes.size() - (connection.received.size() - (end + 4)));
            connection.received.clear();
        }
        if (bytes.size() > connection.body_left) {
            throw std::runtime_error("the server sends more than its answer");
        }
        connection.body_left -= bytes.size();
        if (connection.body_left == 0) {
            finish(connection);
        }
    }

    void finish(Connection& connection) {
        const Clock::time_point now = Clock::now();
        outcome_.answered++;
        outcome_.by_class[static_cast<std::size_t>(connection.status / 100)]++;
        outcome_.since_due.add(std::chrono::duration_cast<nanoseconds>(now - connection.due).count());
        outcome_.since_sent.add(std::chrono::duration_cast<nanoseconds>(now - connection.sent_at).count());
        connection.request = nullptr;
        connection.in_body = false;
        free_.push_back(&connection);
    }

    // The server has closed the connection. A request that was waiting on it is lost; an idle connection is no error.
    void replace(Connection& connection) {
        if (connection.request != nullptr) {
            outcome_.connection_errors++;
            connection.request = nullptr;
            free_.push_back(&connection);
        }
        connection.received.clear();
        connection.in_body = false;
        connection.socket = connect_to(plan_.target);
        watch(connection, EPOLL_CTL_ADD);
    }

    const Plan& plan_;
    nanoseconds interval_;
    Clock::time_point next_due_;
    Clock::time_point end_;
    std::size_t next_request_;
    Descriptor epoll_;
    std::vector<std::unique_ptr<Connection>> connections_;
    std::vector<Connection*> free_;
    Outcome outcome_;
};

}  // namespace

void Outcome::add(const Outcome& other) {
    since_due.add(other.since_due);
    since_sent.add(other.since_sent);
    due += other.due;
    answered += other.answered;
    connection_errors += other.connection_errors;
    bytes += other.bytes;
    for (std::size_t i = 0; i < by_class.size(); i++) {
        by_class[i] += other.by_class[i];
    }
}

Outcome run(const Plan& plan) {
    if (plan.requests.empty() || plan.threads < 1 || plan.connections < plan.threads) {
        throw std::invalid_argument("a plan needs a request, a thread and a connection for each thread");
    }
    const auto threads = static_cast<std::size_t>(plan.threads);
    // All threads together keep the rate: each sends every n-th request, and they start one after another.
    const nanoseconds gap(plan.rate > 0 ? static_cast<std::int64_t>(1e9 / plan.rate) : 0);
    std::vector<Outcome> outcomes(threads);
    std::vector<std::exception_ptr> errors(threads);
    std::vector<std::unique_ptr<Sender>> senders;
    const Clock::time_point start = Clock::now() + std::chrono::milliseconds(200);
    for (std::size_t i = 0; i < threads; i++) {
        const int share = plan.connections / plan.threads + (static_cast<int>(i) < plan.connections % plan.threads);
        senders.push_back(std::make_unique<Sender>(plan, share, gap * plan.threads, start + gap * i,
                                                   start + plan.duration, i * plan.requests.size() / threads));
    }
    {
        std::vector<std::jthread> running;
        for (std::size_t i = 0; i < threads; i++) {
            running.emplace_back([&, i] {
                try {
                    std::this_thread::sleep_until(start);
                    outcomes[i] = senders[i]->run();
                } catch (...) {
                    errors[i] = std::current_exception();
                }
            });
        }
    }
    Outcome total;
    for (std::size_t i = 0; i < threads; i++) {
        if (errors[i]) {
            std::rethrow_exception(errors[i]);
        }
        total.add(outcomes[i]);
    }
    total.elapsed = plan.duration;
    return total;
}

}  // namespace adstorm
