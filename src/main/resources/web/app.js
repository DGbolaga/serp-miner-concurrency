// Front end for serp-miner. Submits a job, polls its status every 400ms, then
// renders the ranked chart, the presence matrix, and the paper list.

const $ = (id) => document.getElementById(id);

const DEFAULT_QUERIES = {
  features: "crime reporting system mobile application",
  headings: "deep learning",
};

let jobId = null;
let poller = null;

// ------------------------------------------------------------------ controls

$("analysis").addEventListener("change", (e) => {
  $("query").value = DEFAULT_QUERIES[e.target.value] ?? "";
});

$("controls").addEventListener("submit", (e) => {
  e.preventDefault();
  start();
});

$("stop").addEventListener("click", () => {
  if (jobId) fetch(`/api/jobs/${jobId}/stop`, { method: "POST" });
});

$("csv").addEventListener("click", () => download("csv"));
$("json").addEventListener("click", () => download("json"));

function download(format) {
  if (jobId) window.location = `/api/jobs/${jobId}/export?format=${format}`;
}

// ---------------------------------------------------------------- job cycle

async function start() {
  const body = {
    analysis: $("analysis").value,
    query: $("query").value.trim(),
    paperCount: Number($("paperCount").value),
    fetchThreads: Number($("fetchThreads").value),
    extractThreads: Number($("extractThreads").value),
    sequential: $("sequential").checked,
  };

  showError(null);
  $("empty").hidden = true;
  $("results").hidden = true;
  $("running").hidden = false;
  $("run").disabled = true;
  $("stop").hidden = false;
  setCounters({ found: 0, fetched: 0, extracted: 0, failed: 0 });
  $("progress").style.width = "0%";
  $("running-note").textContent = "Searching…";

  try {
    const res = await fetch("/api/jobs", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    });
    if (!res.ok) throw new Error(await res.text());
    jobId = (await res.json()).jobId;
    poller = setInterval(poll, 400);
  } catch (err) {
    finish();
    showError(err.message || "Could not start the job.");
  }
}

async function poll() {
  try {
    const s = await (await fetch(`/api/jobs/${jobId}/status`)).json();
    setCounters(s);

    const total = Math.max(1, s.found);
    $("progress").style.width = `${Math.min(100, (s.extracted / total) * 100)}%`;
    $("running-note").textContent =
      s.found === 0 ? "Searching…" : `${s.extracted} of ${s.found} papers processed`;

    if (s.state === "DONE") {
      finish();
      loadResults();
    } else if (s.state === "FAILED") {
      finish();
      showError(explain(s.error));
    }
  } catch {
    // A single dropped poll is not worth surfacing; the next one will recover.
  }
}

function finish() {
  clearInterval(poller);
  poller = null;
  $("running").hidden = true;
  $("run").disabled = false;
  $("stop").hidden = true;
}

async function loadResults() {
  const res = await fetch(`/api/jobs/${jobId}/results`);
  if (!res.ok) return showError(await res.text());
  render(await res.json());
}

// ------------------------------------------------------------------ render

function render(r) {
  $("results").hidden = false;

  const unit = r.analysis === "features" ? "features" : "headings";
  $("summary-title").textContent =
    `${r.ranked.length} distinct ${unit} across ${r.found} papers`;
  $("summary-sub").textContent =
    `${r.analysis === "features" ? "Analysis A · crime-reporting features" : "Analysis B · paper structure"} · query "${r.query}" · ${r.fetchThreads} fetch threads, ${r.extractThreads} extract threads`;

  const bits = [`Threaded <b>${fmtMs(r.elapsedMs)}</b>`];
  if (r.sequentialMs != null) {
    bits.push(`Single threaded <b>${fmtMs(r.sequentialMs)}</b>`);
    if (r.speedup) bits.push(`<b>${r.speedup}x faster than single threaded</b>`);
  }
  if (r.failed > 0) bits.push(`<span style="color:var(--signal)">${r.failed} failed</span>`);
  $("timing").innerHTML = bits.map((b) => `<span>${b}</span>`).join("");

  drawBars(r.ranked, r.found - r.failed);

  if (r.analysis === "features" && r.matrix.length) {
    $("matrix-block").hidden = false;
    drawMatrix(r);
  } else {
    $("matrix-block").hidden = true;
  }

  drawPapers(r.papers);
}

/** Hand-written SVG. One row per item, all bars sharing a baseline grid. */
function drawBars(ranked, denominator) {
  const rows = ranked.slice(0, 30);
  if (!rows.length) {
    $("chart").innerHTML = `<p class="muted">Nothing matched.</p>`;
    return;
  }

  const rowH = 24;
  const labelW = 260;
  const valueW = 92;
  const width = 1040;
  const barMax = width - labelW - valueW;
  const max = Math.max(...rows.map((r) => r.count), 1);
  const height = rows.length * rowH + 8;

  const parts = rows.map((r, i) => {
    const y = i * rowH + 4;
    const w = Math.max(1, (r.count / max) * barMax);
    const delay = Math.min(i * 12, 240);
    return `
      <text class="bar-label" x="0" y="${y + 12}">${escape(clip(r.name, 34))}</text>
      <rect class="bar-track" x="${labelW}" y="${y + 3}" width="${barMax}" height="12" rx="2"></rect>
      <rect class="bar-rect"  x="${labelW}" y="${y + 3}" width="${w}" height="12" rx="2"
            style="animation-delay:${delay}ms"></rect>
      <text class="bar-sub" x="${labelW + barMax + 8}" y="${y + 12}">${r.count} · ${r.percentage}%</text>`;
  });

  $("chart").innerHTML =
    `<svg class="bars" viewBox="0 0 ${width} ${height}" role="img"
          aria-label="Ranked by number of papers, out of ${denominator}">${parts.join("")}</svg>`;
}

/** The signature element: papers down, features across, labels at 45 degrees. */
function drawMatrix(r) {
  const cols = r.columns;
  const head = cols.map((c) => `<th class="col"><span>${escape(c)}</span></th>`).join("");

  const body = r.matrix.map((row) => {
    const have = new Set(row.featureNames);
    const cells = cols
      .map((c) => `<td><div class="cell${have.has(c) ? " on" : ""}" title="${escape(c)}"></div></td>`)
      .join("");
    return `<tr><th class="row" title="${escape(row.title)}">${escape(clip(row.title, 52))}</th>${cells}</tr>`;
  }).join("");

  $("matrix").innerHTML =
    `<table class="matrix"><thead><tr><th class="row"></th>${head}</tr></thead><tbody>${body}</tbody></table>`;
}

function drawPapers(papers) {
  const rows = papers.map((p) => `
    <tr>
      <td>${escape(p.id)}</td>
      <td class="title">${escape(p.title)}</td>
      <td>${p.year ?? "—"}</td>
      <td><a href="${escape(p.sourceUrl)}" target="_blank" rel="noopener">open</a></td>
    </tr>`).join("");

  $("papers").innerHTML =
    `<thead><tr><th>ID</th><th>Title</th><th>Year</th><th>Source</th></tr></thead><tbody>${rows}</tbody>`;
}

// ------------------------------------------------------------------ helpers

function setCounters(s) {
  $("c-found").textContent = s.found ?? 0;
  $("c-fetched").textContent = s.fetched ?? 0;
  $("c-extracted").textContent = s.extracted ?? 0;
  $("c-failed").textContent = s.failed ?? 0;
}

/** Turn a backend message into something that says what to do about it. */
function explain(error) {
  const e = (error || "").toLowerCase();
  if (e.includes("no papers")) {
    return "The search returned no papers. Try a broader query or a different analysis.";
  }
  if (e.includes("arxiv") || e.includes("export.arxiv")) {
    return "arXiv did not respond. Check your connection and try again, or lower the paper count.";
  }
  if (e.includes("openalex") || e.includes("api.openalex")) {
    return "OpenAlex did not respond. Check your connection and try again.";
  }
  if (e.includes("timeout") || e.includes("timed out")) {
    return "The request timed out. Lower the paper count and try again.";
  }
  return error || "Something went wrong. Try again with a smaller paper count.";
}

function showError(msg) {
  const el = $("error");
  if (!msg) { el.hidden = true; return; }
  el.textContent = msg;
  el.hidden = false;
}

const fmtMs = (ms) => (ms < 1000 ? `${ms} ms` : `${(ms / 1000).toFixed(1)} s`);
const clip = (s, n) => (s && s.length > n ? s.slice(0, n - 1) + "…" : s || "");
const escape = (s) =>
  String(s ?? "").replace(/[&<>"']/g, (c) =>
    ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
