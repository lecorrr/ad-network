package dev.tkachuk.adnet.server;

import dev.tkachuk.adnet.contracts.CampaignMessage;
import dev.tkachuk.adnet.contracts.Device;
import dev.tkachuk.adnet.engine.AdRequest;
import dev.tkachuk.adnet.engine.AdTicket;
import dev.tkachuk.adnet.engine.Budget;
import dev.tkachuk.adnet.engine.Campaign;
import dev.tkachuk.adnet.engine.ClickModel;
import dev.tkachuk.adnet.engine.ImpressionIds;
import dev.tkachuk.adnet.engine.JavaClickModel;
import dev.tkachuk.adnet.engine.ModelWeights;
import dev.tkachuk.adnet.engine.TargetingIndex;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.zip.CRC32C;

/** Campaigns and tickets for tests. */
final class Samples {

    /** 2026-12-23, 10:00 UTC. */
    static final long NOW = 1_798_020_000_000L;

    static final int TODAY = AdRequest.dayOf(NOW);
    static final long UNIT = 1_000_000;
    static final int SERVER = 7;

    static final ClickModel MODEL = new JavaClickModel(ModelWeights.untrained(0.01));

    private Samples() {}

    static CampaignMessage message(int id, long version, long bidMicros, Set<String> keywords) {
        return new CampaignMessage(
                id,
                1,
                version,
                true,
                bidMicros,
                Set.of(),
                Set.of(),
                keywords,
                Set.of(),
                0,
                "Title " + id,
                "Text of \"" + id + "\"",
                "https://shop.example/" + id);
    }

    static CampaignMessage message(int id, long bidMicros) {
        return message(id, 1, bidMicros, Set.of());
    }

    static CampaignMessage paused(CampaignMessage message) {
        return new CampaignMessage(
                message.id(),
                message.advertiserId(),
                message.version() + 1,
                false,
                message.bidMicros(),
                message.countries(),
                message.devices(),
                message.keywords(),
                message.hours(),
                message.viewsPerUserAndDay(),
                message.title(),
                message.text(),
                message.landingUrl());
    }

    /** An ad with this much money for today. */
    static Ad ad(CampaignMessage message, long micros) {
        Budget budget = new Budget();
        if (micros > 0) {
            budget.lend(TODAY, micros);
        }
        return new Ad(new Campaign(message, budget));
    }

    static Catalog catalog(Ad... ads) {
        Map<Integer, Ad> byId =
                Arrays.stream(ads).collect(Collectors.toMap(ad -> ad.campaign().id(), Function.identity()));
        return new Catalog(
                new TargetingIndex(Arrays.stream(ads).map(Ad::campaign).toList(), MODEL), byId);
    }

    /** The ticket of an ad that was served at this time by this server. */
    static AdTicket ticket(ImpressionIds ids, long servedMillis, long priceMicros) {
        return new AdTicket(
                ids.next(servedMillis),
                17,
                priceMicros,
                3,
                0xABCDEFL,
                99,
                0.25f,
                AdTicket.country((byte) 'U', (byte) 'A'),
                Device.MOBILE);
    }

    /** What adtrain writes, with random weights. */
    static byte[] modelFile(int bits, float pairLimit, long number, long seed) {
        Random random = new Random(seed);
        int tableSize = 1 << bits;
        ByteBuffer file = ByteBuffer.allocate(64 + 3 * tableSize * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        file.putInt(0x4D434441).putInt(1).putInt(bits).putInt(bits).putInt(bits);
        file.putFloat(-3.5f).putFloat(pairLimit).putInt(0).putLong(number).putLong(1_000_000);
        file.position(64);
        for (int i = 0; i < 3 * tableSize; i++) {
            file.putFloat(
                    i < 2 * tableSize
                            ? (float) (random.nextGaussian() * 0.4)
                            : pairLimit * (2 * random.nextFloat() - 1));
        }
        CRC32C crc = new CRC32C();
        crc.update(file.slice(0, 60));
        crc.update(file.slice(64, file.capacity() - 64));
        return file.putInt(60, (int) crc.getValue()).array();
    }
}
