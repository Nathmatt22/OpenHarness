/**
 * Optional real web-search API.
 *
 * Without a key the app keeps its free DuckDuckGo/Wikipedia fallback. With a
 * key the user picks one of these providers in Settings; the key is stored
 * encrypted by the main process and never reaches the renderer.
 */

export type SearchProvider = 'brave' | 'tavily' | 'exa' | 'serper';

export interface SearchProviderInfo {
  id: SearchProvider;
  label: string;
  endpoint: string;
  keyHint: string;
  docs: string;
}

export const SEARCH_PROVIDERS: SearchProviderInfo[] = [
  {
    id: 'brave',
    label: 'Brave Search',
    endpoint: 'https://api.search.brave.com/res/v1/web/search',
    keyHint: 'Clé API Brave (X-Subscription-Token)',
    docs: 'https://api-dashboard.search.brave.com/'
  },
  {
    id: 'tavily',
    label: 'Tavily',
    endpoint: 'https://api.tavily.com/search',
    keyHint: 'Clé API Tavily (tvly-…)',
    docs: 'https://app.tavily.com/'
  },
  {
    id: 'exa',
    label: 'Exa',
    endpoint: 'https://api.exa.ai/search',
    keyHint: 'Clé API Exa',
    docs: 'https://dashboard.exa.ai/'
  },
  {
    id: 'serper',
    label: 'Serper (Google)',
    endpoint: 'https://google.serper.dev/search',
    keyHint: 'Clé API Serper',
    docs: 'https://serper.dev/'
  }
];

export function isSearchProvider(value: unknown): value is SearchProvider {
  return SEARCH_PROVIDERS.some((provider) => provider.id === value);
}

interface SearchHit { title: string; url: string; snippet: string; }

function clean(value: unknown, max = 400): string {
  return String(value ?? '').replace(/\s+/g, ' ').trim().slice(0, max);
}

function render(query: string, provider: string, hits: SearchHit[]): string {
  if (!hits.length) return `Recherche « ${query} » (${provider}) : aucun résultat.`;
  return [
    `Recherche « ${query} » via ${provider} :`,
    ...hits.slice(0, 8).map((hit, index) => `${index + 1}. ${hit.title || hit.url}\n   ${hit.url}\n   ${hit.snippet}`)
  ].join('\n');
}

async function json(response: Response): Promise<any> {
  if (!response.ok) {
    const detail = await response.text().catch(() => '');
    throw new Error(`API de recherche ${response.status}${detail ? ` — ${detail.slice(0, 300)}` : ''}`);
  }
  return response.json();
}

/** Run one search against the configured provider (throws on HTTP/API errors). */
export async function searchWithProvider(
  provider: SearchProvider,
  apiKey: string,
  rawQuery: string,
  signal?: AbortSignal
): Promise<string> {
  const query = String(rawQuery || '').trim().slice(0, 400);
  if (!query) throw new Error('Requête de recherche vide.');
  if (!apiKey) throw new Error('Aucune clé API de recherche configurée.');

  if (provider === 'brave') {
    const url = `${SEARCH_PROVIDERS[0].endpoint}?q=${encodeURIComponent(query)}&count=8&text_decorations=false`;
    const data = await json(await fetch(url, {
      signal,
      headers: { accept: 'application/json', 'x-subscription-token': apiKey }
    }));
    const hits: SearchHit[] = (data?.web?.results ?? []).map((item: any) => ({
      title: clean(item.title, 200),
      url: clean(item.url, 600),
      snippet: clean(item.description, 500)
    }));
    return render(query, 'Brave', hits);
  }

  if (provider === 'tavily') {
    const data = await json(await fetch(SEARCH_PROVIDERS[1].endpoint, {
      method: 'POST',
      signal,
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({ api_key: apiKey, query, max_results: 8, include_answer: false })
    }));
    const hits: SearchHit[] = (data?.results ?? []).map((item: any) => ({
      title: clean(item.title, 200),
      url: clean(item.url, 600),
      snippet: clean(item.content, 500)
    }));
    return render(query, 'Tavily', hits);
  }

  if (provider === 'exa') {
    const data = await json(await fetch(SEARCH_PROVIDERS[2].endpoint, {
      method: 'POST',
      signal,
      headers: { 'content-type': 'application/json', 'x-api-key': apiKey },
      body: JSON.stringify({ query, numResults: 8, type: 'auto', contents: { text: { maxCharacters: 500 } } })
    }));
    const hits: SearchHit[] = (data?.results ?? []).map((item: any) => ({
      title: clean(item.title, 200),
      url: clean(item.url, 600),
      snippet: clean(item.text ?? item.summary, 500)
    }));
    return render(query, 'Exa', hits);
  }

  const data = await json(await fetch(SEARCH_PROVIDERS[3].endpoint, {
    method: 'POST',
    signal,
    headers: { 'content-type': 'application/json', 'x-api-key': apiKey },
    body: JSON.stringify({ q: query, num: 8 })
  }));
  const hits: SearchHit[] = (data?.organic ?? []).map((item: any) => ({
    title: clean(item.title, 200),
    url: clean(item.link, 600),
    snippet: clean(item.snippet, 500)
  }));
  return render(query, 'Google (Serper)', hits);
}
