#include "training.hpp"

#include <algorithm>
#include <numeric>
#include <random>
#include <stdexcept>
#include <string>
#include <unordered_map>
#include <vector>

namespace adtrain {
namespace {

// With fewer clicks the measure is mostly chance.
constexpr std::ptrdiff_t kFewestClicks = 100;

struct Tally {
    double views = 0;
    double clicks = 0;
};

std::ptrdiff_t clicks_in(std::span<const Sample> samples) {
    return std::count_if(samples.begin(), samples.end(), [](const Sample& sample) { return sample.clicked; });
}

template <class Predict>
Metrics measure_with(std::span<const Sample> samples, Predict predict) {
    std::vector<Guess> guesses;
    guesses.reserve(samples.size());
    for (const Sample& sample : samples) {
        guesses.push_back({predict(sample), sample.clicked});
    }
    return measure(std::move(guesses));
}

}  // namespace

Ftrl learn(const Settings& settings, std::span<const Sample> samples) {
    std::vector<std::size_t> order(samples.size());
    std::iota(order.begin(), order.end(), std::size_t{0});
    // The same rows have to give the same file, so this is not seeded by chance.
    std::shuffle(order.begin(), order.end(), std::mt19937_64(1));  // NOLINT(cert-msc32-c,cert-msc51-cpp)
    // One view more of each kind, so that the rate is never 0 or 1.
    const double rate = static_cast<double>(clicks_in(samples) + 1) / static_cast<double>(samples.size() + 2);
    Ftrl model(settings, rate);
    for (const std::size_t i : order) {
        model.learn(samples[i]);
    }
    return model;
}

Report try_out(const Settings& settings, std::span<const Sample> samples, double held_out_share) {
    const auto held_out = static_cast<std::size_t>(static_cast<double>(samples.size()) * held_out_share);
    const std::span<const Sample> past = samples.first(samples.size() - held_out);
    const std::span<const Sample> future = samples.last(held_out);
    for (const std::span<const Sample> part : {past, future}) {
        const std::ptrdiff_t clicks = clicks_in(part);
        if (clicks < kFewestClicks || clicks == std::ssize(part)) {
            throw std::runtime_error("only " + std::to_string(clicks) + " clicks in " + std::to_string(part.size()) +
                                     " views to " + (part.data() == past.data() ? "learn from" : "measure with") +
                                     "; that says nothing, at least " + std::to_string(kFewestClicks) + " are needed");
        }
    }

    std::unordered_map<std::uint32_t, Tally> campaigns;
    for (const Sample& sample : past) {
        Tally& tally = campaigns[sample.campaign];
        tally.views += 1;
        tally.clicks += sample.clicked ? 1 : 0;
    }
    const double rate = static_cast<double>(clicks_in(past)) / static_cast<double>(past.size());
    constexpr double kPriorViews = 200;
    const Ftrl model = learn(settings, past);

    return {
        .learned = past.size(),
        .held_out = future.size(),
        .same_for_all = measure_with(future, [rate](const Sample&) { return rate; }),
        .per_campaign = measure_with(future,
                                     [&](const Sample& sample) {
                                         const Tally tally = campaigns[sample.campaign];
                                         return (tally.clicks + rate * kPriorViews) / (tally.views + kPriorViews);
                                     }),
        .model = measure_with(future, [&model](const Sample& sample) { return model.predict(sample); }),
    };
}

}  // namespace adtrain
