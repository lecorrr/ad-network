// Logistic regression that learns from one view at a time: FTRL-Proximal, from McMahan et al., "Ad Click Prediction: a
// View from the Trenches" (2013). Every weight has its own learning rate, which falls with the evidence it has seen.
#pragma once

#include <array>
#include <cstdint>
#include <vector>

#include "samples.hpp"

namespace adtrain {

struct Settings {
    int shared_bits = 12;
    int campaign_bits = 16;
    int pair_bits = 20;
    double alpha = 0.05;
    double beta = 1;
    double l1 = 0;
    double l2 = 1;
    // No weight of a campaign's pairs may be further from 0 than this. The auction can stop looking early only because
    // it knows how much a request can change a campaign's strength at most.
    double pair_limit = 0.25;
};

class Ftrl {
public:
    // average: the click rate that the model starts with, so that its weights only have to learn who differs from it.
    // Otherwise each of them takes up a part of the average, and a campaign that the model has never seen looks almost
    // twice as good as it is.
    explicit Ftrl(const Settings& settings, double average = 0.5);

    // The chance of a click, without learning anything.
    [[nodiscard]] double predict(const Sample& sample) const;

    void learn(const Sample& sample);

    [[nodiscard]] const Settings& settings() const { return settings_; }
    [[nodiscard]] double bias() const;
    // The three tables one after another, as the model file has them.
    [[nodiscard]] std::vector<float> weights() const;

private:
    struct Cell {
        double z = 0;
        double n = 0;  // sum of the squared gradients. A float would stop growing after some million views
    };
    // The bias, four weights of the request, one of the campaign and four of its pairs.
    static constexpr std::size_t kFeatures = 10;
    static constexpr std::size_t kFirstPair = 6;
    using Places = std::array<std::size_t, kFeatures>;

    [[nodiscard]] Places places(const Sample& sample) const;
    [[nodiscard]] double weight(std::size_t place) const;

    Settings settings_;
    double start_;  // the average as a logit
    std::size_t campaigns_at_;
    std::size_t pairs_at_;
    std::vector<Cell> cells_;  // the bias comes first, then the tables
};

}  // namespace adtrain
