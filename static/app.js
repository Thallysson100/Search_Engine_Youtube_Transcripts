const $ = id => document.getElementById(id);

// Estados de controle da sugestão
let isSuggestDisabled = false;
let currentCleanSuggestion = null;
let currentRawSuggestion = null;
let originalQueryOnPage1 = '';

function buildQueryString() {
  let q = $('query').value.trim();

  const channel = $('channel').value.trim();
  if (channel) q += ` channel:"${channel}"`;

  const title = $('title').value.trim();
  if (title) q += ` title:"${title}"`;

  const dateFrom = $('dateFrom').value;
  if (dateFrom) q += ` date:>=${dateFrom}`;

  const dateTo = $('dateTo').value;
  if (dateTo) q += ` date:<=${dateTo}`;

  const timeFrom = $('timeFrom').value;
  if (timeFrom) q += ` time:>=${timeFrom}`;

  const timeTo = $('timeTo').value;
  if (timeTo) q += ` time:<=${timeTo}`;

  return q.trim();
}

function clearSuggestionState() {
  currentCleanSuggestion = null;
  currentRawSuggestion = null;
  originalQueryOnPage1 = '';
  $('suggestion').innerHTML = '';
}

async function search(page = 1) {
  // REGRA: O input só é substituído pela sugestão limpa se o usuário avançar para além da página 1
  if (page > 1 && currentCleanSuggestion && !isSuggestDisabled) {
    $('query').value = currentCleanSuggestion;
  }

  const q = buildQueryString();
  if (!q) { alert('Digite uma consulta.'); return; }

  const params = new URLSearchParams();
  params.append('query', q);
  params.append('page', page);
  
  // REGRA: suggest é true APENAS na página 1 (e se o usuário não tiver recusado no "Em vez disso...")
  const shouldSuggest = (page === 1 && !isSuggestDisabled);
  params.append('suggest', shouldSuggest ? 'true' : 'false');

  const url = `http://localhost:8080/v1/search?${params.toString()}`;

  showLoader(true);
  try {
    const res = await fetch(url);
    if (!res.ok) throw new Error(`Erro no servidor: ${res.status}`);

    const data = await res.json();
    
    // Processamento da sugestão exclusivo na página 1
    if (page === 1) {
      if (shouldSuggest) {
        const rawSuggestion = data && (data.suggestion || data.suggestions || data.corrected);
        
        if (rawSuggestion) {
          // Salva os estados da sugestão para uso posterior (ex: ir para a página 2)
          currentRawSuggestion = rawSuggestion;
          currentCleanSuggestion = rawSuggestion.replace(/<[^>]+>/g, ''); // Remove tags <em> para o input
          originalQueryOnPage1 = $('query').value.trim();
          
          // Renderiza o box "Você quis dizer", mas NÃO altera o input e NÃO refaz a busca
          renderSuggestionBox(currentRawSuggestion, originalQueryOnPage1);
        } else {
          clearSuggestionState();
        }
      } else {
        // Se caiu aqui, o usuário clicou em "Em vez disso...", logo limpamos o box da tela
        $('suggestion').innerHTML = '';
      }
    }

    // Renderiza diretamente os resultados retornados (que o back já trouxe corrigidos)
    renderResults(data);
    $('rawJson').textContent = JSON.stringify(data, null, 2);
    buildPagination(data);
    
  } catch (e) {
    console.error(e);
    alert('Erro ao buscar (verifique o console do navegador e do Spring Boot)');
  } finally {
    showLoader(false);
  }
}

function renderSuggestionBox(suggestionHtml, originalInput) {
  const el = $('suggestion');
  el.innerHTML = '';

  const box = document.createElement('div');
  box.className = 'suggestion-box';

  const mainTxt = document.createElement('div');
  mainTxt.className = 'suggestion-main';
  // renderApiText mantém apenas as tags <em> para o CSS aplicar o verde/negrito
  mainTxt.innerHTML = `Showing results for: <span class="sugg-text">${renderApiText(suggestionHtml)}</span>`;

  const altTxt = document.createElement('div');
  altTxt.className = 'suggestion-alt';
  altTxt.innerHTML = `Instead, search for: <a class="sugg-link">${escapeHtml(originalInput)}</a>`;

  const link = altTxt.querySelector('.sugg-link');
  link.onclick = (e) => {
    e.preventDefault();
    
    // Usuário recusou a sugestão: Desabilita a correção, limpa o estado, restaura o input e refaz a busca na pág 1
    isSuggestDisabled = true; 
    clearSuggestionState();
    $('query').value = originalInput;
    $('page').value = 1;
    search(1);
  };

  box.appendChild(mainTxt);
  box.appendChild(altTxt);
  el.appendChild(box);
}

function renderApiText(text) {
  if (!text) return '';
  // Filtro de segurança que preserva estritamente as marcações <em> enviadas pelo backend
  return text.replace(/<(?!\/?em\b)[^>]*>/gi, '');
}

function renderResults(data) {
  const container = $('results'); container.innerHTML = '';
  let hits = [];

  if (data.hits && Array.isArray(data.hits.hits)) hits = data.hits.hits;
  else if (Array.isArray(data.results)) hits = data.results;
  else if (Array.isArray(data)) hits = data;
  else if (data.items) hits = data.items;

  if (hits.length === 0) {
    container.innerHTML = '<div class="result-card no-animation">No result found</div>';
    return;
  }

  const summary = document.createElement('div');
  summary.className = 'results-summary';
  summary.textContent = `${data.total ?? hits.length} result(s) in this page`;
  container.appendChild(summary);

  hits.forEach((h, idx) => {
    const card = document.createElement('article'); card.className = 'result-card';

    const source = h._source || h.source || h;
    const title = (source.title || source.video_title || source.name || '—').toString();
    const snippet = (source.text_chunk || source.snippet || source.text || source.description || '').toString();
    const meta = [];
    if (source.channel) meta.push(source.channel);
    if (source.publication_date || source.publicationDate) meta.push(source.publication_date || source.publicationDate);
    if (source.timestamp) meta.push(source.timestamp);
    if (h._score) meta.push('score: ' + Number(h._score).toFixed(2));

    const titleEl = document.createElement('div'); titleEl.className = 'result-title';
    titleEl.innerHTML = renderApiText(title);

    const metaEl = document.createElement('div'); metaEl.className = 'result-meta';
    metaEl.textContent = meta.join(' • ');

    const snippetEl = document.createElement('div'); snippetEl.className = 'result-snippet';

    // Destaque vindo exclusivamente das tags <em> do backend (sem fallbacks artificiais)
    const highlights = (h.highlight || h.highlights || {});
    if (Object.keys(highlights).length) {
      const vals = Object.values(highlights).flat();
      snippetEl.innerHTML = vals.map(v => renderApiText(v)).join(' ... ');
    } else {
      snippetEl.innerHTML = renderApiText(snippet);
    }

    if (source.url) {
      const link = document.createElement('a');
      link.href = source.url;
      link.target = '_blank';
      link.rel = 'noopener';
      link.className = 'result-link';
      link.textContent = 'Abrir vídeo';
      card.appendChild(titleEl); card.appendChild(metaEl); card.appendChild(snippetEl); card.appendChild(link);
    } else {
      card.appendChild(titleEl); card.appendChild(metaEl); card.appendChild(snippetEl);
    }

    card.style.animationDelay = (idx * 40) + 'ms';
    container.appendChild(card);
  });
}

function escapeHtml(s) { return s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;'); }

function showLoader(yes) {
  const loader = document.getElementById('loader');
  if (loader) loader.hidden = !yes;
}

function buildPagination(data) {
  const p = parseInt($('page').value) || 1;
  const nav = $('pagination'); nav.innerHTML = '';

  const prev = document.createElement('button'); prev.textContent = '‹'; prev.className = 'page-btn';
  prev.disabled = p <= 1;
  prev.onclick = () => { if (p > 1) { $('page').value = p - 1; search(p - 1); } };

  const next = document.createElement('button'); next.textContent = '›'; next.className = 'page-btn';
  const hasMore = data && Array.isArray(data.results) && data.results.length >= 10;
  next.disabled = !hasMore;
  next.onclick = () => { $('page').value = p + 1; search(p + 1); };

  nav.appendChild(prev);
  const cur = document.createElement('div');
  cur.textContent = 'Page ' + p;
  cur.style.color = '#9aa4b2';
  nav.appendChild(cur);
  nav.appendChild(next);
}

window.addEventListener('DOMContentLoaded', () => {
  $('searchBtn').addEventListener('click', () => {
    isSuggestDisabled = false; 
    clearSuggestionState(); // Reseta os estados para uma nova pesquisa inédita
    $('page').value = 1;
    search(1);
  });
  
  $('query').addEventListener('keydown', e => {
    if (e.key === 'Enter') {
      isSuggestDisabled = false;
      clearSuggestionState(); // Reseta os estados para uma nova pesquisa inédita
      $('page').value = 1;
      search(1);
    }
  });
  
  $('toggleJson').addEventListener('click', () => { const p = $('rawJson'); p.hidden = !p.hidden; });
  $('page').addEventListener('change', () => { search(parseInt($('page').value) || 1); });
});