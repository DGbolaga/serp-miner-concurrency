# serp-miner

A multithreaded Java web application that reads academic papers and reports what
is in them, rather than returning a list of titles and links.

Coursework for a Concurrent Programming module. It answers two questions:

- **Analysis A** — the distinctive features of crime-reporting systems, ranked by
  how many systems have each feature.
- **Analysis B** — the distinct section headings used across deep learning
  papers, ranked by how many papers use each one.

## Running it

```bash
./run.sh
```

That builds with Maven and starts the server on <http://localhost:8080>. Set a
query, a paper count, and the two thread counts, then press run. Progress
counters update while the workers fetch and parse. Results download as CSV or
JSON.

Set `PORT` to use a different port, and `MVN` if `mvn` is not on your path.

## Configuration

`src/main/resources/config.properties` holds the defaults and ships inside the
jar. To override them without rebuilding, drop a `config.properties` beside the
jar — the external file wins.

Set `contact.email` to your own address before running. OpenAlex gives faster
service to requests that identify themselves, and arXiv asks for it as a
courtesy. The local override file is gitignored so the address stays off GitHub.

## How the concurrency works

Three stages. Search runs on one thread, because it is a single API call.
Fetching and extracting each get their own thread pool, joined by a bounded
`ArrayBlockingQueue` so downloading and parsing overlap and a fast fetcher
cannot fill memory. Poison pills shut the consumers down cleanly, a
`CountDownLatch` tells the main thread when every worker has really finished,
and a `Semaphore` caps how many requests hit any one host at once.

Most of that lives in [`Pipeline.java`](src/main/java/serpminer/job/Pipeline.java).

## Documentation

- **[Project report](docs/SERP-Miner-Concurrency-Report.md)** — flowcharts, every
  concurrency primitive explained with the code, measured results, and the
  threaded-vs-sequential timings.
- [Scope and design notes](docs/how-it-works.md)

## Benchmark

`src/test/java/serpminer/bench/ExtractBench.java` measures how the parsing stage
scales with thread count, using PDFs already on disk so the network is out of
the picture.

```bash
mvn test-compile
java -cp target/serp-miner.jar:target/test-classes \
     serpminer.bench.ExtractBench <directory-of-pdfs>
```

## Dependencies

Jackson for JSON, PDFBox for PDFs, and the HTTP server built into the JDK.
Requires Java 21.
