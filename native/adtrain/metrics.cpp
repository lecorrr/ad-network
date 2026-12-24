#include "metrics.hpp"

#include <algorithm>
#include <cmath>
#include <cstddef>

namespace adtrain {

Metrics measure(std::vector<Guess> guesses) {
    double loss = 0;
    double expected = 0;
    std::size_t clicks = 0;
    for (const Guess& guess : guesses) {
        const double chance = std::clamp(guess.chance, 1e-12, 1 - 1e-12);
        loss -= std::log(guess.clicked ? chance : 1 - chance);
        expected += guess.chance;
        clicks += guess.clicked ? 1 : 0;
    }

    // The sum of the ranks of the clicked ones. Equal chances share the mean of their ranks.
    std::sort(guesses.begin(), guesses.end(), [](const Guess& a, const Guess& b) { return a.chance < b.chance; });
    double ranks = 0;
    for (std::size_t from = 0; from < guesses.size();) {
        std::size_t to = from;
        std::size_t clicked = 0;
        while (to < guesses.size() && guesses[to].chance == guesses[from].chance) {
            clicked += guesses[to].clicked ? 1 : 0;
            to++;
        }
        ranks += static_cast<double>(clicked) * static_cast<double>(from + 1 + to) / 2;
        from = to;
    }
    const auto positive = static_cast<double>(clicks);
    const auto negative = static_cast<double>(guesses.size() - clicks);
    return {.log_loss = loss / static_cast<double>(guesses.size()),
            .auc = (ranks - positive * (positive + 1) / 2) / (positive * negative),
            .calibration = expected / positive};
}

}  // namespace adtrain
