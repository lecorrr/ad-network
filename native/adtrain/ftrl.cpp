#include "ftrl.hpp"

#include <algorithm>
#include <cmath>

#include "adscore/features.hpp"

namespace adtrain {
namespace {

constexpr std::size_t size_of(int bits) {
    return std::size_t{1} << bits;
}

double sigmoid(double logit) {
    return 1 / (1 + std::exp(-logit));
}

}  // namespace

Ftrl::Ftrl(const Settings& settings, double average)
    : settings_(settings),
      start_(std::log(average / (1 - average))),
      campaigns_at_(1 + size_of(settings.shared_bits)),
      pairs_at_(campaigns_at_ + size_of(settings.campaign_bits)),
      cells_(pairs_at_ + size_of(settings.pair_bits)) {}

Ftrl::Places Ftrl::places(const Sample& sample) const {
    using namespace adscore;
    constexpr std::int64_t kHourMs = 3'600'000;
    const auto hour = static_cast<std::uint32_t>(sample.time_ms / kHourMs % 24);
    const std::uint32_t slot = key(kSlot, sample.slot);
    const std::uint32_t country = key(kCountry, sample.country);
    const std::uint32_t device = key(kDevice, sample.device);
    const auto shared = [this](std::uint32_t key) { return 1 + (key & (size_of(settings_.shared_bits) - 1)); };
    const auto pair = [this, &sample](std::uint32_t key) {
        return pairs_at_ + (cross(sample.campaign, key) & (size_of(settings_.pair_bits) - 1));
    };
    return {0,
            shared(slot),
            shared(country),
            shared(device),
            shared(key(kHour, hour)),
            campaigns_at_ + (mix(sample.campaign) & (size_of(settings_.campaign_bits) - 1)),
            pair(slot),
            pair(country),
            pair(device),
            pair(keyword_key(sample.keyword))};
}

double Ftrl::weight(std::size_t place) const {
    const Cell& cell = cells_[place];
    if (std::abs(cell.z) <= settings_.l1) {
        return 0;
    }
    const double pull = cell.z - std::copysign(settings_.l1, cell.z);
    const double best = -pull / ((settings_.beta + std::sqrt(cell.n)) / settings_.alpha + settings_.l2);
    // What is minimized for a weight is a parabola. So within a limit its lowest point is the nearest one to the best,
    // and the limit is a part of the training and not something done to the weights afterwards.
    return place < pairs_at_ ? best : std::clamp(best, -settings_.pair_limit, settings_.pair_limit);
}

double Ftrl::predict(const Sample& sample) const {
    double logit = start_;
    for (const std::size_t place : places(sample)) {
        logit += weight(place);
    }
    return sigmoid(logit);
}

void Ftrl::learn(const Sample& sample) {
    const Places places = this->places(sample);
    std::array<double, kFeatures> weights{};
    double logit = start_;
    for (std::size_t i = 0; i < kFeatures; i++) {
        weights[i] = weight(places[i]);
        logit += weights[i];
    }
    const double gradient = sigmoid(logit) - (sample.clicked ? 1 : 0);
    for (std::size_t i = 0; i < kFeatures; i++) {
        Cell& cell = cells_[places[i]];
        const double n = cell.n + gradient * gradient;
        const double sigma = (std::sqrt(n) - std::sqrt(cell.n)) / settings_.alpha;
        cell.z += gradient - sigma * weights[i];
        cell.n = n;
    }
}

double Ftrl::bias() const {
    return start_ + weight(0);
}

std::vector<float> Ftrl::weights() const {
    std::vector<float> weights(cells_.size() - 1);
    for (std::size_t i = 0; i < weights.size(); i++) {
        weights[i] = static_cast<float>(weight(i + 1));
    }
    return weights;
}

}  // namespace adtrain
