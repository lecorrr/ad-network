package dev.tkachuk.adnet.server;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

import dev.tkachuk.adnet.contracts.ClickVerdict;
import dev.tkachuk.adnet.contracts.Device;
import dev.tkachuk.adnet.contracts.Event;
import dev.tkachuk.adnet.contracts.Keywords;
import dev.tkachuk.adnet.engine.AdRequest;
import dev.tkachuk.adnet.engine.AdTicket;
import dev.tkachuk.adnet.engine.Auction;
import dev.tkachuk.adnet.engine.CountTable;
import dev.tkachuk.adnet.engine.ImpressionIds;
import dev.tkachuk.adnet.engine.TicketSeal;
import dev.tkachuk.adnet.http.ContentType;
import dev.tkachuk.adnet.http.HttpHandler;
import dev.tkachuk.adnet.http.HttpHeader;
import dev.tkachuk.adnet.http.HttpMethod;
import dev.tkachuk.adnet.http.HttpRequest;
import dev.tkachuk.adnet.http.HttpResponse;
import dev.tkachuk.adnet.http.HttpStatus;
import dev.tkachuk.adnet.http.TextView;
import java.nio.ByteBuffer;
import java.util.Base64;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/** Answers the three requests of a page: for an ad, that it was seen, and that it was clicked. One per loop. */
final class AdHandler implements HttpHandler {

    static final String AD_PATH = "/v1/ad";
    static final String VIEW_PATH = "/v1/view";
    static final String CLICK_PATH = "/v1/click";

    private static final HttpHeader NO_STORE = HttpHeader.of("Cache-Control", "no-store");
    private static final HttpHeader ALLOW_GET = HttpHeader.of("Allow", "GET");

    /** A transparent GIF of one pixel. */
    private static final byte[] PIXEL =
            Base64.getDecoder().decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7");

    /** Longer ones are ignored: nobody books them. */
    private static final int MAX_KEYWORD_BYTES = 200;

    /** What all loops of a server use together. */
    record Shared(
            Supplier<Catalog> catalogs,
            CountTable viewsPerDay,
            Judge judge,
            Metrics metrics,
            LongSupplier clockMillis,
            String publicUrl,
            String countryHeader,
            long lowestPriceMicros) {}

    private final Shared shared;
    private final EventRing events;
    private final ImpressionIds impressionIds;
    private final TicketSeal seal;
    private final Auction auction;
    private final Visitors visitors = new Visitors();

    private final AdRequest adRequest = new AdRequest();
    private final TextView text = new TextView();
    private final byte[] keyword = new byte[MAX_KEYWORD_BYTES];
    private final ByteBuffer json = ByteBuffer.allocate(8 << 10);
    private final byte[] clickField;
    private final byte[] viewField;
    private final byte[] end = "\"}".getBytes(US_ASCII);

    AdHandler(Shared shared, EventRing events, ImpressionIds impressionIds, TicketSeal seal) {
        this.shared = shared;
        this.events = events;
        this.impressionIds = impressionIds;
        this.seal = seal;
        this.auction = new Auction(shared.viewsPerDay(), shared.lowestPriceMicros());
        this.clickField = (",\"click\":\"" + shared.publicUrl() + CLICK_PATH + "?t=").getBytes(US_ASCII);
        this.viewField = ("\",\"view\":\"" + shared.publicUrl() + VIEW_PATH + "?t=").getBytes(US_ASCII);
    }

    @Override
    public void handle(HttpRequest request, HttpResponse response) {
        if (request.method() != HttpMethod.GET) {
            // HEAD is what link checkers send. They are not visitors.
            response.add(ALLOW_GET).send(HttpStatus.METHOD_NOT_ALLOWED);
        } else if (request.isPath(AD_PATH)) {
            chooseAd(request, response);
        } else if (request.isPath(VIEW_PATH)) {
            countView(request, response);
        } else if (request.isPath(CLICK_PATH)) {
            followClick(request, response);
        } else {
            response.send(HttpStatus.NOT_FOUND);
        }
    }

    private void chooseAd(HttpRequest request, HttpResponse response) {
        int slot = request.parameter("slot", text) ? text.toInt() : 0;
        if (slot < 1) {
            refuse(response, "slot has to be a number above 0");
            return;
        }
        long now = shared.clockMillis().getAsLong();
        response.add(NO_STORE);
        long visitor = visitors.find(request);
        if (visitor == Visitors.UNKNOWN) {
            visitor = visitors.welcome(response);
        }
        Device device = request.header("user-agent", text) ? Devices.of(text) : Device.DESKTOP;
        adRequest.reset(slot, device, visitor, now);
        if (request.header(shared.countryHeader(), text) && text.length() == 2) {
            adRequest.setCountry(text.at(0), text.at(1));
        }
        if (request.parameter("kw", text)) {
            addKeywords();
        }

        Catalog catalog = shared.catalogs().get();
        long scoredBefore = auction.scoredCampaigns();
        Auction.Outcome outcome = auction.run(catalog.index(), adRequest);
        shared.metrics().campaignsScored.add(auction.scoredCampaigns() - scoredBefore);
        Ad ad = outcome == null ? null : catalog.ad(outcome.winner().id());
        if (outcome == null || ad == null) {
            shared.metrics().requestsWithoutAd.increment();
            response.send(HttpStatus.NO_CONTENT);
            return;
        }
        shared.metrics().adsServed.increment();
        byte[] ticket = seal.seal(new AdTicket(
                impressionIds.next(now),
                outcome.winner().id(),
                outcome.priceMicros(),
                slot,
                visitor,
                outcome.keywordHash(),
                outcome.clickChance(),
                AdTicket.country(adRequest.countryFirst(), adRequest.countrySecond()),
                device));
        json.clear();
        ad.writeTo(json);
        json.put(clickField).put(ticket).put(viewField).put(ticket).put(end);
        response.send(HttpStatus.OK, ContentType.JSON, json.flip());
    }

    /** The keywords of the page, with commas between them. One that is broken is left out; the page still gets an ad. */
    private void addKeywords() {
        int start = 0;
        for (int i = 0; i <= text.length(); i++) {
            if (i == text.length() || text.at(i) == ',') {
                int length = text.decode(start, i, keyword);
                if (length > 0) {
                    adRequest.addKeyword(Keywords.hashOfRaw(keyword, 0, length));
                }
                start = i + 1;
            }
        }
    }

    private void countView(HttpRequest request, HttpResponse response) {
        AdTicket ticket = ticketOf(request);
        if (ticket == null) {
            refuse(response, "this is not a link of an ad");
            return;
        }
        long now = shared.clockMillis().getAsLong();
        if (!shared.judge().countsAsView(ticket, now)) {
            shared.metrics().viewsNotCounted.increment();
        } else {
            shared.viewsPerDay().add(Auction.viewKey(ticket.userHash(), ticket.campaignId()), AdRequest.dayOf(now));
            if (events.hasRoom()) {
                events.add(Event.Kind.VIEW, ClickVerdict.NONE, now, 0, ticket);
                shared.metrics().viewsCounted.increment();
            } else {
                shared.metrics().eventsWithoutRoom.increment();
            }
        }
        response.add(NO_STORE).send(HttpStatus.OK, ContentType.GIF, ByteBuffer.wrap(PIXEL));
    }

    /** Sends the visitor to the advertiser's page, whatever the click is worth. */
    private void followClick(HttpRequest request, HttpResponse response) {
        AdTicket ticket = ticketOf(request);
        Ad ad = ticket == null ? null : shared.catalogs().get().ad(ticket.campaignId());
        if (ticket == null || ad == null) {
            refuse(response, "this is not a link of an ad");
            return;
        }
        long now = shared.clockMillis().getAsLong();
        // First the room for the event, then the money: a click that nobody will hear of is not charged.
        if (events.hasRoom()) {
            ClickVerdict verdict =
                    shared.judge().judgeClick(ticket, ad.campaign().budget(), now);
            events.add(
                    Event.Kind.CLICK, verdict, now, verdict == ClickVerdict.CHARGED ? ticket.priceMicros() : 0, ticket);
            shared.metrics().countClick(verdict);
        } else {
            shared.metrics().eventsWithoutRoom.increment();
        }
        response.add(NO_STORE).add(ad.location()).send(HttpStatus.FOUND);
    }

    private @Nullable AdTicket ticketOf(HttpRequest request) {
        return request.parameter("t", text) ? seal.open(text.toString()) : null;
    }

    private void refuse(HttpResponse response, String why) {
        shared.metrics().badRequests.increment();
        response.send(HttpStatus.BAD_REQUEST, ContentType.TEXT, ByteBuffer.wrap((why + "\n").getBytes(UTF_8)));
    }
}
