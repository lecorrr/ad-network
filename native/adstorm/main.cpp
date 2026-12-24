// adstorm: sends requests to an ad server at a fixed rate and prints how long the answers took.
#include <arpa/inet.h>

#include <cstdio>
#include <exception>
#include <fstream>
#include <stdexcept>
#include <string>
#include <vector>

#include "../common/arguments.hpp"
#include "storm.hpp"

namespace {

constexpr const char* kUsage = R"(usage: adstorm --requests FILE [options]

  --requests FILE       one request per line: a path, and after each tab a header, for example
                        /v1/ad?slot=1<TAB>X-Country: UA
  --target 127.0.0.1:8080
  --rate 1000           requests per second. Times are measured from the moment a request was due, whether or not
                        the server was ready for it. 0 sends as fast as answers come and finds the highest rate
  --seconds 10          how long to send
  --connections 64      connections that stay open
  --threads 1
  --format text         text, or json for one line of JSON

exit code: 0 done, 1 an error, 2 a wrong option
)";

sockaddr_in parse_target(const std::string& target) {
    sockaddr_in address{};
    address.sin_family = AF_INET;
    const std::size_t colon = target.rfind(':');
    int port = 0;
    if (colon != std::string::npos) {
        std::from_chars(target.data() + colon + 1, target.data() + target.size(), port);
    }
    if (port < 1 || port > 65535 || inet_pton(AF_INET, target.substr(0, colon).c_str(), &address.sin_addr) != 1) {
        throw adnet::UsageError("--target is an IPv4 address and a port, not " + target);
    }
    address.sin_port = htons(static_cast<std::uint16_t>(port));
    return address;
}

std::vector<std::string> read_requests(const std::string& path, const std::string& host) {
    std::ifstream file(path);
    if (!file) {
        throw std::runtime_error("cannot open " + path);
    }
    std::vector<std::string> requests;
    std::string line;
    while (std::getline(file, line)) {
        if (line.empty()) {
            continue;
        }
        if (line.front() != '/') {
            throw std::runtime_error("line " + std::to_string(requests.size() + 1) + " of " + path +
                                     " does not start with a path");
        }
        const std::size_t end = std::min(line.find('\t'), line.size());
        std::string request = "GET " + line.substr(0, end) + " HTTP/1.1\r\nHost: " + host + "\r\n";
        for (std::size_t at = end; at < line.size();) {
            const std::size_t next = std::min(line.find('\t', at + 1), line.size());
            request += line.substr(at + 1, next - at - 1) + "\r\n";
            at = next;
        }
        requests.push_back(request + "\r\n");
    }
    if (requests.empty()) {
        throw std::runtime_error(path + " has no requests");
    }
    return requests;
}

double millis(std::int64_t nanos) {
    return static_cast<double>(nanos) / 1e6;
}

void print_times(const char* name, const adstorm::Histogram& times, const char* meaning) {
    std::printf("%-12s p50 %8.3f  p90 %8.3f  p99 %8.3f  p99.9 %8.3f  max %8.3f  ms %s\n", name,
                millis(times.at_share(0.5)), millis(times.at_share(0.9)), millis(times.at_share(0.99)),
                millis(times.at_share(0.999)), millis(times.max()), meaning);
}

void print_json(const adstorm::Outcome& outcome, double per_second) {
    std::printf(
        "{\"due\":%llu,\"answered\":%llu,\"per_second\":%.1f,\"connection_errors\":%llu,\"status_2xx\":%llu,"
        "\"status_3xx\":%llu,\"status_4xx\":%llu,\"status_5xx\":%llu,"
        "\"p50_ms\":%.3f,\"p90_ms\":%.3f,\"p99_ms\":%.3f,\"p999_ms\":%.3f,\"max_ms\":%.3f}\n",
        static_cast<unsigned long long>(outcome.due), static_cast<unsigned long long>(outcome.answered), per_second,
        static_cast<unsigned long long>(outcome.connection_errors),
        static_cast<unsigned long long>(outcome.by_class[2]), static_cast<unsigned long long>(outcome.by_class[3]),
        static_cast<unsigned long long>(outcome.by_class[4]), static_cast<unsigned long long>(outcome.by_class[5]),
        millis(outcome.since_due.at_share(0.5)), millis(outcome.since_due.at_share(0.9)),
        millis(outcome.since_due.at_share(0.99)), millis(outcome.since_due.at_share(0.999)),
        millis(outcome.since_due.max()));
}

int run(const std::vector<std::string>& words) {
    adnet::Arguments arguments(words);
    const std::string requests = arguments.text("requests");
    const std::string target = arguments.text("target", "127.0.0.1:8080");
    const std::string format = arguments.text("format", "text");
    adstorm::Plan plan;
    plan.target = parse_target(target);
    plan.rate = arguments.number("rate", 1000, 0, 10'000'000);
    plan.duration =
        std::chrono::nanoseconds(static_cast<std::int64_t>(arguments.number("seconds", 10, 0.1, 86400) * 1e9));
    plan.threads = arguments.whole_number("threads", 1, 1, 256);
    plan.connections = arguments.whole_number("connections", 64, plan.threads, 60'000);
    arguments.refuse_unknown();
    if (format != "text" && format != "json") {
        throw adnet::UsageError("--format is text or json, not " + format);
    }
    plan.requests = read_requests(requests, target);

    const adstorm::Outcome outcome = adstorm::run(plan);
    const double seconds = std::chrono::duration<double>(outcome.elapsed).count();
    const double per_second = static_cast<double>(outcome.answered) / seconds;
    if (format == "json") {
        print_json(outcome, per_second);
        return 0;
    }
    std::printf("adstorm %s: %s for %.0f s over %d connections, %d threads\n", ADNET_VERSION, target.c_str(), seconds,
                plan.connections, plan.threads);
    std::printf("%-12s %llu of %llu requests, %.0f per second, %llu connections lost with a request on them\n",
                "answered", static_cast<unsigned long long>(outcome.answered),
                static_cast<unsigned long long>(outcome.due), per_second,
                static_cast<unsigned long long>(outcome.connection_errors));
    std::printf(
        "%-12s 2xx %llu  3xx %llu  4xx %llu  5xx %llu\n", "status",
        static_cast<unsigned long long>(outcome.by_class[2]), static_cast<unsigned long long>(outcome.by_class[3]),
        static_cast<unsigned long long>(outcome.by_class[4]), static_cast<unsigned long long>(outcome.by_class[5]));
    if (plan.rate > 0) {
        print_times("since due", outcome.since_due, "- what a visitor waits");
    }
    print_times("since sent", outcome.since_sent, "- what a tool that waits for each answer would say");
    return 0;
}

}  // namespace

int main(int argc, char** argv) {
    try {
        const std::vector<std::string> words(argv + 1, argv + argc);
        if (words.empty() || words.front() == "--help") {
            std::fputs(kUsage, stdout);
            return words.empty() ? 2 : 0;
        }
        return run(words);
    } catch (const adnet::UsageError& error) {
        std::fprintf(stderr, "adstorm: %s\n\n%s", error.what(), kUsage);
        return 2;
    } catch (const std::exception& error) {
        std::fprintf(stderr, "adstorm: %s\n", error.what());
        return 1;
    }
}
