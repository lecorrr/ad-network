package dev.tkachuk.adnet.service;

/** A value that must not end up in a log. */
public record Secret(String value) {
    @Override
    public String toString() {
        return "***";
    }
}
