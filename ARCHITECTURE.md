# Architecture

An ad network in the manner of Google Ads and AdSense. Advertisers say who should see an ad and what a click is worth
to them. When a page asks for an ad, an auction picks the one that is expected to earn the most, the click is charged,
and every view and click ends up in a report.

## Two halves

Serving an ad has to be fast and must not stop. Managing campaigns has to be correct and may take its time. So they are
separate programs that meet only in Kafka and in one small HTTP call.

```
              advertiser                                    page with an ad slot
                  |  REST                                       |  GET /v1/ad, /v1/view, /v1/click
                  v                                             v
          campaign-service  -- Kafka: adnet.campaigns -->   ad-server  (one or more)
          Spring, PostgreSQL <-- HTTP: loans of budget --   event loops, no framework
                  ^                                             |
                  |  reports                                    |  Kafka: adnet.events
             ClickHouse  <------------ event-writer <-----------+
                  |                                             ^
                  +-----> adtrain (C++) -- click.model ---------+
```

| Module | What it owns | Lines |
|---|---|---|
| `contracts` | what crosses a border: the event format, the campaign message, loans, topic names | 500 |
| `event-loop` | sockets, timers, buffers and tasks of one thread | 1,400 |
| `http-server` | HTTP/1.1 on that loop | 1,100 |
| `service-kit` | what the programs without a framework share: settings, workers, health and metrics | 400 |
| `ad-engine` | which ad wins and what its click costs; no files, no network, no clock | 1,500 |
| `ad-server` | wiring of the above, Kafka and the C++ scorer | 1,900 |
| `event-writer` | Kafka to ClickHouse, each event exactly once | 1,000 |
| `campaign-service` | advertisers, campaigns, budgets, reports | 1,400 |
| `visitor-sim` | people who look at pages and click; it keeps its own count | 1,000 |
| `native/` | C++20: click model (scoring, training), load generator | 1,800 |
| `benchmarks`, `concurrency-tests` | JMH and jcstress; nothing depends on them | 1,600 |

The tests are another 9,400 lines.

## What may use what

| Module | May use |
|---|---|
| `contracts`, `event-loop` | the JDK |
| `http-server` | `event-loop` |
| `service-kit` | `event-loop`, `http-server` |
| `ad-engine` | `contracts` |
| `ad-server` | all of the above, the Kafka client, Jackson |
| `event-writer` | `contracts`, `event-loop`, `service-kit`, the Kafka client |
| `campaign-service` | `contracts`, Spring |
| `visitor-sim` | `contracts`, `service-kit`, Jackson |

Maven enforces the table: a module that is not a dependency cannot be imported. `EngineBoundaryTest` adds that the
engine reads no clock, no file and no socket.

## The way of a request

1. One loop accepts connections and deals them to the worker loops in turn. A connection stays with its loop, so
   nothing about it is ever shared between threads.
2. The parser reads the request where it lies in the socket's buffer. It keeps its place, so a request that arrives
   byte by byte is not read again from the start.
3. The targeting index walks the campaigns that fit, strongest first. A campaign's strength is its bid times what the
   click model knows about it alone.
4. The model scores them in batches. The search stops as soon as no campaign that is left could beat the second best:
   the model limits how much one request can change a campaign's strength, so this gives the same answer as scoring all.
5. The winner pays the least that would still have won, never more than its bid.
6. The answer carries a signed token. A click brings it back, so the server needs no memory of what it served.

What threads share, and how:

| Shared | How |
|---|---|
| the index of campaigns | immutable; a new one is built aside and swapped in, at most once a second |
| budgets | one atomic number per campaign, the day and the money together |
| how often a person saw a campaign, which ads were clicked | lock-free tables outside the heap, one cache line per lookup |
| events on their way to Kafka | one ring per loop: that loop writes, the publisher reads |
| tasks for a loop | a queue with many writers and one reader |
| whether a loop sleeps | a flag that is set before the last look at the queue |

Except for the index, which is only a reference, `concurrency-tests` runs each of these under jcstress.

## Money

- Amounts are `long` micros, millionths of the currency unit. A probability is a `float`, and a price is computed from
  one, so a price is rounded up to a micro and then held to the bid.
- **A budget is never overspent.** `campaign-service` lends a server a part of the day's budget before the server can
  spend it. What is lent never exceeds the budget, and a constraint in the database holds that even if the code is
  wrong.
- **The budget lasts the day.** It becomes free evenly from midnight to midnight UTC, with an hour's head start. A loan
  is between a thousandth and a hundredth of the day's budget, or one bid if that is more.
- **A loan is asked for with a number.** A server that gets no answer repeats the request with the same number, and one
  that was already granted is answered as before.
- **No event, no charge.** A click is charged only if its event found room on the way to Kafka.
- **In doubt, nobody pays.** A click is charged once, between 1 second and 30 minutes after the ad was served, by the
  server that served it. Servers remember that in memory, so ads from before a restart are free, and so is a click that
  comes to another server or finds the table full. The visitor gets to the page in every case.
- A server that stops gives back what it has not spent. If it dies, that money stays unspent for the day: it costs the
  network a little and the advertiser nothing.

## Exactly once into ClickHouse

Kafka hands a batch over again when a writer dies before it has committed. ClickHouse drops a block it has already
stored, if the block is the same and carries the same token. So a repeated batch has to have the same borders:

1. commit the old offset, with the end of the planned batch in the commit's metadata,
2. insert the batch, with its borders as the deduplication token,
3. commit the new offset.

A writer that starts and finds a plan in the metadata carries out exactly that plan. `CrashPointsIT` stops the writer
after each step and counts. Three things that are easy to miss:

- ClickHouse drops a repeated batch in the table and still counts it in the materialized view, unless the insert sets
  `deduplicate_blocks_in_dependent_materialized_views` and the view's table has a deduplication window of its own.
- The token also has the time of the first event in it. Offsets begin again at 0 when somebody makes the topic anew.
- ClickHouse accepts a code that its `Enum8` column does not know, and after that every query on the column fails. So
  the writer checks each event. A damaged block is counted and skipped. A block of a version that the writer does not
  know is good, only newer: there the writer stops, because going on would lose it.

## How campaigns get to the servers

The topic `adnet.campaigns` is compacted: it keeps the newest version of each campaign, and a server that starts reads
all of them before it says that it is ready. `campaign-service` stores the version it has published next to the
campaign. A change is saved first and published after that, so a crash in between means that it is published twice,
never that it is lost. An advisory lock lets only one instance publish.

One gap is left. If the database connection that holds the lock breaks while a message is on its way, a second instance
can publish a newer version, and then the older one may come last. So run one instance, or send everything again
after such a break: `UPDATE campaigns SET published_version = 0`.

## What can go wrong, and what then

| What | Then |
|---|---|
| Kafka is away | ads go on. Events wait in memory; when that is full, views are dropped and counted, and clicks are free |
| Kafka has just started and is not ready for a partition | servers repeat the packet. No second one is on the way, or it could be taken first, and then Kafka would refuse the first for ever |
| campaign-service is away | servers spend what they have on loan, then those campaigns pause |
| ClickHouse is away | the writer waits, Kafka keeps the events for 7 days |
| an ad server dies | what it had not sent is lost: about 40 ms of its traffic each time (measured with `kill -9`) |
| the click model is missing or damaged | the old one stays, or every ad gets the same chance; the log says so |
| the C++ library is missing | the same formula in Java; the log says so at the start |
| a thread dies that a program cannot do without | the program ends, and whoever started it starts it again |
| a client sends nothing, or reads nothing | timeouts and a limit on unsent bytes close the connection |

`scripts/break-things.sh` does the first three and more to a running network and compares the reports with what the
visitors have counted.

## Who might do harm

| Threat | Answer |
|---|---|
| clicks that nobody made | the token is signed (HMAC-SHA256) and expires; one click per ad is charged; clicks faster than a person are not |
| a price changed in the link | the price is inside the signature |
| an advertiser reads another's campaign | the owner comes from the API key, and every query has it; the answer is 404 |
| somebody else asks for loans | the servers have a credential of their own, and it opens nothing else |
| a request split so that a proxy and this server read it differently | anything ambiguous about its length is refused |
| connections that are opened and left | limits on their number, on the time for a request and on its size |
| a link in an ad that runs a script | only `http` and `https` addresses are accepted for a campaign |

Not covered: bots that behave like people, clicks from many addresses, limits on how often one address may ask, and TLS,
which belongs to a proxy in front. That proxy also has to overwrite the header with the visitor's country.

## If you want to change something

- **A new way of targeting** (say, language): a `Dimension` in `TargetingIndex`, a field in `AdRequest` and in
  `CampaignMessage`.
- **A new field in events**: `EventLayout`, a migration for the table, one line in the writer. The version in the
  block's header says which layout it is. New writers first, then new servers.
- **Another click model**: an implementation of `ClickModel`.
- **Another image version**: `compose.yaml` and the `*.image` properties in `pom.xml`; `BuildFilesTest` compares them.
