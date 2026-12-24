// Dashboard for the crawler API. Page titles and text come from crawled websites, so they are
// only ever added with textContent, never as HTML.

const POLL_RUNNING_MS = 1000;
const POLL_IDLE_MS = 3000;
const TOP_PAGES_MS = 10000;
const STATE_LABELS = { RUNNING: 'Running', COMPLETED: 'Finished', STOPPED: 'Stopped', IDLE: 'No crawl yet' };

const $ = id => document.getElementById(id);
const number = new Intl.NumberFormat();

let currentCrawlId = null;
let pollTimer = null;
let pollNumber = 0;

// --- API ---

async function api(path, options) {
  const response = await fetch(path, options);
  const body = await response.json().catch(() => ({}));
  if (!response.ok) {
    throw new Error(body.error || `The server answered with an error (${response.status}).`);
  }
  return body;
}

// --- Live status ---

async function poll() {
  clearTimeout(pollTimer);
  const thisPoll = ++pollNumber;
  let delay = POLL_IDLE_MS;
  try {
    const status = await api('/crawl/status');
    if (thisPoll !== pollNumber) return; // a newer poll has replaced this one
    $('connection-error').hidden = true;
    renderStatus(status);
    if (status.state === 'RUNNING') delay = POLL_RUNNING_MS;
  } catch {
    if (thisPoll !== pollNumber) return;
    $('connection-error').hidden = false;
  }
  pollTimer = setTimeout(poll, delay);
}

function renderStatus(status) {
  const running = status.state === 'RUNNING';
  const idle = status.state === 'IDLE';
  currentCrawlId = status.crawlId ?? null;

  setText('state', STATE_LABELS[status.state] ?? status.state);
  $('state').classList.toggle('running', running);
  $('stop').hidden = !running;
  $('idle-hint').hidden = !idle;
  $('progress').hidden = idle;

  if (!idle) {
    const { pagesIndexed, maxPages } = status;
    setText('indexed', number.format(pagesIndexed));
    setText('max-pages', number.format(maxPages));
    $('meter').setAttribute('aria-valuemax', maxPages);
    $('meter').setAttribute('aria-valuenow', pagesIndexed);
    $('meter-fill').style.width = `${Math.min(100, (pagesIndexed / maxPages) * 100)}%`;
    setText('crawl-summary', summarize(status));

    const seconds = elapsedSeconds(status);
    setText('speed', number.format(Math.round(pagesIndexed / Math.max(seconds, 1) * 60)));
    setText('pending', number.format(status.urlsPending));
    setText('queue', number.format(status.queueDepth));
    setText('failed', number.format(status.pagesFailed));
    setText('blocked', number.format(status.pagesBlockedByRobots));

    $('dead-letters').hidden = status.deadLetterDepth === 0;
    setText('dead-letters', `${number.format(status.deadLetterDepth)} message(s) could not be processed `
      + 'and are in crawl-dead-letter-queue in RabbitMQ.');
  }

  renderIfChanged($('workers'), status.workers, renderWorkers);
  $('no-workers').hidden = status.workers.length > 0;
  renderIfChanged($('recent'), status.recentPages ?? [], renderRecent);
  $('no-recent').hidden = (status.recentPages ?? []).length > 0;
}

function summarize(status) {
  const time = formatDuration(elapsedSeconds(status));
  const seeds = status.seedUrls.join(', ');
  if (status.state === 'RUNNING') return `Crawling ${seeds} for ${time}`;
  if (status.state === 'STOPPED') return `${seeds}, stopped after ${time}`;
  return `${seeds}, finished in ${time} (${finishReason(status)})`;
}

function finishReason(status) {
  if (status.capReached) return 'page limit reached';
  if (status.pagesIndexed > 0) return 'no more links to follow';
  return status.pagesBlockedByRobots > 0
    ? "the site's robots.txt does not allow this page"
    : 'the page could not be loaded';
}

function elapsedSeconds(status) {
  const end = status.finishedAt ? Date.parse(status.finishedAt) : Date.now();
  return Math.max(0, (end - Date.parse(status.startedAt)) / 1000);
}

function formatDuration(seconds) {
  const total = Math.round(seconds);
  return total < 60 ? `${total} s` : `${Math.floor(total / 60)} min ${total % 60} s`;
}

function renderWorkers(workers) {
  const most = Math.max(1, ...workers.map(worker => worker.pagesIndexed));
  return workers.map(worker => {
    const bar = element('div', { className: 'bar' });
    bar.style.width = `${(worker.pagesIndexed / most) * 100}%`;
    return element('tr', {},
      element('td', { textContent: worker.id }),
      element('td', {}, element('span', worker.online
        ? { className: 'online', textContent: 'Online' }
        : { className: 'offline', textContent: 'Offline' })),
      element('td', { className: 'bar-cell' }, bar),
      element('td', { className: 'count', textContent: number.format(worker.pagesIndexed) }));
  });
}

function renderRecent(pages) {
  return pages.map(page => element('li', {},
    pageLink(page),
    element('div', { className: 'meta', textContent: `${page.workerId}, depth ${page.depth}` })));
}

async function pollTopPages() {
  try {
    const pages = await api('/search/top?limit=5');
    renderIfChanged($('top'), pages, renderTopPages);
    $('no-top').hidden = pages.length > 0;
  } catch {
    // The status poll already reports that the API can't be reached
  }
  setTimeout(pollTopPages, TOP_PAGES_MS);
}

function renderTopPages(pages) {
  return pages.map(page => element('li', {},
    pageLink(page),
    element('div', { className: 'meta', textContent: `${page.domain}, ${describePageRank(page.pageRank)}` })));
}

/** PageRank is stored as a multiple of the average page. */
function describePageRank(pageRank) {
  return pageRank == null ? 'PageRank not calculated yet' : `PageRank ${pageRank.toFixed(1)}× average`;
}

// --- Actions ---

$('start-form').addEventListener('submit', async event => {
  event.preventDefault();
  const form = event.target;
  const button = form.querySelector('button');
  $('start-error').hidden = true;
  button.disabled = true;
  try {
    const seedUrl = withScheme(form.seedUrl.value.trim());
    const domains = form.allowedDomains.value.split(/[\s,]+/).filter(Boolean);
    await api('/crawl/start', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        seedUrls: [seedUrl],
        allowedDomains: domains.length ? domains : [hostOf(seedUrl)],
        maxDepth: Number(form.maxDepth.value),
        maxPages: Number(form.maxPages.value),
      }),
    });
    poll();
  } catch (error) {
    $('start-error').textContent = error.message;
    $('start-error').hidden = false;
  } finally {
    button.disabled = false;
  }
});

$('stop').addEventListener('click', async () => {
  $('stop').disabled = true;
  try {
    await api(`/crawl/stop?crawlId=${encodeURIComponent(currentCrawlId)}`, { method: 'POST' });
  } catch {
    // The next poll shows whether the crawl is still running
  } finally {
    $('stop').disabled = false;
    poll();
  }
});

$('search-form').addEventListener('submit', event => {
  event.preventDefault();
  search();
});
$('search-form').ranking.addEventListener('change', search);

async function search() {
  const query = $('search-form').q.value.trim();
  const ranking = $('search-form').ranking.value;
  if (!query) return;
  setText('search-status', 'Searching…');
  try {
    const { results } = await api(`/search?q=${encodeURIComponent(query)}&ranking=${ranking}&limit=20`);
    setText('search-status', results.length
      ? `${results.length} result${results.length === 1 ? '' : 's'}, best match first`
      : `No indexed page mentions "${query}".`);
    $('results').replaceChildren(...results.map(result => renderResult(result, query)));
  } catch (error) {
    $('results').replaceChildren();
    setText('search-status', error.message);
  }
}

function renderResult(result, query) {
  return element('li', {},
    pageLink(result),
    element('p', {}, ...highlight(result.snippet, query)),
    element('div', {
      className: 'meta',
      textContent: `${result.url} (relevance ${result.textScore.toFixed(2)}, ${describePageRank(result.pageRank)})`,
    }));
}

/** Splits text into plain strings and <mark> elements around the search terms. */
function highlight(text, query) {
  const terms = query.split(/\s+/).map(term => term.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'));
  return text.split(new RegExp(`(${terms.join('|')})`, 'gi'))
    .map((part, index) => index % 2 ? element('mark', { textContent: part }) : part);
}

// --- Helpers ---

function pageLink(page) {
  const link = element('a', { textContent: page.title || page.url, target: '_blank', rel: 'noopener noreferrer' });
  if (/^https?:\/\//.test(page.url)) link.href = page.url;
  return link;
}

function withScheme(url) {
  return /^[a-z][a-z0-9+.-]*:\/\//i.test(url) ? url : `https://${url}`;
}

function hostOf(url) {
  try {
    return new URL(url).hostname;
  } catch {
    throw new Error('Enter a full web address, such as https://example.com/page.');
  }
}

function element(tag, properties, ...children) {
  const node = Object.assign(document.createElement(tag), properties);
  node.append(...children);
  return node;
}

function setText(id, text) {
  if ($(id).textContent !== text) $(id).textContent = text;
}

/** Rebuilds a list only when its data changed, so links stay clickable between polls. */
function renderIfChanged(container, data, render) {
  const json = JSON.stringify(data);
  if (container.dataset.rendered === json) return;
  container.dataset.rendered = json;
  container.replaceChildren(...render(data));
}

poll();
pollTopPages();
