#include "training.hpp"

#include <gtest/gtest.h>
#include <unistd.h>

#include <cmath>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <random>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>

#include "adscore/adscore.h"
#include "adscore/features.hpp"
#include "model_file.hpp"

namespace adtrain {
namespace {

double sigmoid(double logit) {
    return 1 / (1 + std::exp(-logit));
}

// Views of a small world: campaigns differ, slots differ, and campaign 3 does well on phones and nowhere else.
std::vector<Sample> views(int count, unsigned seed) {
    std::mt19937 random(seed);
    std::uniform_real_distribution<double> chance;
    const auto below = [&random](std::uint32_t limit) { return static_cast<std::uint32_t>(random() % limit); };
    std::vector<Sample> samples;
    for (int i = 0; i < count; i++) {
        Sample sample;
        sample.time_ms = 1'700'000'000'000 + i * 1000LL;
        sample.campaign = 1 + below(8);
        sample.slot = 1 + below(5);
        sample.country = below(4);
        sample.device = below(3);
        sample.keyword = below(6);
        const double logit = -3 + 0.25 * static_cast<double>(sample.campaign % 4) -
                             0.2 * static_cast<double>(sample.slot) +
                             (sample.campaign == 3 && sample.device == 1 ? 1.0 : 0.0);
        sample.clicked = chance(random) < sigmoid(logit);
        samples.push_back(sample);
    }
    return samples;
}

std::string row(std::int64_t time, std::uint8_t device, std::uint8_t clicked) {
    std::string bytes(kRowBytes, '\0');
    const std::uint32_t campaign = 77;
    const std::uint32_t slot = 5;
    const std::uint64_t keyword = 0x1122334455667788;
    std::memcpy(bytes.data(), &time, 8);
    std::memcpy(bytes.data() + 8, &campaign, 4);
    std::memcpy(bytes.data() + 12, &slot, 4);
    std::memcpy(bytes.data() + 16, "UA", 2);
    std::memcpy(bytes.data() + 18, &device, 1);
    std::memcpy(bytes.data() + 19, &keyword, 8);
    std::memcpy(bytes.data() + 27, &clicked, 1);
    return bytes;
}

TEST(Samples, AreReadAsClickHouseWritesThem) {
    std::istringstream in(row(1000, 1, 0) + row(1000, 2, 1));

    const std::vector<Sample> samples = read_samples(in);

    ASSERT_EQ(samples.size(), 2U);
    EXPECT_EQ(samples[1].time_ms, 1000);
    EXPECT_EQ(samples[1].campaign, 77U);
    EXPECT_EQ(samples[1].slot, 5U);
    EXPECT_EQ(samples[1].country, adscore::country_code('U', 'A'));
    EXPECT_EQ(samples[1].device, 2U);
    EXPECT_EQ(samples[1].keyword, 0x1122334455667788U);
    EXPECT_FALSE(samples[0].clicked);
    EXPECT_TRUE(samples[1].clicked);
}

TEST(Samples, AreReadInAnyNumber) {
    std::string bytes;
    for (int i = 0; i < 10'000; i++) {
        bytes += row(i, 0, 0);
    }
    std::istringstream in(bytes);
    EXPECT_EQ(read_samples(in).size(), 10'000U);
}

TEST(Samples, AreRefusedIfTheyAreDamaged) {
    std::istringstream cut(row(1, 0, 0) + row(2, 0, 0).substr(0, 20));
    EXPECT_THROW(read_samples(cut), std::runtime_error);
    std::istringstream unordered(row(2, 0, 0) + row(1, 0, 0));
    EXPECT_THROW(read_samples(unordered), std::runtime_error);
    std::istringstream other_device(row(1, 3, 0));
    EXPECT_THROW(read_samples(other_device), std::runtime_error);
    std::istringstream other_columns(row(1, 0, 2));
    EXPECT_THROW(read_samples(other_columns), std::runtime_error);
}

TEST(Metrics, AreWhatPaperAndPencilSay) {
    const Metrics metrics = measure({{0.8, true}, {0.4, false}, {0.4, true}, {0.1, false}});

    EXPECT_NEAR(metrics.log_loss, -(std::log(0.8) + std::log(0.6) + std::log(0.4) + std::log(0.9)) / 4, 1e-12);
    // Of the four pairs of a click and a view without one, three are in the right order and one is even.
    EXPECT_NEAR(metrics.auc, 3.5 / 4, 1e-12);
    EXPECT_NEAR(metrics.calibration, 1.7 / 2, 1e-12);
}

TEST(Ftrl, StartsWithTheAverage) {
    const Ftrl model(Settings{}, 0.02);
    EXPECT_NEAR(model.predict(views(1, 1).front()), 0.02, 1e-12);
    EXPECT_NEAR(sigmoid(model.bias()), 0.02, 1e-12);
}

// Five steps with one weight, against the formula of the paper written out by hand.
TEST(Ftrl, TakesTheStepsOfThePaper) {
    // With tables of one cell each, a view has the bias, the cell of the request four times, one of the campaign and
    // the cell of the pairs four times. The limit of 0 for pairs leaves the first two and the bias.
    Settings settings;
    settings.shared_bits = settings.campaign_bits = settings.pair_bits = 0;
    settings.pair_limit = 0;
    settings.alpha = 0.3;
    settings.l1 = 0.01;
    settings.l2 = 0.5;
    Ftrl model(settings);
    double z = 0;
    double n = 0;
    double w = 0;
    double shared_z = 0;
    double shared_n = 0;
    double shared_w = 0;
    const auto solve = [&settings](double sum, double squares) {
        return std::abs(sum) <= settings.l1 ? 0.0
                                            : -(sum - (sum > 0 ? settings.l1 : -settings.l1)) /
                                                  ((settings.beta + std::sqrt(squares)) / settings.alpha + settings.l2);
    };
    Sample sample;
    for (int step = 0; step < 5; step++) {
        sample.clicked = step == 2;
        // The bias and the campaign see the same gradients, so they have the same weight.
        const double p = sigmoid(2 * w + 4 * shared_w);
        EXPECT_NEAR(model.predict(sample), p, 1e-12) << "step " << step;
        model.learn(sample);
        const double g = p - (sample.clicked ? 1 : 0);
        z += g - (std::sqrt(n + g * g) - std::sqrt(n)) / settings.alpha * w;
        n += g * g;
        for (int i = 0; i < 4; i++) {
            shared_z += g - (std::sqrt(shared_n + g * g) - std::sqrt(shared_n)) / settings.alpha * shared_w;
            shared_n += g * g;
        }
        w = solve(z, n);
        shared_w = solve(shared_z, shared_n);
    }
}

TEST(Ftrl, KeepsPairsWithinTheirLimit) {
    Settings settings;
    settings.pair_limit = 0.1;
    Ftrl model(settings);
    for (const Sample& sample : views(30'000, 5)) {
        model.learn(sample);
    }
    const std::vector<float> weights = model.weights();
    const std::size_t pairs_at = (1U << 12) + (1U << 16);
    int at_limit = 0;
    for (std::size_t i = pairs_at; i < weights.size(); i++) {
        EXPECT_LE(std::abs(weights[i]), 0.1F);
        at_limit += std::abs(weights[i]) == 0.1F ? 1 : 0;
    }
    EXPECT_GT(at_limit, 0) << "a limit that is never reached proves nothing";
}

// Three worlds, because one result can be luck.
TEST(Training, BeatsCountingClicksWhereThereIsMoreToLearn) {
    for (const unsigned seed : {1U, 2U, 3U}) {
        Settings settings;
        settings.pair_limit = 1;

        const Report report = try_out(settings, views(200'000, seed), 0.2);

        EXPECT_EQ(report.learned, 160'000U);
        EXPECT_EQ(report.held_out, 40'000U);
        EXPECT_LT(report.per_campaign.log_loss, report.same_for_all.log_loss) << seed;
        EXPECT_LT(report.model.log_loss, report.per_campaign.log_loss) << seed;
        EXPECT_TRUE(report.is_useful()) << seed;
        EXPECT_GT(report.model.auc, report.per_campaign.auc) << seed;
        EXPECT_NEAR(report.model.calibration, 1, 0.08) << seed;
    }
}

TEST(Training, SaysWhenNothingCanBeLearned) {
    // Clicks by chance alone: a model can only be worse than a mean.
    std::mt19937 random(9);
    std::vector<Sample> noise = views(60'000, 9);
    for (Sample& sample : noise) {
        sample.clicked = random() % 50 == 0;
    }
    EXPECT_FALSE(try_out(Settings{}, noise, 0.3).is_useful());

    std::vector<Sample> no_clicks = views(1000, 9);
    for (Sample& sample : no_clicks) {
        sample.clicked = false;
    }
    EXPECT_THROW(try_out(Settings{}, no_clicks, 0.2), std::runtime_error);
}

TEST(Training, GivesTheSameFileForTheSameViews) {
    const std::vector<Sample> samples = views(20'000, 4);
    EXPECT_EQ(model_bytes(learn(Settings{}, samples), 1, 2), model_bytes(learn(Settings{}, samples), 1, 2));
}

// The tests above run on views of two days, where a model that learned in the order of time expected 15% too few
// clicks.
TEST(Training, DoesNotLetTheHourOfTheDayTakeUpWhatChangesWithTime) {
    std::vector<Sample> samples = views(100'000, 12);
    for (std::size_t i = 0; i < samples.size(); i++) {
        samples[i].time_ms = 1'700'000'000'000 + static_cast<std::int64_t>(i) * 1700;
    }
    const Ftrl model = learn(Settings{}, samples);
    double most = -10;
    double least = 10;
    for (int hour = 0; hour < 24; hour++) {
        Sample sample = samples.front();
        sample.time_ms += hour * 3'600'000LL;
        const double chance = model.predict(sample);
        const double logit = std::log(chance / (1 - chance));
        most = std::max(most, logit);
        least = std::min(least, logit);
    }
    // The hour has no effect in this world. The hours still come out 0.2 apart by chance, and learned in the order of
    // time 0.6 to 0.7 apart.
    EXPECT_LT(most - least, 0.4);
}

// The weights of a campaign are 0 until it has been seen. If they had to carry a part of the average, a new campaign
// would look better than all the others and take their place.
TEST(Training, ExpectsOfANewCampaignWhatTheOthersAchieveOnAverage) {
    for (const unsigned seed : {1U, 2U, 3U}) {
        const std::vector<Sample> samples = views(30'000, seed);
        const Ftrl model = learn(Settings{}, samples);
        double clicks = 0;
        double expected = 0;
        for (Sample sample : samples) {
            clicks += sample.clicked ? 1 : 0;
            sample.campaign = 99;
            expected += model.predict(sample);
        }
        // Here it is 1.1. A model that does not start with the average is at 1.7 to 1.9.
        EXPECT_NEAR(expected / clicks, 1, 0.2) << seed;
    }
}

TEST(ModelFile, HasTheChecksumThatJavaKnows) {
    const std::string text = "123456789";
    const auto bytes = std::as_bytes(std::span(text));
    EXPECT_EQ(crc32c(bytes), 0xE3069283U);
    EXPECT_EQ(crc32c(bytes.subspan(4), crc32c(bytes.first(4))), 0xE3069283U);
}

// Trainer and scorer meet here: what is in the file, scored by the library, is what the model predicts.
TEST(ModelFile, GivesTheScorerTheSameChancesAsTheTrainer) {
    Settings settings;
    settings.shared_bits = 8;
    settings.campaign_bits = 6;
    settings.pair_bits = 10;
    Ftrl model(settings);
    const std::vector<Sample> samples = views(30'000, 6);
    for (const Sample& sample : samples) {
        model.learn(sample);
    }
    const std::vector<std::byte> bytes = model_bytes(model, 123, 456);
    ASSERT_EQ(bytes.size(), kHeaderBytes + (256 + 64 + 1024) * sizeof(float));
    std::vector<float> weights((bytes.size() - kHeaderBytes) / sizeof(float));
    std::memcpy(weights.data(), bytes.data() + kHeaderBytes, weights.size() * sizeof(float));
    float bias = 0;
    std::memcpy(&bias, bytes.data() + 20, 4);

    for (std::size_t i = 0; i < 100; i++) {
        using namespace adscore;
        const Sample& sample = samples[i];
        const auto hour = static_cast<std::uint32_t>(sample.time_ms / 3'600'000 % 24);
        const std::uint32_t slot = key(kSlot, sample.slot);
        const std::uint32_t country = key(kCountry, sample.country);
        const std::uint32_t device = key(kDevice, sample.device);
        const float shared = bias + weights[slot % 256] + weights[country % 256] + weights[device % 256] +
                             weights[key(kHour, hour) % 256];
        const adscore_request request = {
            weights.data() + 256, weights.data() + 256 + 64, 63, 1023, shared, slot, country, device};
        const auto campaign = static_cast<std::int32_t>(sample.campaign);
        const auto keyword = static_cast<std::int32_t>(keyword_key(sample.keyword));
        float chance = 0;
        adscore_score(&request, &campaign, &keyword, 1, &chance);
        EXPECT_NEAR(chance, model.predict(sample), 1e-6);
    }
}

class ModelOnDisk : public testing::Test {
protected:
    void SetUp() override {
        std::string pattern = (std::filesystem::temp_directory_path() / "adtrain-test-XXXXXX").string();
        ASSERT_NE(mkdtemp(pattern.data()), nullptr);
        directory_ = pattern;
    }
    void TearDown() override { std::filesystem::remove_all(directory_); }

    std::filesystem::path directory_;
};

TEST_F(ModelOnDisk, TakesThePlaceOfTheOldOneAsAWhole) {
    const std::filesystem::path target = directory_ / "model.bin";
    std::ofstream(target) << "the model before";
    const std::string text = "the new model";

    write_whole(target, std::as_bytes(std::span(text)));

    std::ifstream file(target);
    EXPECT_EQ(std::string(std::istreambuf_iterator<char>(file), {}), text);
    EXPECT_EQ(std::distance(std::filesystem::directory_iterator(directory_), {}), 1) << "nothing is left beside it";
    EXPECT_THROW(write_whole(directory_ / "missing" / "model.bin", std::as_bytes(std::span(text))), std::system_error);
}

}  // namespace
}  // namespace adtrain
