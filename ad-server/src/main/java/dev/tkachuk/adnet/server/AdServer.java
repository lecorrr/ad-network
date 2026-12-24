package dev.tkachuk.adnet.server;

import dev.tkachuk.adnet.engine.AdRequest;
import dev.tkachuk.adnet.engine.ClickModel;
import dev.tkachuk.adnet.engine.CountTable;
import dev.tkachuk.adnet.engine.CountTable.WhenFull;
import dev.tkachuk.adnet.engine.ImpressionIds;
import dev.tkachuk.adnet.engine.JavaClickModel;
import dev.tkachuk.adnet.engine.ModelWeights;
import dev.tkachuk.adnet.http.HttpServer;
import dev.tkachuk.adnet.loop.EventLoop;
import dev.tkachuk.adnet.loop.TcpSettings;
import dev.tkachuk.adnet.service.AdminServer;
import dev.tkachuk.adnet.service.Worker;
import java.io.IOException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/** One ad server: puts its parts together, and stops them in an order in which nothing gets lost. */
final class AdServer implements AutoCloseable {

    private static final Logger LOG = System.getLogger(AdServer.class.getName());

    /** Events that fit between a loop and the publisher: 4 MiB, and at 100,000 events a second most of a second. */
    private static final int RING_EVENTS = 1 << 16;

    private static final Duration GRACE = Duration.ofSeconds(5);
    private static final Duration LAST_EVENTS = Duration.ofSeconds(10);

    private final Settings settings;
    private final LongSupplier clockMillis;
    private final Metrics metrics = new Metrics();
    private final CountTable viewsPerDay;
    private final Judge judge;

    private final EventLoop front;
    private final List<EventLoop> loops;
    private final List<EventRing> rings;
    private final CatalogFeed feed;
    private final HttpBank bank;
    private final Borrower borrower;
    private final EventPublisher publisher;
    private final List<Worker> workers;
    private final AdminServer admin;
    private volatile @Nullable HttpServer server;

    /** Starts everything but the port for pages. */
    AdServer(Settings settings, LongSupplier clockMillis) throws IOException {
        this.settings = settings;
        this.clockMillis = clockMillis;
        this.viewsPerDay = new CountTable(settings.rememberedViews(), 1, WhenFull.FORGET_ANOTHER);
        this.judge = new Judge(settings.number(), clockMillis.getAsLong(), settings.rememberedViews());

        this.rings = IntStream.range(0, settings.loops())
                .mapToObj(i -> new EventRing(RING_EVENTS))
                .toList();
        this.feed = new CatalogFeed(
                () -> KafkaClients.consumer(settings),
                settings.modelFile() == null ? null : new ModelFile(settings.modelFile()),
                ModelWeights.untrained(settings.untrainedClickRate()),
                scorers(settings.scorerLibrary()),
                metrics,
                System::nanoTime);
        this.bank = new HttpBank(settings.campaignService(), settings.loanKey());
        this.borrower = new Borrower(bank, feed::current, settings.number(), metrics);
        this.publisher = new EventPublisher(
                KafkaClients.producer(settings), rings, settings.number(), metrics, System::nanoTime);

        this.front = EventLoop.start("front");
        this.loops = IntStream.range(0, settings.loops())
                .mapToObj(i -> EventLoop.start("ads-" + i))
                .toList();
        this.workers = List.of(
                Worker.start("catalog", feed), Worker.start("loans", borrower), Worker.start("events", publisher));
        this.admin = new AdminServer(
                new InetSocketAddress(settings.address(), settings.adminPort()),
                front,
                this::deaths,
                () -> server != null,
                this::metricsPage);
    }

    /** Takes requests from pages, as soon as all campaigns are known. */
    void serve() throws IOException, InterruptedException {
        feed.awaitFirst();
        AdHandler.Shared shared = new AdHandler.Shared(
                feed::current,
                viewsPerDay,
                judge,
                metrics,
                clockMillis,
                settings.publicUrl(),
                settings.countryHeader(),
                settings.lowestPriceMicros());
        server = HttpServer.start(
                new InetSocketAddress(settings.address(), settings.port()),
                front,
                loops,
                TcpSettings.defaults(),
                clockMillis,
                loop -> {
                    int number = loops.indexOf(loop);
                    return new AdHandler(
                            shared,
                            rings.get(number),
                            new ImpressionIds(settings.number(), number),
                            settings.newSeal());
                });
        LOG.log(
                Level.INFO,
                "server " + settings.number() + " serves ads on port " + port() + ", loops: " + loops.size()
                        + ", campaigns: " + feed.current().index().size() + ", click model in "
                        + feed.current().index().model().description());
    }

    /** The click model in C++ if there is a library, and the same in Java if not. */
    private static Function<ModelWeights, ClickModel> scorers(@Nullable Path library) {
        if (library == null) {
            return JavaClickModel::new;
        }
        try {
            return NativeScorer.load(library)::modelOf;
        } catch (IllegalArgumentException e) {
            LOG.log(Level.WARNING, "no click model in C++, the one in Java takes over: " + e.getMessage());
            return JavaClickModel::new;
        }
    }

    int port() {
        HttpServer started = server;
        if (started == null) {
            throw new IllegalStateException("the server does not take requests yet");
        }
        return started.port();
    }

    int adminPort() {
        return admin.port();
    }

    /** The threads that have died. The server needs all of them. */
    List<String> deaths() {
        return Stream.concat(
                        Stream.concat(Stream.of(front), loops.stream())
                                .filter(loop -> loop.death() != null)
                                .map(EventLoop::name),
                        workers.stream()
                                .filter(worker -> worker.death() != null)
                                .map(Worker::name))
                .toList();
    }

    private String metricsPage() {
        HttpServer started = server;
        return MetricsPage.of(metrics, feed.current(), loops, rings, started == null ? null : started.connections());
    }

    /** First no new requests, then the last events to Kafka, then the money back. */
    @Override
    public void close() {
        LOG.log(Level.INFO, "stopping");
        HttpServer started = server;
        if (started != null) {
            started.stop(GRACE);
        }
        loops.forEach(EventLoop::close);
        workers.forEach(worker -> worker.stop(GRACE));
        publisher.finish(LAST_EVENTS);
        borrower.giveBack(AdRequest.dayOf(clockMillis.getAsLong()));
        feed.close();
        bank.close();
        admin.close();
        front.close();
        LOG.log(Level.INFO, "stopped");
    }
}
