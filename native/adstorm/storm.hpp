// Sends requests at a fixed rate and measures how long the answers take.
//
// A tool that sends the next request when the answer to the last one has come measures too little: while the server
// stands still, it sends nothing, so one long pause counts as one slow request per connection. Visitors do not wait for
// each other. Here every request has a moment when it is due, whatever the server does, and its time runs from that
// moment on, also while it waits for a free connection.
#pragma once

#include <netinet/in.h>

#include <array>
#include <chrono>
#include <cstdint>
#include <string>
#include <vector>

#include "histogram.hpp"

namespace adstorm {

struct Plan {
    sockaddr_in target{};
    // Requests per second over all threads. 0 sends each request as soon as a connection is free: that finds out how
    // many answers a server can give, and says nothing about how long they take.
    double rate = 0;
    std::chrono::nanoseconds duration{};
    int connections = 1;
    int threads = 1;
    // Whole HTTP requests. They are sent in turn, again and again.
    std::vector<std::string> requests;
    // How long to wait for late answers when the time is over.
    std::chrono::nanoseconds patience = std::chrono::seconds(10);
};

struct Outcome {
    Histogram since_due;
    // What a tool that waits for each answer would have measured. The difference to since_due is what it would not see.
    Histogram since_sent;
    std::uint64_t due = 0;
    std::uint64_t answered = 0;
    std::uint64_t connection_errors = 0;
    std::uint64_t bytes = 0;
    std::array<std::uint64_t, 6> by_class{};  // 2 for the answers from 200 to 299
    std::chrono::nanoseconds elapsed{};

    void add(const Outcome& other);
};

// Throws std::system_error if the server cannot be reached at all, std::runtime_error if it does not answer in HTTP/1.1
// with a Content-Length.
Outcome run(const Plan& plan);

}  // namespace adstorm
