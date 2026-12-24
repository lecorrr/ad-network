// Trains a model and says whether it is worth using.
#pragma once

#include <cstddef>
#include <span>

#include "ftrl.hpp"
#include "metrics.hpp"
#include "samples.hpp"

namespace adtrain {

// Learns from every view once, in a mixed order that is the same in every run.
//
// In the order of time a model comes out worse. The weight of an hour then takes up whatever else was still changing in
// that hour, and gives it back a day later: over six simulated worlds such models expected 6 to 15% too few clicks, and
// mixed ones were off by 0 to 4%.
Ftrl learn(const Settings& settings, std::span<const Sample> samples);

struct Report {
    std::size_t learned;
    std::size_t held_out;
    // All three on the views that were held out.
    Metrics same_for_all;  // every ad gets the click rate of the views before
    Metrics per_campaign;  // every campaign gets its own click rate, pulled towards the common one
    Metrics model;

    // A model that is no better than counting clicks per campaign is not worth its risk.
    [[nodiscard]] bool is_useful() const { return model.log_loss < per_campaign.log_loss; }
};

// Learns from the first views and measures on the last share of them. The views come in the order of time, so this is
// about what a model is for: views that have not happened yet.
//
// Throws std::runtime_error if there are too few clicks to measure anything.
Report try_out(const Settings& settings, std::span<const Sample> samples, double held_out_share);

}  // namespace adtrain
