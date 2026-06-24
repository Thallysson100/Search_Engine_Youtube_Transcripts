const searchForm = document.getElementById('searchForm');
const queryInput = document.getElementById('queryInput');
const channelInput = document.getElementById('channelInput');
const titleInput = document.getElementById('titleInput');
const dateFromInput = document.getElementById('dateFromInput');
const dateToInput = document.getElementById('dateToInput');
const timeFromInput = document.getElementById('timeFromInput');
const timeToInput = document.getElementById('timeToInput');
const suggestToggle = document.getElementById('suggestToggle');
const resultsStatus = document.getElementById('resultsStatus');
const queryPreview = document.getElementById('queryPreview');
const suggestionBanner = document.getElementById('suggestionBanner');
const resultsContainer = document.getElementById('resultsContainer');
const pagination = document.getElementById('pagination');

let currentPage = 1;
let latestQuery = '';
let lastBuiltQuery = '';

searchForm.addEventListener('submit', async (event) => {
  event.preventDefault();
  currentPage = 1;
  await executeSearch();
});

suggestToggle.addEventListener('change', async () => {
  if (latestQuery.trim()) {
    await executeSearch();
  }
});

function buildFullQuery() {
  const baseQuery = queryInput.value.trim();
  const parts = [baseQuery];

  if (channelInput.value.trim()) {
    parts.push(`channel:"${channelInput.value.trim()}"`);
  }
  if (titleInput.value.trim()) {
    parts.push(`title:"${titleInput.value.trim()}"`);
  }
  if (dateFromInput.value) {
    parts.push(`date:>=${dateFromInput.value}`);
  }
  if (dateToInput.value) {
    parts.push(`date:<=${dateToInput.value}`);
  }
  if (timeFromInput.value.trim()) {
    parts.push(`time:>=${timeFromInput.value.trim()}`);
  }
  if (timeToInput.value.trim()) {
    parts.push(`time:<=${timeToInput.value.trim()}`);
  }

  return parts.filter(Boolean).join(' ').replace(/\s+/g, ' ').trim();
}

function updatePreview(query) {
  if (!query) {
    queryPreview.textContent = '';
    return;
  }
  queryPreview.textContent = `Consulta enviada: ${query}`;
}

function setStatus(message, accent = false) {
  resultsStatus.textContent = message;
  resultsStatus.style.color = accent ? 'var(--text)' : 'var(--accent)';
}

function showSuggestion(suggestionText) {
  if (!suggestionText) {
    suggestionBanner.classList.add('hidden');
    return;
  }

  suggestionBanner.classList.remove('hidden');
  suggestionBanner.innerHTML = `
    <p><strong>Sugestão:</strong> ${suggestionText}</p>
    <button class="suggestion-button" type="button">Usar sugestão</button>
  `;

  const button = suggestionBanner.querySelector('.suggestion-button');
  button.addEventListener('click', () => {
    const stripped = suggestionText.replace(/<\/?.*?>/g, '');
    queryInput.value = stripped;
    executeSearch();
  });
}

function renderResults(results) {
  resultsContainer.innerHTML = '';
  if (!results || results.length === 0) {
    resultsContainer.innerHTML = `
      <div class="result-card">
        <h2>Nenhum resultado encontrado</h2>
        <p class="text-snippet">Tente ajustar sua consulta ou os filtros para encontrar transcrições relevantes.</p>
      </div>
    `;
    pagination.classList.add('hidden');
    return;
  }

  results.forEach((item) => {
    const card = document.createElement('article');
    card.className = 'result-card';

    const title = document.createElement('h2');
    const link = document.createElement('a');
    link.href = item.url || '#';
    link.target = '_blank';
    link.rel = 'noopener noreferrer';
    link.innerHTML = item.title || 'Sem título';
    title.appendChild(link);

    const meta = document.createElement('div');
    meta.className = 'meta';
    meta.innerHTML = `
      <span class="result-chip">${item.channel || 'Canal desconhecido'}</span>
      <span>Data: ${item.publicationDate || '—'}</span>
      <span>Tempo: ${item.timestamp || '—'}</span>
    `;

    const snippet = document.createElement('p');
    snippet.className = 'text-snippet';
    snippet.innerHTML = item.text || 'Sem trecho disponível.';

    card.append(title, meta, snippet);
    resultsContainer.appendChild(card);
  });
}

function renderPagination(resultCount) {
  const hasNext = resultCount >= 10;
  const hasPrevious = currentPage > 1;

  if (!hasNext && !hasPrevious) {
    pagination.classList.add('hidden');
    return;
  }

  pagination.classList.remove('hidden');
  pagination.innerHTML = '';

  const prev = document.createElement('button');
  prev.className = 'page-button';
  prev.textContent = 'Anterior';
  prev.disabled = !hasPrevious;
  prev.addEventListener('click', () => {
    if (!hasPrevious) return;
    currentPage -= 1;
    executeSearch();
  });
  pagination.appendChild(prev);

  const pageIndicator = document.createElement('span');
  pageIndicator.textContent = `Página ${currentPage}`;
  pageIndicator.style.color = 'var(--muted)';
  pageIndicator.style.padding = '0.85rem 1rem';
  pageIndicator.style.fontWeight = '600';
  pagination.appendChild(pageIndicator);

  const next = document.createElement('button');
  next.className = 'page-button';
  next.textContent = 'Próxima';
  next.disabled = !hasNext;
  next.addEventListener('click', () => {
    if (!hasNext) return;
    currentPage += 1;
    executeSearch();
  });
  pagination.appendChild(next);
}

async function executeSearch() {
  const fullQuery = buildFullQuery();
  latestQuery = fullQuery;
  lastBuiltQuery = fullQuery;

  if (!fullQuery) {
    setStatus('Digite algo antes de buscar.', false);
    queryPreview.textContent = '';
    renderResults([]);
    showSuggestion(null);
    return;
  }

  updatePreview(fullQuery);
  setStatus('Carregando resultados...', true);
  suggestionBanner.classList.add('hidden');

  try {
    const params = new URLSearchParams({
      query: fullQuery,
      page: currentPage.toString(),
      suggest: suggestToggle.checked.toString(),
    });

    const response = await fetch(`/v1/search?${params.toString()}`);
    if (!response.ok) {
      throw new Error(`HTTP ${response.status}`);
    }

    const data = await response.json();

    if (!data || !Array.isArray(data.results)) {
      throw new Error('Resposta inesperada do servidor.');
    }

    const count = data.total ?? data.results.length;
    setStatus(`${count} resultado(s) carregado(s)`, true);
    renderResults(data.results);
    showSuggestion(data.suggestion);
    renderPagination(data.results.length);
  } catch (error) {
    setStatus('Erro na busca. Verifique se o backend está ativo.', false);
    resultsContainer.innerHTML = `
      <div class="result-card">
        <h2>Falha na busca</h2>
        <p class="text-snippet">${error.message}</p>
      </div>
    `;
    pagination.classList.add('hidden');
    showSuggestion(null);
  }
}

const init = () => {
  const urlParams = new URLSearchParams(window.location.search);
  const queryParam = urlParams.get('query');
  if (queryParam) {
    queryInput.value = queryParam;
    executeSearch();
  }
};

init();
