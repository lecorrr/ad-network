package dev.tkachuk.adnet.engine;

import dev.tkachuk.adnet.contracts.CampaignMessage;
import dev.tkachuk.adnet.contracts.Device;
import dev.tkachuk.adnet.contracts.Keywords;
import java.util.Collection;
import java.util.Comparator;
import java.util.stream.IntStream;

/**
 * Knows which campaigns fit a request. Immutable: when a campaign or the click model changes, a new index is built aside
 * and swapped in.
 *
 * <p>Campaigns stand in the order of their strength, which is the bid times what the model knows about the campaign
 * alone. So the places of the best candidates are the lowest ones, and {@link Auction} can stop early.
 *
 * <p>For every value a request can have (this country, this hour) there is one bit per place: does the campaign there
 * accept it? One AND over a word per {@link Dimension} answers that for 64 campaigns at once. Keywords work the other way
 * round, see {@link KeywordLists}: a page has only a few of them, and most campaigns that have keywords fit few pages.
 */
public final class TargetingIndex {

    /** Something a campaign can be choosy about, and of which a request has exactly one value. */
    private enum Dimension {
        COUNTRY(AdRequest.UNKNOWN_COUNTRY + 1) {
            @Override
            IntStream acceptedBy(CampaignMessage campaign) {
                return campaign.countries().stream()
                        .mapToInt(country -> AdRequest.countryCode(country.charAt(0), country.charAt(1)));
            }

            @Override
            int of(AdRequest request) {
                return request.country();
            }
        },
        DEVICE(Device.values().length) {
            @Override
            IntStream acceptedBy(CampaignMessage campaign) {
                return campaign.devices().stream().mapToInt(Device::code);
            }

            @Override
            int of(AdRequest request) {
                return request.device().code();
            }
        },
        HOUR(24) {
            @Override
            IntStream acceptedBy(CampaignMessage campaign) {
                return campaign.hours().stream().mapToInt(Integer::intValue);
            }

            @Override
            int of(AdRequest request) {
                return request.hourOfDay();
            }
        };

        final int size;

        Dimension(int size) {
            this.size = size;
        }

        /** The values the campaign asks for. None means that it takes all. */
        abstract IntStream acceptedBy(CampaignMessage campaign);

        abstract int of(AdRequest request);
    }

    private static final Dimension[] DIMENSIONS = Dimension.values();
    static final int DIMENSION_COUNT = DIMENSIONS.length;

    private final ClickModel model;
    private final Campaign[] campaigns;
    private final int[] ids;
    private final double[] strengths;
    private final int words;
    private final long[][][] accepting; // dimension, value, word
    private final long[] withoutKeywords;
    private final KeywordLists keywordLists;

    /** Builds an index over the active ones of these campaigns. */
    public TargetingIndex(Collection<Campaign> all, ClickModel model) {
        record Ranked(Campaign campaign, double strength) {}

        Ranked[] ranked = all.stream()
                .filter(campaign -> campaign.message().active())
                .map(campaign -> new Ranked(
                        campaign,
                        campaign.bidMicros() * Math.exp(model.weights().campaign(campaign.id()))))
                .sorted(Comparator.comparingDouble(Ranked::strength)
                        .reversed()
                        .thenComparingInt(entry -> entry.campaign().id()))
                .toArray(Ranked[]::new);

        this.model = model;
        this.campaigns = new Campaign[ranked.length];
        this.ids = new int[ranked.length];
        this.strengths = new double[ranked.length];
        this.words = (ranked.length + 63) / 64;
        this.withoutKeywords = new long[words];
        long[][] keywords = new long[ranked.length][];
        for (int place = 0; place < ranked.length; place++) {
            Campaign campaign = ranked[place].campaign();
            campaigns[place] = campaign;
            ids[place] = campaign.id();
            strengths[place] = ranked[place].strength();
            keywords[place] = campaign.message().keywords().stream()
                    .mapToLong(Keywords::hash)
                    .distinct()
                    .toArray();
            if (keywords[place].length == 0) {
                set(withoutKeywords, place);
            }
        }
        this.keywordLists = new KeywordLists(keywords);
        this.accepting = new long[DIMENSION_COUNT][][];
        for (int i = 0; i < DIMENSION_COUNT; i++) {
            accepting[i] = accepting(DIMENSIONS[i]);
        }
    }

    private long[][] accepting(Dimension dimension) {
        long[] always = new long[words];
        for (int place = 0; place < campaigns.length; place++) {
            if (dimension.acceptedBy(campaigns[place].message()).findAny().isEmpty()) {
                set(always, place);
            }
        }
        long[][] byValue = new long[dimension.size][];
        for (int i = 0; i < campaigns.length; i++) {
            int place = i;
            dimension.acceptedBy(campaigns[place].message()).forEach(value -> {
                if (byValue[value] == null) {
                    byValue[value] = always.clone();
                }
                set(byValue[value], place);
            });
        }
        // Most countries are asked for by nobody. They share one row.
        for (int value = 0; value < byValue.length; value++) {
            if (byValue[value] == null) {
                byValue[value] = always;
            }
        }
        return byValue;
    }

    private static void set(long[] bits, int place) {
        bits[place >> 6] |= 1L << place;
    }

    /** How many campaigns take part. */
    public int size() {
        return campaigns.length;
    }

    /** The model that the order of this index was made with. No other may score its campaigns. */
    public ClickModel model() {
        return model;
    }

    Campaign campaign(int place) {
        return campaigns[place];
    }

    int id(int place) {
        return ids[place];
    }

    /** Never grows from one place to the next. */
    double strength(int place) {
        return strengths[place];
    }

    long[] withoutKeywords() {
        return withoutKeywords;
    }

    KeywordLists keywordLists() {
        return keywordLists;
    }

    /** For each dimension the row of bits for the value that this request has. */
    void rowsFor(AdRequest request, long[][] rows) {
        for (int i = 0; i < DIMENSION_COUNT; i++) {
            rows[i] = accepting[i][DIMENSIONS[i].of(request)];
        }
    }
}
