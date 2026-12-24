// adtrain: learns the click model from the views and clicks in ClickHouse and writes it to a file for the ad servers.
#include <cstdio>
#include <exception>
#include <fstream>
#include <iostream>
#include <string>
#include <vector>

#include "../common/arguments.hpp"
#include "model_file.hpp"
#include "training.hpp"

namespace {

constexpr const char* kUsage = R"(usage: adtrain --out FILE [options] < rows

  --out FILE            the model for the ad servers; only written if it is better than counting clicks per campaign
  --rows FILE           the rows of scripts/training_rows.sql; the standard input if this is missing
  --holdout 0.2         share of the last views to measure the model with
  --pair-limit 0.25     how far a weight of a pair may be from 0; a lower one makes auctions faster
  --alpha 0.05 --beta 1 --l1 0 --l2 1            how fast weights change, and what pulls them to 0
  --shared-bits 12 --campaign-bits 16 --pair-bits 20      sizes of the three tables, as powers of two

exit code: 0 written, 1 an error, 2 a wrong option, 3 the model was not good enough and nothing was written
)";

constexpr int kNotGoodEnough = 3;

void print(const char* name, const adtrain::Metrics& metrics) {
    std::printf("  %-34s %9.6f  %6.4f  %6.3f\n", name, metrics.log_loss, metrics.auc, metrics.calibration);
}

int run(const std::vector<std::string>& words) {
    adnet::Arguments arguments(words);
    const std::string out = arguments.text("out");
    const std::string rows = arguments.text("rows", "-");
    const double holdout = arguments.number("holdout", 0.2, 0.01, 0.9);
    adtrain::Settings settings;
    settings.pair_limit = arguments.number("pair-limit", settings.pair_limit, 0, 10);
    settings.alpha = arguments.number("alpha", settings.alpha, 1e-6, 10);
    settings.beta = arguments.number("beta", settings.beta, 0, 1000);
    settings.l1 = arguments.number("l1", settings.l1, 0, 1000);
    settings.l2 = arguments.number("l2", settings.l2, 0, 1000);
    settings.shared_bits = arguments.whole_number("shared-bits", settings.shared_bits, 0, 26);
    settings.campaign_bits = arguments.whole_number("campaign-bits", settings.campaign_bits, 0, 26);
    settings.pair_bits = arguments.whole_number("pair-bits", settings.pair_bits, 0, 26);
    arguments.refuse_unknown();

    std::ifstream file;
    if (rows != "-") {
        file.open(rows, std::ios::binary);
        if (!file) {
            throw std::runtime_error("cannot open " + rows);
        }
    }
    const std::vector<adtrain::Sample> samples = adtrain::read_samples(rows == "-" ? std::cin : file);

    const adtrain::Report report = adtrain::try_out(settings, samples, holdout);
    std::printf("adtrain %s: learned from %zu views, measured on the %zu after them\n", ADNET_VERSION, report.learned,
                report.held_out);
    std::printf("  %-34s %9s  %6s  %6s\n", "", "log loss", "AUC", "calibr");
    print("the same chance for every ad", report.same_for_all);
    print("the click rate of each campaign", report.per_campaign);
    print("the model", report.model);
    if (!report.is_useful()) {
        std::printf("the model is no better than counting clicks per campaign: %s stays as it is\n", out.c_str());
        return kNotGoodEnough;
    }
    // The model that goes out learns from the views that were held out, too.
    const adtrain::Ftrl model = adtrain::learn(settings, samples);
    adtrain::write_whole(
        out, adtrain::model_bytes(model, samples.back().time_ms, static_cast<std::int64_t>(samples.size())));
    std::printf("wrote %s, model %lld\n", out.c_str(), static_cast<long long>(samples.back().time_ms));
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
        std::fprintf(stderr, "adtrain: %s\n\n%s", error.what(), kUsage);
        return 2;
    } catch (const std::exception& error) {
        std::fprintf(stderr, "adtrain: %s\n", error.what());
        return 1;
    }
}
