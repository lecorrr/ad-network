# ad-network

An ad network in the manner of Google Ads and AdSense. Advertisers bid for clicks, a page asks for an ad, an auction
picks one within microseconds, and every view and click ends up in a report, once.

```
     advertiser --REST--> campaign-service --Kafka--> ad-server <--HTTP-- pages
                          Spring, PostgreSQL          own event loop, C++ click model
                                 ^                        |
                                 +-- ClickHouse <- event-writer <- Kafka
```

The half that serves ads has no framework: an event loop on `java.nio`, an HTTP server on top of it, lock-free
structures outside the heap, and a click model in C++ that Java calls without JNI. The half that manages campaigns is a
Spring Boot service, because there being right matters more than being fast. [ARCHITECTURE.md](ARCHITECTURE.md) has the
modules, the rules between them and what happens when something breaks.

Java 25, C++20, Spring Boot 4.2, Kafka 4.1, ClickHouse 25.8, PostgreSQL 18.

## Start it

You need Linux and Docker Engine 25 or newer with its plugins Compose and Buildx, which many systems have as separate
packages. Everything else is built inside of images. Docker takes about 7 GB of disk and 2 GB of memory for it.

```bash
make up
```

That makes random passwords, builds the images and starts two ad servers and all they need. The first time it takes some
minutes, later 20 seconds. All ports are on 127.0.0.1.

Now a minute of visitors who look at pages and click, and who keep their own count:

```bash
make visitors
```

At the end the simulator asks for the reports and compares them with what the visitors have counted:

```
12000 visits, 42 without an ad, 0 with an ad of somebody else, 0 without an answer
                      visitors     in doubt      reports
views                    11958            0        11958
clicks                    1270            0         1270
clicks charged                                      999
clicks expected by the model                      119.6
cost                                             566.93
cost of 1,000 views                               47.41
everything adds up
```

Some visitors click twice, and some are programs that click at once: those clicks are in the report and cost nothing.
Nobody has trained the click model yet, so it gives each ad a chance of 1%. That comes [below](#the-click-model).

## By hand

The operator adds an advertiser. The answer has the key of the advertiser, which is shown only this once.

```bash
key=$(sed -n 's/^OPERATOR_KEY=//p' .env)
curl -s localhost:8680/v1/advertisers -H "Authorization: Bearer $key" -H 'Content-Type: application/json' \
  -d '{"name": "Shoe shop"}'
```

The advertiser makes a campaign. Money is in millionths, so a click is worth at most 0.25 and a day 50.

```bash
key=the-key-from-the-answer
curl -s localhost:8680/v1/campaigns -H "Authorization: Bearer $key" -H 'Content-Type: application/json' -d '{
  "name": "Winter", "active": true, "bidMicros": 250000, "dailyBudgetMicros": 50000000,
  "countries": ["UA"], "devices": [], "keywords": ["shoes"], "hours": [], "viewsPerUserAndDay": 3,
  "title": "Warm shoes", "text": "Free delivery", "landingUrl": "https://shop.example/winter"}'
```

A second later a page asks for an ad. The first answer can be empty (204): that request is what makes the server borrow
the money.

```bash
curl -s 'localhost:8681/v1/ad?slot=1&kw=shoes' -H 'X-Country: UA'
```

The page loads the address in `view` when the ad is on the screen, and the address in `click` is the link. Whoever
clicks within a second is taken for a program, and the click costs nothing.

```bash
curl -s -o /dev/null -w '%{http_code}\n' 'the address in view'
```

```bash
curl -s -o /dev/null -w '%{http_code} %{redirect_url}\n' 'the address in click'
```

Two seconds later both are in the report. The campaign's `id` was in the answer when it was made.

```bash
curl -s "localhost:8680/v1/campaigns/id/report?from=$(date -u +%F)&to=$(date -u +%F)" -H "Authorization: Bearer $key"
```

## What it withstands

`make break` kills one program after the other with `kill -9` while 200 visitors a second come: the event writer,
ClickHouse, the campaign service, Kafka and the event writer again. Then it replaces an ad server in the orderly way. In
the end the reports have to say what the visitors have counted.

| | Counted by the visitors | In the reports |
|---|---:|---:|
| Views | 19,911 | 19,911 |
| Clicks | 2,050 | 2,050 |

[A desktop](#on-a-desktop) did the same with 1,500 visitors a second, while 76,000 pages a second asked one of the ad
servers: the visitors counted 179,581 views and 12,827 clicks, and so did the reports. One more view and 36 more clicks
got no answer, so nobody can say whether they count.

An ad server that is killed is the one thing that costs something: what it has not sent yet to Kafka is gone. In three
tries that was 13 of 6,887 views, about 40 ms of its traffic each time. `scripts/break-things.sh --ad-server-too` shows
it.

## How fast it is

All numbers but those [from a desktop](#on-a-desktop) are from one virtual machine with 4 processors (Xeon, 2.1 GHz)
that it shares with others, and JDK 25. They vary by 10 to 30% from run to run. Take the proportions from here and the
numbers from your own machine.

### An auction

The page has five keywords. All campaigns that fit are candidates, but the search stops as soon as no other can win.

| Campaigns | that fit | scored | in Java | scored in C++ | all scored, Java | all scored, C++ |
|---:|---:|---:|---:|---:|---:|---:|
| 1,000 | 165 | 69 | 5.0 µs | 3.9 µs | 13 µs | 7.8 µs |
| 10,000 | 1,671 | 82 | 9.9 µs | 5.3 µs | 179 µs | 108 µs |
| 100,000 | 16,240 | 88 | 9.0 µs | 6.1 µs | 2,190 µs | 1,460 µs |

### The ad server

One server with one loop, 10,000 campaigns and a trained click model. Each page asks with three keywords and comes from
one of 40 countries. The load generator sends at a fixed rate and counts from the moment at which a request was due, so
a server that stalls cannot hide it.

| Pages a second | half of them wait less than | 99% | 99.9% |
|---:|---:|---:|---:|
| 1,000 | 0.39 ms | 0.8 ms | 1.5 ms |
| 10,000 | 0.15 ms | 0.5 ms | 1.6 ms |
| 20,000 | 0.17 ms | 2.2 ms | 4.9 ms |

At most it serves 52,900 a second. For each ad 118 of the 10,000 campaigns were scored on average. All of this is the
middle of three rounds, with the load generator on the same four processors.

The event writer gets 417,000 events a second from Kafka into ClickHouse.

### On a desktop

The same server on a Ryzen 9 7900X3D (12 cores, 24 threads) with Ubuntu 26.04 and Docker 29, and with more loops
(`ADSERVER_LOOPS=16 make up`). This is how many ads it gives out when the load generator asks as fast as it gets its
answers:

| Loops | Ads a second | The loops were busy |
|---:|---:|---:|
| 1 | 104,000 | 99% |
| 2 | 198,000 | 99% |
| 4 | 353,000 | 98% |
| 8 | 620,000 | 98% |
| 16 | 768,000 | 92% |

The load generator ran on the same machine, with two threads for three loops. 16 loops and its 11 threads are more than
the processor has, so the last step says more about the machine than about the server. Its requests went to the
container directly, while `make storm` goes through Docker's proxy for the port. The numbers are the middle of three
rounds, which were up to 8% apart.

With one loop and 10,000 pages a second, half of them wait less than 0.08 ms and 99% less than 0.11 ms.

With 8 or 16 loops and 384,000 pages a second, 99% waited less than 3 ms in 18 of 21 rounds of five seconds. In the
other three it was 10, 31 and 41 ms. Two of them were the first after a start, while the JVM was still compiling. Why
the third was slow is not known.

The event writer gets 767,000 events a second from Kafka into ClickHouse there.

### The HTTP server

The same 400 bytes from five servers, each on one processor with one thread, and 64 connections:

| | Answers a second | Processor time for one | 99% wait less than, at 10,000 a second |
|---|---:|---:|---:|
| this one | 115,800 | 8.6 µs | 0.33 ms |
| Netty 4.2 with epoll | 76,000 | 13.3 µs | 0.64 ms |
| Netty 4.2 | 75,400 | 13.7 µs | 0.36 ms |
| ActiveJ 6.0-rc2 | 72,900 | 13.7 µs | 0.80 ms |
| the JDK's `HttpServer` | 25,100 | 40.2 µs | 0.58 ms |

This is no reason to replace any of them. They can do much that this one cannot, such as TLS, HTTP/2, WebSockets and
bodies in chunks, and that has its price. The numbers are the middle of three rounds, which were up to 20% apart.

### The parts

| | Here | Instead |
|---|---|---|
| How often has this person seen this ad, 1 million keys | 103 ns to read, 128 ns to add, 32 MiB | `ConcurrentHashMap`: 191 ns, 359 ns, 63 MiB |
| An event from a loop into a block for Kafka | 70 million a second | objects in an `ArrayBlockingQueue`: 12 million |
| Setting a timeout and cancelling it | 26 ns | `ScheduledThreadPoolExecutor`: 141 ns |
| A task for a loop, two threads writing | 6.5 ± 3.2 million a second | `ArrayBlockingQueue`: 7.9 ± 0.4, Netty's queue: 7.6 ± 1.8 |
| Finding all of 1,000 / 100,000 campaigns that fit | 2.6 / 235 µs | RoaringBitmap: 15 / 58 µs |

The last two speak against the code here, and it stays for other reasons. The queue has no lock that a writer could
hold while the loop has to wait. And RoaringBitmap is faster at finding all campaigns that fit when there are very many,
but an auction does not want all of them: it is over before RoaringBitmap has the list.

`make bench`, `make bench-http`, `make storm` and `make bench-writer` measure all this on your machine.

## The click model

The value of an ad is its bid times the chance of a click, and `adtrain` learns that chance from what visitors have done
(logistic regression with crossed features, trained with FTRL-Proximal):

```bash
make train
```

That takes only views that are half an hour old, because a younger one can still be clicked. Right after
`make visitors`, try it with views that are ten seconds old:

```bash
SETTLED=10 scripts/train.sh
```

```
adtrain 0.1.3: learned from 9462 views, measured on the 2365 after them
                                      log loss     AUC  calibr
  the same chance for every ad        0.298755  0.5000   1.000
  the click rate of each campaign     0.290975  0.6207   0.986
  the model                           0.281722  0.6835   1.024
wrote /models/click.model, model 1798058725923
```

A model has to beat the plain click rate of each campaign on later views that it has not seen, or it is thrown away. The
servers take up a new one within ten seconds, without a restart.

A campaign that the model has never seen starts with about the average chance: for a run with nothing but new campaigns
it expected 2,557 clicks, and there were 2,984.

## Where to look first

| If you care about | look at |
|---|---|
| memory order, and waking a sleeping loop only when needed | [`SleepFlag`](event-loop/src/main/java/dev/tkachuk/adnet/loop/SleepFlag.java), [`MpscQueue`](event-loop/src/main/java/dev/tkachuk/adnet/loop/MpscQueue.java) |
| memory outside the heap | [`CountTable`](ad-engine/src/main/java/dev/tkachuk/adnet/engine/CountTable.java), [`EventRing`](ad-server/src/main/java/dev/tkachuk/adnet/server/EventRing.java) |
| network code | [`EventLoop`](event-loop/src/main/java/dev/tkachuk/adnet/loop/EventLoop.java), [`TcpConnection`](event-loop/src/main/java/dev/tkachuk/adnet/loop/TcpConnection.java), [`RequestParser`](http-server/src/main/java/dev/tkachuk/adnet/http/RequestParser.java) |
| algorithms | [`Auction`](ad-engine/src/main/java/dev/tkachuk/adnet/engine/Auction.java), [`TargetingIndex`](ad-engine/src/main/java/dev/tkachuk/adnet/engine/TargetingIndex.java), [`TimerWheel`](event-loop/src/main/java/dev/tkachuk/adnet/loop/TimerWheel.java) |
| Java and C++ together | [`NativeScorer`](ad-server/src/main/java/dev/tkachuk/adnet/server/NativeScorer.java), [`score_avx2.cpp`](native/src/score_avx2.cpp) |
| events exactly once | [`Lane`](event-writer/src/main/java/dev/tkachuk/adnet/writer/Lane.java), [`CrashPointsIT`](event-writer/src/test/java/dev/tkachuk/adnet/writer/CrashPointsIT.java) |
| money | [`Budget`](ad-engine/src/main/java/dev/tkachuk/adnet/engine/Budget.java), [`Lender`](campaign-service/src/main/java/dev/tkachuk/adnet/campaigns/Lender.java), [`Judge`](ad-server/src/main/java/dev/tkachuk/adnet/server/Judge.java) |

## Tests

For the tests you also need JDK 25, CMake 3.24, a C++20 compiler and GoogleTest.

```bash
make check
```

| What | How much |
|---|---|
| Java | 659, of which 90 run against real PostgreSQL, Kafka and ClickHouse |
| C++ | 34, also with the sanitizers for memory errors, undefined behaviour and data races (`make sanitizers`) |
| Do the tests notice a bug? (`make mutation`) | yes, 837 of 889 small changes to the five modules with the rules, 94% |
| Threads that meet at the worst moment (`make stress`) | 15 tests with jcstress. Each has found a bug that was put in for it |
| A writer that dies at any step | `CrashPointsIT` stops it after each step and counts what is in ClickHouse |
| Java and C++ score alike | 16,000 auctions, the same winner in each |

## Settings

All settings are environment variables, checked at the start. One that is misspelt, missing or out of range stops the
program with a message that names it. The lists with explanations are in `Settings.java` of
[ad-server](ad-server/src/main/java/dev/tkachuk/adnet/server/Settings.java) and
[event-writer](event-writer/src/main/java/dev/tkachuk/adnet/writer/Settings.java), and in the
[`application.yaml`](campaign-service/src/main/resources/application.yaml) of the campaign service.

For visitors from outside, put a proxy with TLS in front of the ad servers. It has to overwrite the header `X-Country`,
and a view or a click has to come back to the server that served the ad: `ADSERVER_PUBLIC_URL` is its own address.

Health and metrics (Prometheus) are on ports of their own that Compose does not publish: 8082 for an ad server, 8083 for
the event writer, 8084 for the campaign service.

## What is missing

- Fraud is only caught where it is plain: repeated clicks, clicks within a second, forged or old links.
- One instance of the campaign service. [ARCHITECTURE.md](ARCHITECTURE.md#how-campaigns-get-to-the-servers) says why.
- Kafka, PostgreSQL and ClickHouse run once each here, without copies and without backups.
- No pages for people: advertisers use the API.
- It has run on x86-64 only. On ARM the scorer has no vector code, and the order of memory accesses is weaker, so run
  `make stress` there first.

## Remove it

This shows what the project has put on your machine, and then removes it:

```bash
scripts/cleanup.sh
```

```bash
scripts/cleanup.sh --remove
```

## Licence

MIT, see [LICENSE](LICENSE).
