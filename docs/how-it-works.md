# Assignment 1: scope in plain terms

## What the program does

Search engines give you titles, links, and a snippet. That is fine for browsing
and useless for research. If I want to know what features crime-reporting
systems actually have, I have to open thirty papers and read them myself.

So the program does that reading for me. It queries an academic search API,
pulls back a set of papers, reads each one, extracts structured information, and
counts it up across the whole set. The output is a ranked table and a chart, not
a list of links.

It runs as a small website. I type a query, choose how many papers and how many
threads, press run, and watch the counters move while the workers fetch and
parse. When it finishes I get the results on screen and can download them as
CSV or JSON.

## Two analyses

**Analysis A, crime-reporting systems.** Search for papers describing
crime-reporting systems. For each paper, check which of sixteen known features
the system has: anonymous reporting, GPS tagging, photo upload, SMS fallback,
panic button, and so on. Build a matrix of papers against features. Rank the
features by how many systems have them. That ranking is what the question means
by "categorise the features in order of numbers of systems having the feature."

**Analysis B, deep learning papers.** Search arXiv for deep learning papers,
download the PDFs, pull out the section and sub-section headings, normalise them
so that "Related Works" and "Related Work" count as the same thing, and count
how many papers use each one. The result says something like "every paper has an
Introduction, 91 percent have Related Work, only 34 percent have Limitations."

Same pipeline both times. Only the extraction step differs.

## Where the concurrency is

This is a concurrency assignment, so the pipeline is the point.

Fetching thirty papers means thirty network calls. Done one after another that
is slow, and almost all of the time is spent waiting rather than computing.
Doing them in parallel is the obvious win. The program runs three stages:

1. Search. Ask the API for the list of papers.
2. Fetch. A pool of threads downloads them.
3. Extract. A second pool parses each one and records what it found.

A blocking queue sits between fetch and extract, so if extraction falls behind,
the fetchers block instead of piling up unbounded work in memory. A semaphore
caps how many requests hit any single host at once, so I am not hammering
arXiv. A concurrent map collects the counts from all worker threads.

The program can also run the same job single threaded, so I can put a real
speedup number in the report instead of asserting that threads are faster.

## What I am not building

Not a search engine and not a crawler. I query existing APIs, OpenAlex and
arXiv, both of which are free and meant to be queried.

Not automatic understanding of the papers. Feature detection is keyword matching
against a vocabulary I define and can show, which is honest about what it does.
Heading detection is pattern matching on numbered section headers. Neither is
machine learning and neither pretends to be.

Not a framework app. The web server is the one built into the JDK. Two
libraries, Jackson for reading JSON and PDFBox for reading PDFs. That is the
whole dependency list.

## Deliverables

- A Java web application I can run with one command
- Both analyses working end to end with at least 10 papers each
- Ranked bar chart and presence matrix for analysis A, ranked bar chart for B
- CSV and JSON export
- A timing comparison of threaded against single threaded
- Documentation explaining each stage
