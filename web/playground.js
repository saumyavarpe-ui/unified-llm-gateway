const providers = [
  { id: 'openai', name: 'OpenAI', icon: '◉', model: 'gpt-4o-mini' },
  { id: 'anthropic', name: 'Claude', icon: '✳', model: 'claude-haiku-4-5' },
  { id: 'gemini', name: 'Gemini', icon: '✦', model: 'gemini-3.5-flash-lite' },
];
const $ = id => document.getElementById(id);
let mock;
let running = false;
let issuing = false;

const cards = providers.map(provider => {
  const card = $('provider-template').content.firstElementChild.cloneNode(true);
  const enabled = card.querySelector('.enabled');
  const model = card.querySelector('.model');
  const key = card.querySelector('.key');
  const icon = card.querySelector('.provider-icon');
  card.querySelector('.provider-name').textContent = provider.name;
  icon.textContent = provider.icon;
  icon.classList.add(provider.id);
  model.value = provider.model;
  enabled.disabled = true;
  model.disabled = true;
  key.disabled = true;
  enabled.addEventListener('change', () => {
    syncCard({ enabled, model, key });
    syncRun();
  });
  $('providers').append(card);
  return { provider, card, enabled, model, key };
});

function syncCard({ enabled, model, key }) {
  model.disabled = !enabled.checked;
  key.disabled = mock || !enabled.checked;
  model.required = enabled.checked;
  key.required = !key.disabled;
}

function syncRun() {
  const count = cards.filter(card => card.enabled.checked).length;
  $('run').disabled = running || count === 0;
  $('issue').disabled = issuing || count === 0;
  $('run-status').textContent = running ? 'Waiting for selected models…' :
    count ? `${count} ${count === 1 ? 'provider' : 'providers'} selected` : 'Select at least one provider.';
}

async function initialize() {
  try {
    const response = await fetch('/health', { cache: 'no-store' });
    if (!response.ok) throw new Error();
    ({ mock } = await response.json());
    $('mode').textContent = mock ? 'Mock mode' : 'Live mode';
    $('key-note').textContent = mock ? 'Simulated replies. No API keys needed.' :
      'Keys stay in this page and are sent for each request. Provider charges may apply.';
    for (const entry of cards) {
      entry.enabled.disabled = false;
      entry.enabled.checked = mock;
      entry.card.querySelector('.key-field').hidden = mock;
      syncCard(entry);
    }
    syncRun();
  } catch {
    $('mode').textContent = 'Unavailable';
    $('key-note').textContent = 'The gateway is unavailable. Reload to try again.';
  }
}

function resultCard({ provider, model }) {
  const card = $('result-template').content.firstElementChild.cloneNode(true);
  const status = card.querySelector('.result-status');
  const output = card.querySelector('.response');
  const pick = card.querySelector('.pick');
  card.querySelector('h3').textContent = provider.name;
  card.querySelector('.result-model').textContent = model;
  status.textContent = 'Running…';
  pick.addEventListener('click', () => {
    for (const button of $('results').querySelectorAll('.pick')) {
      const selected = button === pick;
      button.setAttribute('aria-pressed', String(selected));
      button.textContent = selected ? 'Selected response' : 'Pick this response';
      button.closest('.result').classList.toggle('chosen', selected);
    }
  });
  $('results').append(card);
  return { card, status, output, pick, usage: card.querySelector('.usage') };
}

async function runModel(entry, prompt) {
  const { card, status, output, pick, usage } = resultCard(entry);
  try {
    const body = { provider: entry.provider.id, model: entry.model, prompt };
    if (!mock) body.api_key = entry.key.value.trim();
    const response = await fetch('/api/compare', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
      cache: 'no-store',
    });
    const data = await response.json();
    if (!response.ok) throw new Error(data.error?.message ?? 'The gateway could not complete this request.');
    status.textContent = `${data.mock ? 'Mock · ' : ''}${data.elapsed_ms} ms`;
    output.textContent = data.text;
    showUsage(usage, data);
    pick.hidden = false;
    return true;
  } catch (error) {
    card.classList.add('failed');
    status.textContent = 'Failed';
    output.textContent = error instanceof TypeError || error instanceof SyntaxError
      ? 'Unable to reach the gateway. Try again.' : error.message;
    return false;
  }
}

$('sample').addEventListener('click', () => {
  $('prompt').value = 'Explain how an API gateway works in three sentences. Give one example a small startup could use.';
  $('prompt').focus();
});
$('comparison').addEventListener('submit', async event => {
  event.preventDefault();
  if (!$('unified-pane').hidden) {
    await issueKey();
    return;
  }
  const prompt = $('prompt').value.trim();
  if (running || mock === undefined || !prompt) return;
  const selected = cards.filter(card => card.enabled.checked)
    .map(({ provider, model, key }) => ({ provider, model: model.value.trim(), key }));
  if (!selected.length) return;
  running = true;
  syncRun();
  $('results').replaceChildren();
  $('results-note').textContent = 'Comparison in progress';
  const results = await Promise.all(selected.map(entry => runModel(entry, prompt)));
  const successful = results.filter(Boolean).length;
  $('results-note').textContent = `${successful} of ${results.length} models returned a response.`;
  running = false;
  syncRun();
});
function showUsage(element, { usage = {}, model_details = {}, mock }) {
  const usd = value => typeof value === 'number'
    ? new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD', maximumFractionDigits: 8 }).format(value)
    : 'Unavailable';
  const number = value => typeof value === 'number' ? value.toLocaleString() : 'Unavailable';
  const fields = [
    ['Input tokens', number(usage.prompt_tokens)],
    ['Output tokens', number(usage.completion_tokens)],
    ['Total tokens', number(usage.total_tokens)],
    ['Estimated cost', mock ? 'Mock' : usd(model_details.estimated_cost_usd)],
  ];
  for (const [label, value] of [
    ['Cached input', usage.cached_input_tokens],
    ['Cache write', usage.cache_write_tokens],
    ['Reasoning tokens', usage.reasoning_tokens],
    ['Context limit', model_details.context_tokens],
    ['Output limit', model_details.output_tokens],
  ]) {
    if (typeof value === 'number') fields.push([label, number(value)]);
  }
  for (const [label, price] of [
    ['Input / 1M tokens', model_details.input_usd_per_million],
    ['Output / 1M tokens', model_details.output_usd_per_million],
    ['Cache read / 1M tokens', model_details.cache_read_usd_per_million],
    ['Cache write / 1M tokens', model_details.cache_write_usd_per_million],
  ]) {
    if (typeof price === 'number') fields.push([label, usd(price)]);
  }
  for (const [label, value] of fields) {
    const term = document.createElement('dt');
    const detail = document.createElement('dd');
    term.textContent = label;
    detail.textContent = value;
    element.append(term, detail);
  }
  element.hidden = false;
}

function showView(unified) {
  $('show-comparison').setAttribute('aria-pressed', String(!unified));
  $('show-unified').setAttribute('aria-pressed', String(unified));
  $('compare-pane').hidden = unified;
  $('prompt').disabled = unified;
  $('results-pane').hidden = unified;
  $('unified-pane').hidden = !unified;
}
$('show-comparison').onclick = () => showView(false);
$('show-unified').onclick = () => showView(true);

async function issueKey() {
  if (issuing || mock === undefined) return;
  const selected = cards.filter(card => card.enabled.checked).map(({ provider, model, key }) => ({
    provider: provider.id, model: model.value.trim(), ...(mock ? {} : { api_key: key.value.trim() }),
  }));
  if (!selected.length) return;
  issuing = true;
  syncRun();
  $('issue-status').textContent = 'Generating key…';
  try {
    const response = await fetch('/api/unified/keys', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(selected), cache: 'no-store',
    });
    const data = await response.json();
    if (!response.ok) throw new Error(data.error?.message ?? 'Could not create a unified key.');
    $('unified-key').value = data.api_key;
    $('base-url').value = new URL('/api/unified/v1', location.origin).href;
    $('issued-models').textContent = 'Available models: ' + data.models.join(', ');
    const example = JSON.stringify({ model: data.models[0], messages: [{ role: 'user', content: 'Hello!' }] });
    $('example').textContent = [
      'curl ' + $('base-url').value + '/chat/completions',
      '  -H "Authorization: Bearer $UNIFIED_API_KEY"',
      "  -H 'Content-Type: application/json'",
      "  -d '" + example + "'",
    ].join(' ' + String.fromCharCode(92, 10));
    $('copy-key').textContent = 'Copy unified key';
    $('issue-status').textContent = (mock ? 'Mock key expires ' : 'Key expires ')
      + new Date(data.expires_at * 1000).toLocaleTimeString() + '.';
    $('issued').hidden = false;
  } catch (error) {
    $('issue-status').textContent = error.message;
  } finally {
    issuing = false;
    syncRun();
  }
}

$('copy-key').onclick = async () => {
  try {
    await navigator.clipboard.writeText($('unified-key').value);
    $('copy-key').textContent = 'Copied';
  } catch {
    $('unified-key').focus();
    $('unified-key').select();
    $('copy-key').textContent = 'Press Ctrl+C or ⌘C to copy';
  }
};
addEventListener('pagehide', () => {
  for (const card of cards) card.key.value = '';
  $('unified-key').value = '';
  $('issued').hidden = true;
  $('issue-status').textContent = '';
});
initialize();
