// The command line of both tools: --name value, and nothing else. A name that nobody asks for is an error, so a
// misspelt option does not go unnoticed.
#pragma once

#include <charconv>
#include <map>
#include <set>
#include <stdexcept>
#include <string>
#include <string_view>
#include <vector>

namespace adnet {

class UsageError : public std::runtime_error {
public:
    using std::runtime_error::runtime_error;
};

class Arguments {
public:
    explicit Arguments(const std::vector<std::string>& words) {
        for (std::size_t i = 0; i < words.size(); i += 2) {
            if (!words[i].starts_with("--") || i + 1 == words.size()) {
                throw UsageError("expected --name value, got " + words[i]);
            }
            if (!values_.emplace(words[i].substr(2), words[i + 1]).second) {
                throw UsageError(words[i] + " is there twice");
            }
        }
    }

    std::string text(const std::string& name) {
        asked_.insert(name);
        const auto found = values_.find(name);
        if (found == values_.end()) {
            throw UsageError("--" + name + " is missing");
        }
        return found->second;
    }

    std::string text(const std::string& name, const std::string& otherwise) {
        asked_.insert(name);
        return values_.contains(name) ? values_.at(name) : otherwise;
    }

    double number(const std::string& name, double otherwise, double lowest, double highest) {
        asked_.insert(name);
        const auto found = values_.find(name);
        if (found == values_.end()) {
            return otherwise;
        }
        const std::string& text = found->second;
        double value = 0;
        const auto [end, error] = std::from_chars(text.data(), text.data() + text.size(), value);
        // Written so that NaN, which is neither below nor above anything, is refused as well.
        if (error != std::errc() || end != text.data() + text.size() || !(value >= lowest && value <= highest)) {
            throw UsageError("--" + name + " is a number from " + short_form(lowest) + " to " + short_form(highest) +
                             ", not " + text);
        }
        return value;
    }

    int whole_number(const std::string& name, int otherwise, int lowest, int highest) {
        const double value = number(name, otherwise, lowest, highest);
        if (value != static_cast<int>(value)) {
            throw UsageError("--" + name + " is a whole number");
        }
        return static_cast<int>(value);
    }

    // To be called after all options have been read.
    void refuse_unknown() const {
        for (const auto& [name, value] : values_) {
            if (!asked_.contains(name)) {
                throw UsageError("there is no option --" + name);
            }
        }
    }

private:
    static std::string short_form(double value) {
        char text[32];
        const auto [end, error] = std::to_chars(text, text + sizeof(text), value);
        return {text, error == std::errc() ? end : text};
    }

    std::map<std::string, std::string> values_;
    std::set<std::string> asked_;
};

}  // namespace adnet
