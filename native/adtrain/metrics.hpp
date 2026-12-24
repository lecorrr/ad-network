// How good the chances are that a model gives.
#pragma once

#include <vector>

namespace adtrain {

struct Guess {
    double chance;
    bool clicked;
};

struct Metrics {
    // The mean of -log(chance given to what happened). Lower is better, and it is what the auction needs: the chances
    // have to be right, not only in the right order.
    double log_loss;
    // How often a view that was clicked has a higher chance than one that was not. 0.5 is a coin.
    double auc;
    // Clicks expected for each click that came. 1 is right; an auction with 1.1 asks winners for too little.
    double calibration;
};

// Needs at least one click and one view without a click.
Metrics measure(std::vector<Guess> guesses);

}  // namespace adtrain
