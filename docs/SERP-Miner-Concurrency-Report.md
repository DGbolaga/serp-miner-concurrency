# SERP Miner — Project Report

**Course:** Concurrent Programming
**Project:** Search Engine Results Pages (SERP)
**Language:** Java 21 · **Build:** Maven · **Libraries:** Jackson (JSON), PDFBox (PDF)

---

## 1. The Problem We Were Given

> Search Engine Results Pages (SERP) are the pages displayed by search engines in response to a query by a user. Each result displayed normally includes a title, a link that points to the actual page on the Web, and a short description showing where the keywords have matched content within the page for organic results.
>
> The SERP are ranked based on relevance for organic results. Considering the semantic search of users' query gives more accurate SERP. More importantly, summarizing the relevant content of SERP for users instead of the displayed titles and links will be more useful to users.
>
> Design and implement a multithreaded program for returning:
>
> - **distinctive features of crime-reporting papers (at least 10)** of SERP, and categorise the features in order of numbers of systems having the feature. Your implementation should also include visualization of your results.
> - **Distinct sub-headings journal papers (on deep learning models).** Your implementation should also include visualization of your results.

So the task has two questions. We call them **Question 1** and **Question 2** throughout this report.

---

## 2. What We Built, In Plain Words

A normal search engine hands you a list of titles and links. If we want to know what features crime-reporting systems actually have, that list is not useful — we would still have to open thirty papers and read them ourselves.

So we wrote a program that does the reading for us. It asks an academic search API for papers, collects them, reads each one, pulls out the information we care about, and counts it across the whole set. What we get at the end is a **ranked table and a chart**, not a list of links.

We built it as a small website. We type a query, choose how many papers and how many threads, and press run. While it works, counters on the screen move so we can watch the threads doing their job. When it finishes we can download the results as CSV or JSON.

The reason this is a concurrency project is simple: **fetching thirty papers means thirty network calls.** Done one after another, the program spends nearly all its time waiting and almost none of it computing. Doing the waiting in parallel is the whole point.

### Why we chose the producer–consumer pattern

Our work splits naturally into two halves that run at different speeds:

- **Downloading** a paper is slow, and it is slow because of the *network*. The CPU is idle while it waits.
- **Parsing** a paper is slow, and it is slow because of the *CPU*. The network is idle while it works.

If we did these one after another, each half would sit still while the other worked. By making the downloaders **producers** and the parsers **consumers**, and putting a queue between them, the two halves overlap. While one thread is waiting for a download, another thread is already parsing something that arrived earlier.

---

## 3. How The Whole System Works

```mermaid
flowchart TD
    U([User opens the web page]) --> F[Fills in query, paper count,<br/>fetch threads, extract threads]
    F -->|POST /api/jobs| JM[JobManager]

    JM -->|hands the job to a<br/>background thread| BG[Runner thread pool<br/>ExecutorService, 4 threads]
    JM -->|returns a jobId<br/>straight away| POLL[Browser polls<br/>/api/jobs/id/status<br/>every 400ms]

    BG --> P1

    subgraph PIPE [The Pipeline - the concurrent part]
        direction TB
        P1[STAGE 1 - SEARCH<br/>One API call on one thread.<br/>Nothing to parallelise here.]
        P1 --> P2[STAGE 2 - FETCH<br/>Fetch thread pool<br/>PRODUCERS]
        P2 -->|queue.put| Q[[BLOCKING QUEUE<br/>capacity 32]]
        Q -->|queue.take| P3[STAGE 3 - EXTRACT<br/>Extract thread pool<br/>CONSUMERS]
        P3 --> AGG[(Aggregator<br/>ConcurrentHashMap<br/>shared tally)]
    end

    AGG --> RES[Build JobResult:<br/>ranked list + matrix]
    RES --> DONE[state = DONE]
    POLL -.reads counters.-> DONE
    DONE --> OUT([Charts on screen<br/>+ CSV / JSON download])

    style Q fill:#2d3748,color:#fff
    style AGG fill:#2d3748,color:#fff
    style PIPE fill:#f7fafc,stroke:#4a5568
```

**Reading the diagram:** the user's request never waits for the work. `JobManager` puts the job on a background thread and immediately returns a job ID, so the browser can start polling for progress. Everything inside the dashed box is where our threads live.

---

## 4. The Subsystems

### 4.1 Stage 1 — Search (one thread, on purpose)

We ask one API for a list of papers. This is a **single call**, so there is nothing to run in parallel. We deliberately left it sequential rather than adding threads that would do nothing.

- **Question 1** uses **OpenAlex**, because it returns the abstract inline with the search result.
- **Question 2** uses **arXiv**, because we need the actual PDF file.

```java
// Pipeline.java
PaperSource source = isFeatures
        ? new OpenAlexSource(http, email)
        : new ArxivSource(http);

// Stage 1: one call, on this thread. Nothing to parallelise here.
List<Paper> papers = source.search(job.query, job.paperCount);
job.found.set(papers.size());
```

One detail worth explaining: OpenAlex does not store abstracts as normal text. It stores them upside-down as `{word: [positions]}` to save space. We rebuild the sentence by putting every word back at its position, using a `TreeMap` so the positions come out sorted:

```java
// OpenAlexSource.java
Map<Integer, String> byPosition = new TreeMap<>();
Iterator<Map.Entry<String, JsonNode>> it = inverted.fields();
while (it.hasNext()) {
    Map.Entry<String, JsonNode> e = it.next();
    for (JsonNode pos : e.getValue()) {
        byPosition.put(pos.asInt(), e.getKey());
    }
}
return String.join(" ", byPosition.values());
```

### 4.2 Stage 2 — Fetch (the producers)

A pool of threads downloads the papers. Each thread does its work and then **puts** the finished paper on the queue.

```java
// Pipeline.java
for (Paper p : papers) {
    fetchPool.submit(() -> {
        if (job.cancelled) return;
        try {
            fetchOne(p, isFeatures);
            job.fetched.incrementAndGet();
            // put() blocks when the queue is full - this is where a fast
            // fetcher waits for the extractors to catch up.
            queue.put(p);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            // One bad paper must not end the job.
            job.failed.incrementAndGet();
        }
    });
}
```

Two decisions here that we want to point out:

1. **One bad paper must not kill the job.** If a PDF is corrupt or a server times out, we count it as failed and carry on. Without that `catch`, one broken paper out of thirty would end the whole run.
2. **We check `job.cancelled` before starting work**, so pressing Stop in the browser actually stops things instead of waiting for all thirty downloads to finish.

### 4.3 The Blocking Queue and the Poison Pill

This is the heart of the project, so we are giving it its own section and its own flowchart.

**The problem.** Producers and consumers run at different speeds. Two things can go wrong:

- If producers are **faster**, unfinished work piles up in memory until the program runs out of it.
- When the producers **finish**, the consumers are still sitting in `queue.take()` waiting for work that will never arrive. They would wait forever.

**Our two solutions:**

| Problem | What we used | Why |
|---|---|---|
| Producers outrun consumers | `ArrayBlockingQueue` with capacity 32 | When the queue is full, `put()` **blocks**. The fast producer is forced to wait. This is called *backpressure*. |
| Consumers wait forever at the end | **Poison pill** — a fake `Paper` object | After the last real paper, we add one fake paper per consumer. A consumer that sees it knows to stop. |

```mermaid
flowchart TD
    START([Fetch pool finishes<br/>all real papers]) --> SHUT[fetchPool.shutdown<br/>awaitTermination]
    SHUT --> PILLS[Put ONE poison pill<br/>per extract thread<br/>onto the queue]

    PILLS --> Q[[QUEUE<br/>P1 P2 POISON POISON POISON POISON]]

    Q --> T1{Consumer calls<br/>queue.take}
    T1 -->|got a real paper| WORK[extractor.extract paper<br/>extracted.incrementAndGet]
    WORK --> T1
    T1 -->|got POISON| EXIT[return - thread ends<br/>finally: done.countDown]

    EXIT --> LATCH{CountDownLatch<br/>reached zero?}
    LATCH -->|no, still waiting| WAITING[Main thread stays<br/>blocked on await]
    LATCH -->|yes, all threads done| GO([Main thread continues<br/>and builds the result])

    style Q fill:#2d3748,color:#fff
    style EXIT fill:#742a2a,color:#fff
    style GO fill:#22543d,color:#fff
```

**Why one pill per consumer?** This is the part reviewers usually ask about. A thread that takes a pill **returns immediately without taking another one.** So each pill is consumed by exactly one thread, and every thread gets exactly one. If we had added only a single pill, one thread would exit and the rest would wait forever.

Here is the actual code. The pill is just a `Paper` with a name no real paper would have:

```java
// Pipeline.java
/**
 * Sentinel that tells an extract worker to stop.
 *
 * One is queued per worker after the last real paper. A worker that takes a
 * pill exits without consuming anyone else's, so every thread gets exactly
 * one and the pool drains cleanly. The alternative - interrupting threads -
 * risks killing a worker mid-parse.
 */
private static final Paper POISON = new Paper("__POISON__", "", null, "");
```

```java
// Pipeline.java - the consumer loop
private void consume(Job job, BlockingQueue<Paper> queue, Extractor extractor, CountDownLatch done) {
    try {
        while (true) {
            Paper p = queue.take();     // blocks until something arrives
            if (p == POISON) return;    // our signal to stop
            if (job.cancelled) continue;
            try {
                extractor.extract(p);
                job.extracted.incrementAndGet();
            } catch (Exception e) {
                job.failed.incrementAndGet();
            }
        }
    } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
    } finally {
        done.countDown();               // always runs, even on failure
    }
}
```

We chose the poison pill over the obvious alternative — calling `shutdownNow()` to interrupt the threads — because interrupting a thread in the middle of parsing a PDF would leave that paper half-processed. The pill lets every worker finish what it is holding and then leave cleanly.

Note the `finally` block. `countDown()` runs whether the thread exits normally or by an exception. If we had put it after the loop instead, a crashed thread would never count down and the main thread would hang forever.

### 4.4 Stage 3 — Extract (the consumers)

The consumers do the actual reading. Which reader we use depends on the question:

**Question 1 — `FeatureExtractor`.** We check the title and abstract against a vocabulary of sixteen features we defined ourselves in `features.json`. We want to be clear about what this is: **it is keyword matching, not understanding.** We keep the vocabulary in a visible, editable file precisely so it can be inspected rather than trusted.

```java
// FeatureExtractor.java
@Override
public void extract(Paper paper) {
    String text = paper.searchableText();
    for (Feature f : vocabulary) {
        if (matches(text, f)) {
            aggregator.record(f.name(), paper.id);
        }
    }
}

/** Present if any one phrase appears. Phrases are already lowercase. */
public static boolean matches(String lowercasedText, Feature f) {
    for (String phrase : f.phrases()) {
        if (lowercasedText.contains(phrase)) return true;
    }
    return false;
}
```

A sample from our vocabulary file:

```json
{
  "name": "Anonymous reporting",
  "phrases": ["anonymous", "anonymity", "anonymous report",
              "without revealing identity", "identity protection",
              "confidential report", "whistleblow"]
}
```

**Question 2 — `HeadingExtractor`.** We open the PDF with PDFBox, read the text, and look for section headings. The important helper is the **normaliser**, which makes `"3.1 Related Works"`, `"Related Work"` and `"RELATED WORK"` all count as the same thing. Without it, the ranking would be meaningless because every spelling would be its own row.

```java
// HeadingNormaliser.java
/** e.g. "3.1.2 Model Architecture" - the numbered form, the reliable signal. */
private static final Pattern NUMBERED =
        Pattern.compile("^\\s*(\\d+(\\.\\d+)*)[.)]?\\s+([A-Z][A-Za-z0-9 ,:\\-]{2,60})\\s*$");
```

We also stop reading once we hit the references section, because citation titles look enough like headings to pollute the results:

```java
// HeadingExtractor.java
private static final Set<String> TAIL_MARKERS =
        Set.of("references", "bibliography", "acknowledgements", "acknowledgments");
...
if (TAIL_MARKERS.contains(h.name())) break;
```

### 4.5 The Aggregator — where all threads meet

Every extract thread writes its findings into **one shared object**. This is the classic place where concurrent programs go wrong, so it is worth showing exactly how we avoided a lock.

```java
// Aggregator.java
private final Map<String, Set<String>> hits = new ConcurrentHashMap<>();

/**
 * computeIfAbsent plus newKeySet is the whole trick: the map creates the set
 * atomically for the first thread to arrive, and every later thread adds to
 * that same concurrent set. No synchronized block, no lost entries.
 */
public void record(String item, String paperId) {
    hits.computeIfAbsent(item, k -> ConcurrentHashMap.newKeySet()).add(paperId);
}
```

Two things make this safe without us writing a single `synchronized` block:

1. `computeIfAbsent` is **atomic**. If four threads all find "Anonymous reporting" at the same moment, only one of them creates the set. The other three receive the set that was just created. Without this, threads could each build their own set and three of the four results would vanish.
2. We store **paper IDs in a Set**, not a running counter. This means a paper that says "GPS" four times still counts once, and we get that for free instead of writing extra bookkeeping.

### 4.6 The Job subsystem — reporting progress safely

While the pipeline runs on worker threads, the browser is asking "how far along are you?" on *completely different* HTTP threads. Two sets of threads touching the same fields, with no lock between them.

```java
// Job.java
// volatile: written by the worker thread, read by HTTP threads. Without it
// a poller can keep seeing RUNNING forever after the job has finished.
public volatile State state = State.QUEUED;

public final AtomicInteger found = new AtomicInteger();
public final AtomicInteger fetched = new AtomicInteger();
public final AtomicInteger extracted = new AtomicInteger();
public final AtomicInteger failed = new AtomicInteger();

/** Set by the UI's stop button; workers check it between items. */
public volatile boolean cancelled;
```

`fetched.incrementAndGet()` is called by six fetch threads at once. If it were a plain `int fetched++`, we would lose counts, because `++` is really three separate steps (read, add, write) and two threads can interleave inside it.

---

## 5. Every Concurrency Primitive We Used

This table is a map of the whole project for anyone reviewing it.

| Primitive | Where we used it | What it does, in plain words |
|---|---|---|
| `ExecutorService` | `Pipeline.java:98-99`, `JobManager.java:25` | A pool of reusable threads. We hand it tasks; it decides which thread runs them. Cheaper than making a new thread per paper. |
| `ArrayBlockingQueue` | `Pipeline.java:97` | A box with a fixed number of slots. If it is full, the writer waits. If it is empty, the reader waits. This is what connects our producers to our consumers. |
| **Poison pill** | `Pipeline.java:38`, `131` | A fake item meaning "stop". One per consumer, added after the real work, so every consumer shuts down cleanly. |
| `CountDownLatch` | `Pipeline.java:103`, `135` | A counter the main thread waits on. Each consumer counts down by one as it exits. When it hits zero, the main thread wakes up knowing everyone is truly finished. |
| `Semaphore` | `HttpFetcher.java:90` | A bouncer holding a fixed number of tickets. A thread must take a ticket before making a request and give it back after. We set it to **3**, so we never hit one website with more than 3 requests at once. |
| `ConcurrentHashMap` | `Aggregator.java:19`, `JobManager.java:18` | A map many threads can write to at the same time without corrupting it. |
| `AtomicInteger` | `Job.java:31-34` | A counter that is safe to increment from many threads. `++` on a normal `int` loses counts. |
| `volatile` | `Job.java:28`, `41` | Guarantees that when one thread writes a value, other threads actually *see* it, instead of reading a stale cached copy. |
| `synchronized` | `HttpFetcher.java:132` | A plain lock. We used it in exactly one place, for the rate-limit clock. |

### The Semaphore, explained a bit more

We were downloading from free public APIs run by universities. If our 6-thread pool opened 6 connections to arXiv at once, that is exactly the behaviour their rate limiting exists to stop. So every outbound request passes through one gate:

```java
// HttpFetcher.java
/** One semaphore per hostname, created on first use. */
private final Map<String, Semaphore> hostLimits = new ConcurrentHashMap<>();

private <T> T withPoliteness(String url, Call<T> call) throws IOException, InterruptedException {
    String host = URI.create(url).getHost();
    Semaphore limit = hostLimits.computeIfAbsent(host, h -> new Semaphore(permitsPerHost, true));

    limit.acquire();          // take a ticket, or wait until one is free
    try {
        ...
        return call.run();
    } finally {
        limit.release();      // always give the ticket back
    }
}
```

Two details we thought about:

- The semaphore is created with `true` for **fairness**, so threads are served in the order they arrived and no thread is starved.
- `release()` sits in a `finally`. If a download throws, the ticket still goes back. Without this, a few failures would permanently shrink our permits until the program deadlocked.

### The one place we used `synchronized`

arXiv asks for about one API request every 3 seconds. Working out "has enough time passed?" is a read-then-write, so two threads could both read the same old timestamp and both decide it was safe to go.

```java
// HttpFetcher.java
private void throttle(String host) throws InterruptedException {
    Object lock = hostClocks.computeIfAbsent(host, h -> new Object());
    long wait;
    synchronized (lock) {
        long now = System.currentTimeMillis();
        long last = lastCallAt.getOrDefault(host, 0L);
        wait = Math.max(0, arxivDelayMs - (now - last));
        lastCallAt.put(host, now + wait);
    }
    if (wait > 0) Thread.sleep(wait);
}
```

Note that `Thread.sleep()` is **outside** the lock. If we slept while holding it, every other thread would be blocked for the whole 3 seconds instead of just booking its own slot and waiting in parallel.

---

## 6. Results — Question 1: Features of Crime-Reporting Systems

**Run settings:** query `online crime reporting system` · 30 papers · 6 fetch threads · 4 extract threads · source OpenAlex
**Outcome:** 30 papers found, 30 extracted, **0 failed**. 11 distinct features detected across 18 papers.

We tested four different queries before settling on this one. `online crime reporting system` gave the best result (18 of 30 papers had at least one feature); the broader `crime reporting system` pulled in papers about crime *statistics* rather than reporting *systems*.

### Features ranked by number of systems having them

```
Anonymous reporting                   ████████████████████████  8   26.7%
Machine learning or prediction        ███████████████           5   16.7%
Analytics and statistics              █████████                 3   10.0%
Report status tracking and feedback   █████████                 3   10.0%
Encryption and privacy protection     ██████                    2    6.7%
User authentication and verification  ██████                    2    6.7%
Crime type classification             ███                       1    3.3%
Media evidence upload                 ███                       1    3.3%
Multi-language support                ███                       1    3.3%
Police or admin dashboard             ███                       1    3.3%
SMS or USSD channel                   ███                       1    3.3%
```

| Rank | Feature | Systems | % of papers |
|---:|---|---:|---:|
| 1 | Anonymous reporting | 8 | 26.7% |
| 2 | Machine learning or prediction | 5 | 16.7% |
| 3 | Analytics and statistics | 3 | 10.0% |
| 4 | Report status tracking and feedback | 3 | 10.0% |
| 5 | Encryption and privacy protection | 2 | 6.7% |
| 6 | User authentication and verification | 2 | 6.7% |
| 7 | Crime type classification | 1 | 3.3% |
| 8 | Media evidence upload | 1 | 3.3% |
| 9 | Multi-language support | 1 | 3.3% |
| 10 | Police or admin dashboard | 1 | 3.3% |
| 11 | SMS or USSD channel | 1 | 3.3% |

**What this says.** Anonymous reporting is the most common feature by a clear margin. That makes sense — the main reason people do not report crime is fear of being identified, so it is the problem most of these papers set out to solve. The presence of machine learning in second place reflects how recent the sample is.

### Presence matrix (sample)

This is the paper-against-feature matrix the question asked for. Showing 10 of the 18 papers that matched at least one feature:

| Paper ID | Title (truncated) | Features detected |
|---|---|---|
| W4400799157 | ONLINE CRIME REPORTING SYSTEM | Encryption and privacy protection; Anonymous reporting |
| W4390874344 | Online Crime Reporting System for Digital Forensics | Crime type classification; Machine learning or prediction; Police or admin dashboard |
| W4401484030 | Design and Implementation of Online Crime Report Sys… | Multi-language support; Analytics and statistics; Anonymous reporting |
| W4246494604 | Web Based Online Crime Reporting System using Asp.Ne… | Report status tracking and feedback |
| W4394064061 | Enhancing Public Safety With Online Crime Reporting… | Anonymous reporting |
| W2406908035 | Extracting crime information from online newspaper a… | Machine learning or prediction |
| W2074792142 | Reporting On-Campus Crime Online: User Intention to… | Anonymous reporting |
| W2105148348 | Crime Information Extraction from Police and Witness… | Anonymous reporting |
| W2113965350 | Natural Language Processing and e-Government: Extrac… | Anonymous reporting; SMS or USSD channel |
| W4411765301 | Digital crime Reporting FIR Management and Online Co… | Report status tracking and feedback; Media evidence upload; User authentication and verification |

---

## 7. Results — Question 2: Sub-headings in Deep Learning Papers

**Run settings:** query `deep learning` · 16 papers · 6 fetch threads · 4 extract threads · source arXiv (PDF download)
**Outcome:** 16 papers found, 16 extracted, **0 failed**. **120 distinct headings** found — 49 at top level, 71 at sub-heading level.

### Top-level headings, ranked

```
introduction        ███████████████████████████████  7   43.8%
abstract            ██████████████████████████       6   37.5%
conclusion          █████████████                    3   18.8%
analysis            ████                             1    6.3%
data and methods    ████                             1    6.3%
discussion          ████                             1    6.3%
deep learning algorithm  ████                        1    6.3%
```

| Rank | Heading | Papers | % of papers |
|---:|---|---:|---:|
| 1 | introduction | 7 | 43.8% |
| 2 | abstract | 6 | 37.5% |
| 3 | conclusion | 3 | 18.8% |
| 4= | analysis | 1 | 6.3% |
| 4= | data and methods | 1 | 6.3% |
| 4= | discussion | 1 | 6.3% |
| 4= | deep learning algorithm | 1 | 6.3% |

**What this says, honestly.** The expected shape is there — `introduction`, `abstract` and `conclusion` are the three most shared headings, which is what we would expect from academic papers. But the numbers are lower than they should be. Only 43.8% of papers show an `introduction`, when in reality close to every paper has one.

**We know why, and we are not going to hide it.** Our heading detection relies on *numbered* headings (`3.1 Model Architecture`) or on an unnumbered line matching a list of section names we already know. Many arXiv papers use unnumbered headings in a larger font — a visual signal that PDFBox's plain text output does not preserve. Those papers slip through. The long tail of 120 headings also contains noise we can see in the raw output, such as `convolutional neural networks 44`, where a page number has been glued onto the heading text.

This is a limitation of our pattern matching, not of our concurrency. We are reporting the real numbers rather than tuning the vocabulary until the chart looked better.

---

## 8. Performance — Threaded vs Single-Threaded

This is the measurement the assignment asked for, and it is where we learned the most, because **our first results were not the ones we expected.**

Every job can be run a second time in single-threaded mode. The comparison run **reuses the same search results**, so both modes do identical work and the only variable is the concurrency.

```java
// Pipeline.java
// The comparison run reuses the same search results, so both modes do
// identical work and the only variable is the concurrency.
if (job.sequential && !job.cancelled) {
    Aggregator seqAgg = new Aggregator();
    long seqStart = System.currentTimeMillis();
    runSequential(job, papers, seqAgg, isFeatures);
    result.sequentialMs = System.currentTimeMillis() - seqStart;
    if (concurrentMs > 0) {
        result.speedup = Math.round((result.sequentialMs / (double) concurrentMs) * 10.0) / 10.0;
    }
}
```

### What we measured in the full pipeline

| Run | Papers | Concurrent | Sequential | Speedup |
|---|---:|---:|---:|---:|
| Question 1 (OpenAlex) | 30 | 7 ms | 3 ms | **0.4×** |
| Question 2 (arXiv), first run | 10 | 8,175 ms | 9,917 ms | **1.2×** |
| Question 2 (arXiv), second run | 16 | 294,964 ms | 289,493 ms | **1.0×** |

**Threads made Question 1 slower, and barely helped Question 2.** We had to explain that rather than pretend otherwise.

**Why Question 1 shows 0.4×.** OpenAlex returns the abstract inline with the search result, so our fetch stage has *nothing to download*:

```java
// Pipeline.java
private void fetchOne(Paper p, boolean isFeatures) throws Exception {
    if (isFeatures) return;                      // <- Question 1 exits here
    Path pdf = http.download(p.sourceUrl, "serpminer-");
    p.pdfPath = pdf.toString();
}
```

With no network wait and keyword matching that takes microseconds, the entire job is 7 milliseconds. Creating two thread pools and a queue costs more than the work itself. **This is a real lesson: concurrency is not free, and below a certain amount of work the setup cost dominates.**

**Why Question 2 shows only 1.0×–1.2×.** Our semaphore caps us at **3 concurrent connections per host**, and arXiv throttles heavily on top of that. We could watch it happen in the live counters — `fetched` stuck at 3 for over 80 seconds at one point. When the remote server is the bottleneck, adding threads on our side changes nothing. The gap between the 10-paper run (8 seconds) and the 16-paper run (295 seconds) is arXiv's throttling, not our code.

### Isolating the CPU-bound stage

The pipeline numbers above are dominated by the network, which hides whether our threading works at all. So we ran a separate controlled experiment: we downloaded **10 real arXiv PDFs once** (34 MB total), then parsed them with our own `HeadingExtractor` using different thread counts. **No network involved** — only the CPU-bound parsing stage.

Machine: **4 CPU cores.** Best of 3 runs after a warm-up pass. The harness is in the repository at `src/test/java/serpminer/bench/ExtractBench.java`.

```
1 thread   ██████████████████████████████████████  2314 ms   1.00×
2 threads  ████████████████████████                1482 ms   1.56×
4 threads  ████████████████████                    1263 ms   1.83×  ← best
8 threads  ███████████████████████                 1449 ms   1.60×
```

| Threads | Time | Speedup |
|---:|---:|---:|
| 1 | 2,314 ms | 1.00× |
| 2 | 1,482 ms | 1.56× |
| 4 | 1,263 ms | **1.83×** |
| 8 | 1,449 ms | 1.60× |

**This is the textbook result.** Speedup climbs as we add threads, peaks at **4 threads on a 4-core machine**, and then *gets worse* at 8 because the threads start competing for the same 4 cores and the operating system wastes time switching between them.

It also shows why we did not reach a perfect 4× at 4 threads. Part of the work — reading the file, and the parts of PDFBox that cannot overlap — stays sequential. That is Amdahl's law: the sequential portion sets a ceiling no number of threads can break through.

**Our overall conclusion on performance:** our concurrency works, and we can prove it with the 1.83× measurement. In the full pipeline it is hidden because we are polite to the servers we depend on. We consider that the right trade-off — we would rather cap ourselves at 3 connections and report an honest 1.0× than hammer a free public API for a better-looking number.

---

## 9. What We Would Fix Next

Being straight about the weak points:

1. **Heading detection misses unnumbered headings.** Papers that mark sections with font size rather than numbers slip past our pattern. Reading font size from PDFBox instead of plain text would fix this, and would raise the `introduction` figure much closer to 100%.
2. **Page numbers leak into heading names** (`convolutional neural networks 44`). A cleanup step stripping trailing digits would remove most of this noise.
3. **Feature detection is keyword matching.** A paper that says "we do not support anonymous reporting" would still be counted as having it. We accepted this because the vocabulary is visible and checkable, which we prefer to a method nobody can inspect.
4. **Question 1 gains nothing from threads.** Since OpenAlex needs no second network call, the threading is genuine but pointless there. It earns its place only in Question 2.

---

## 10. How To Run It

```bash
./run.sh                 # builds with Maven and starts on port 8080
```

Then open **http://localhost:8080**, choose an analysis, set the query and thread counts, and press run. Results can be downloaded as CSV or JSON.

```
serp-miner running at  http://localhost:8080
press Ctrl-C to stop
```

### Where each part lives

| File | What it holds |
|---|---|
| `job/Pipeline.java` | The whole concurrent pipeline — pools, queue, poison pill, latch |
| `job/Job.java` | Live counters (`AtomicInteger`, `volatile`) |
| `job/JobManager.java` | Runs jobs in the background so HTTP returns instantly |
| `net/HttpFetcher.java` | Semaphore, rate limiting, retries |
| `agg/Aggregator.java` | The shared tally (`ConcurrentHashMap`) |
| `extract/FeatureExtractor.java` | Question 1 reader |
| `extract/HeadingExtractor.java` | Question 2 reader |
| `extract/HeadingNormaliser.java` | Makes "Related Works" and "Related Work" the same |
| `resources/features.json` | Our 16-feature vocabulary |

---

## 11. Summary

We built a multithreaded SERP analysis tool that answers both questions we were set. It searches an academic API, downloads and reads papers in parallel using a **producer–consumer pipeline**, and produces ranked tables, charts, and a presence matrix.

The concurrency uses a **fixed thread pool** for each stage, a **bounded blocking queue** for backpressure, a **poison pill** for clean shutdown, a **countdown latch** so the main thread knows when every worker has truly finished, a **semaphore** to stay polite to the servers we query, and **atomic counters with a concurrent map** so shared state is never corrupted.

For Question 1 we found **anonymous reporting** to be the most common feature, present in 8 of 30 systems. For Question 2 we found **introduction, abstract and conclusion** to be the most shared headings across 16 deep learning papers, out of 120 distinct headings in total.

We measured our threading honestly. In the full pipeline it gives between 0.4× and 1.2×, because the network and our own politeness limits are the bottleneck. In a controlled test of the CPU-bound parsing stage it gives a clean **1.83× on 4 cores**, peaking exactly at the core count and degrading beyond it — which is the behaviour concurrency theory predicts.
