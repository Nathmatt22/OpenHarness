import { describe, it, expect, vi, afterEach } from 'vitest';
import { searchWithProvider, isSearchProvider, SEARCH_PROVIDERS } from './search-api';

afterEach(() => { vi.restoreAllMocks(); });

describe('search API providers', () => {
  it('queries Brave and renders title, url and snippet', async () => {
    const fetcher = vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(new Response(JSON.stringify({
      web: { results: [{ title: 'OpenHarness', url: 'https://example.org/oh', description: 'Un agent de code.' }] }
    }), { status: 200 }));
    const result = await searchWithProvider('brave', 'secret', 'openharness');
    expect(result).toContain('OpenHarness');
    expect(result).toContain('https://example.org/oh');
    expect(result).toContain('Un agent de code.');
    const [url, init] = fetcher.mock.calls[0];
    expect(String(url)).toContain('api.search.brave.com');
    expect((init?.headers as any)['x-subscription-token']).toBe('secret');
  });

  it('posts the Tavily query with the key', async () => {
    const fetcher = vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(new Response(JSON.stringify({
      results: [{ title: 'Résultat', url: 'https://example.org', content: 'extrait' }]
    }), { status: 200 }));
    const result = await searchWithProvider('tavily', 'tvly-test', 'question');
    expect(result).toContain('Résultat');
    const body = JSON.parse(String(fetcher.mock.calls[0][1]?.body));
    expect(body).toEqual(expect.objectContaining({ api_key: 'tvly-test', query: 'question' }));
  });

  it('surfaces HTTP errors and validates provider ids', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(new Response('unauthorized', { status: 401 }));
    await expect(searchWithProvider('serper', 'bad', 'x')).rejects.toThrow('401');
    expect(isSearchProvider('brave')).toBe(true);
    expect(isSearchProvider('nope')).toBe(false);
    expect(SEARCH_PROVIDERS.map((provider) => provider.id)).toEqual(['brave', 'tavily', 'exa', 'serper']);
  });
});
