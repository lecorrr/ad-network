package dev.tkachuk.adnet.engine;

import dev.tkachuk.adnet.contracts.Device;

/**
 * What a view or a click has to bring back about the ad it belongs to. The server signs it and forgets it.
 *
 * @param impressionId from {@link ImpressionIds}: says when and by which server the ad was served
 * @param priceMicros what a click costs, settled when the ad was chosen
 * @param country two capital letters as one number, the first in the lower byte
 */
public record AdTicket(
        long impressionId,
        int campaignId,
        long priceMicros,
        int slot,
        long userHash,
        long keywordHash,
        float clickChance,
        short country,
        Device device) {

    public static short country(byte first, byte second) {
        return (short) ((first & 0xff) | (second << 8));
    }
}
