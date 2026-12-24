package dev.tkachuk.adnet.server;

import dev.tkachuk.adnet.contracts.Device;
import dev.tkachuk.adnet.http.TextView;

/** Finds out what kind of device a browser runs on from the User-Agent it sends. */
final class Devices {

    private Devices() {}

    /**
     * Phones say "Mobi": the makers of browsers have agreed on that. Tablets say "iPad" or "Tablet", or "Android" without
     * "Mobi". An iPad that asks for the pages of a Mac cannot be told from one.
     */
    static Device of(TextView userAgent) {
        boolean phone = false;
        boolean android = false;
        for (int i = 0; i < userAgent.length(); i++) {
            switch (userAgent.at(i)) {
                case 'M' -> phone |= userAgent.has("Mobi", i);
                case 'A' -> android |= userAgent.has("Android", i);
                case 'i', 'T' -> {
                    if (userAgent.has("iPad", i) || userAgent.has("Tablet", i)) {
                        return Device.TABLET;
                    }
                }
                default -> {}
            }
        }
        if (phone) {
            return Device.MOBILE;
        }
        return android ? Device.TABLET : Device.DESKTOP;
    }
}
