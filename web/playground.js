const providers = [
  { id: 'openai', name: 'OpenAI', icon: '◉', model: 'gpt-4o-mini' },
  { id: 'anthropic', name: 'Claude', icon: '✳', model: 'claude-haiku-4-5' },
  { id: 'gemini', name: 'Gemini', icon: '✦', model: 'gemini-2.5-flash' },
];
const $ = id => document.getElementById(id);
let mock;
let running = false;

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
  return { card, status, output, pick };
}

async function runModel(entry, prompt) {
  const { card, status, output, pick } = resultCard(entry);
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
initialize();
