#include "samples.hpp"

#include <array>
#include <bit>
#include <cstring>
#include <stdexcept>
#include <string>

#include "adscore/features.hpp"

namespace adtrain {
namespace {

static_assert(std::endian::native == std::endian::little,
              "the rows and the model file are read and written as they are");

template <class T>
T take(const char*& at) {
    T value;
    std::memcpy(&value, at, sizeof(T));
    at += sizeof(T);
    return value;
}

Sample parse(const char* row, std::size_t number) {
    Sample sample;
    sample.time_ms = take<std::int64_t>(row);
    sample.campaign = take<std::uint32_t>(row);
    sample.slot = take<std::uint32_t>(row);
    const char first = take<char>(row);
    const char second = take<char>(row);
    sample.country = adscore::country_code(first, second);
    sample.device = take<std::uint8_t>(row);
    sample.keyword = take<std::uint64_t>(row);
    const auto clicked = take<std::uint8_t>(row);
    if (sample.device > 2 || clicked > 1) {
        throw std::runtime_error("row " + std::to_string(number) + " has the device " + std::to_string(sample.device) +
                                 " and " + std::to_string(clicked) + " for clicked; are these the right columns?");
    }
    sample.clicked = clicked == 1;
    return sample;
}

}  // namespace

std::vector<Sample> read_samples(std::istream& in) {
    std::vector<Sample> samples;
    std::array<char, kRowBytes * 4096> buffer{};
    while (in) {
        in.read(buffer.data(), buffer.size());
        const auto bytes = static_cast<std::size_t>(in.gcount());
        for (std::size_t at = 0; at + kRowBytes <= bytes; at += kRowBytes) {
            const Sample sample = parse(buffer.data() + at, samples.size() + 1);
            if (!samples.empty() && sample.time_ms < samples.back().time_ms) {
                throw std::runtime_error("row " + std::to_string(samples.size() + 1) +
                                         " is older than the one before; the rows have to come in the order of time");
            }
            samples.push_back(sample);
        }
        if (bytes % kRowBytes != 0) {
            throw std::runtime_error("the last row is cut: " + std::to_string(bytes % kRowBytes) + " of " +
                                     std::to_string(kRowBytes) + " bytes");
        }
    }
    if (in.bad()) {
        throw std::runtime_error("the rows cannot be read to their end");
    }
    return samples;
}

}  // namespace adtrain
