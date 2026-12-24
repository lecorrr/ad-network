#include "histogram.hpp"

#include <algorithm>
#include <bit>
#include <cmath>

namespace adstorm {

Histogram::Histogram() : buckets_(static_cast<std::size_t>(64 - kStepBits) << kStepBits) {}

// Values below 256 have a bucket each. Above, the bucket is the power of two and the next seven bits.
std::size_t Histogram::bucket_of(std::int64_t nanos) {
    const auto value = static_cast<std::uint64_t>(nanos);
    const int power = std::max(0, static_cast<int>(std::bit_width(value)) - (kStepBits + 1));
    return (static_cast<std::size_t>(power) << kStepBits) + static_cast<std::size_t>(value >> power);
}

std::int64_t Histogram::highest_in(std::size_t bucket) {
    if (bucket < (std::size_t{2} << kStepBits)) {
        return static_cast<std::int64_t>(bucket);
    }
    const std::size_t power = (bucket >> kStepBits) - 1;
    const std::uint64_t step = bucket - (power << kStepBits);
    return static_cast<std::int64_t>(((step + 1) << power) - 1);
}

void Histogram::add(std::int64_t nanos) {
    nanos = std::max<std::int64_t>(nanos, 0);
    buckets_[bucket_of(nanos)]++;
    count_++;
    max_ = std::max(max_, nanos);
}

void Histogram::add(const Histogram& other) {
    for (std::size_t i = 0; i < buckets_.size(); i++) {
        buckets_[i] += other.buckets_[i];
    }
    count_ += other.count_;
    max_ = std::max(max_, other.max_);
}

std::int64_t Histogram::at_share(double share) const {
    const auto wanted = static_cast<std::uint64_t>(std::ceil(static_cast<double>(count_) * share));
    std::uint64_t seen = 0;
    for (std::size_t i = 0; i < buckets_.size(); i++) {
        seen += buckets_[i];
        if (seen >= std::max<std::uint64_t>(wanted, 1)) {
            return std::min(highest_in(i), max_);
        }
    }
    return 0;
}

}  // namespace adstorm
