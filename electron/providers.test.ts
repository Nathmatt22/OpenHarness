import { describe, expect, it, vi } from 'vitest';
import { streamChat, streamChatEvents, testProvider } from './providers';
describe('provider adapters',()=>{
 it('sends Claude messages to its native API and parses SSE text',async()=>{
  const fetcher=vi.spyOn(globalThis,'fetch').mockResolvedValueOnce(new Response('event: content_block_delta\ndata: {"type":"content_block_delta","delta":{"text":"Salut"}}\n\ndata: [DONE]\n\n',{status:200}));
  const chunks=[];for await(const chunk of streamChat({type:'claude',model:'test',apiKey:'secret'},[{role:'user',content:'Bonjour'}],new AbortController().signal))chunks.push(chunk);
  expect(chunks.join('')).toBe('Salut');expect(fetcher.mock.calls[0][0]).toBe('https://api.anthropic.com/v1/messages');expect(JSON.parse(String(fetcher.mock.calls[0][1]?.body)).system).toBeUndefined();fetcher.mockRestore();
 });
 it('surfaces an error frame sent inside a successful SSE response', async () => {
  vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(new Response(
    'data: {"error":{"message":"invalid api key"}}\n\ndata: [DONE]\n\n',
    { status: 200 }
  ));
  const drain = async () => {
    for await (const _event of streamChatEvents(
      { type: 'openai', baseUrl: 'https://example.test/v1', model: 'm' },
      [{ role: 'user', content: 'x' }],
      new AbortController().signal
    )) { /* drain */ }
  };
  await expect(drain()).rejects.toThrow('invalid api key');
  vi.restoreAllMocks();
 });
 it('rejects a provider test on HTTP failures',async()=>{
  vi.spyOn(globalThis,'fetch').mockResolvedValueOnce(new Response('unauthorized',{status:401}));
  await expect(testProvider({type:'custom',baseUrl:'http://localhost:11434/v1',model:'missing'})).rejects.toThrow('401');vi.restoreAllMocks();
 });
 it('rejects a failed chat request',async()=>{
  vi.spyOn(globalThis,'fetch').mockResolvedValueOnce(new Response('busy',{status:429}));
  const stream=streamChat({type:'openai',baseUrl:'https://example.test/v1',model:'m'},[{role:'user',content:'x'}],new AbortController().signal);
  await expect(stream.next()).rejects.toThrow('429');vi.restoreAllMocks();
 });

 it('parses native Anthropic tool calls and caches the system prompt',async()=>{
  const fetcher=vi.spyOn(globalThis,'fetch').mockResolvedValueOnce(new Response([
   'event: content_block_start',
   'data: {"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"toolu_1","name":"read_file"}}',
   '',
   'event: content_block_delta',
   'data: {"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"{\\"path\\":\\"src/app.ts\\"}"}}',
   '',
   'event: content_block_stop',
   'data: {"type":"content_block_stop","index":0}',
   '',
   'data: [DONE]',
   ''
  ].join('\n'),{status:200}));
  const events=[];
  for await(const event of streamChatEvents({type:'claude',model:'test',apiKey:'secret'},[
   {role:'system',content:'Tu es un agent.'},{role:'user',content:'Lis le fichier'}
  ],new AbortController().signal,{cache:true,tools:[{name:'read_file',description:'read',inputSchema:{type:'object',properties:{path:{type:'string'}}}}]})) events.push(event);
  const tool=events.find((event)=>event.type==='tool') as any;
  expect(tool).toMatchObject({id:'toolu_1',name:'read_file'});
  expect(JSON.parse(tool.input)).toEqual({path:'src/app.ts'});
  const body=JSON.parse(String(fetcher.mock.calls[0][1]?.body));
  expect(body.system[0].cache_control).toEqual({type:'ephemeral'});
  expect(body.tools[0].name).toBe('read_file');
  fetcher.mockRestore();
 });

 it('assembles streamed OpenAI tool call fragments',async()=>{
  vi.spyOn(globalThis,'fetch').mockResolvedValueOnce(new Response([
   'data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","function":{"name":"grep","arguments":"{\\"pattern\\""}}]}}]}',
   '',
   'data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":":\\"agent\\"}"}}]}}]}',
   '',
   'data: [DONE]',
   ''
  ].join('\n'),{status:200}));
  const events=[];
  for await(const event of streamChatEvents({type:'openai',model:'test',apiKey:'secret'},[{role:'user',content:'cherche'}],new AbortController().signal,{tools:[{name:'grep',description:'search',inputSchema:{type:'object',properties:{pattern:{type:'string'}}}}]})) events.push(event);
  const tool=events.find((event)=>event.type==='tool') as any;
  expect(tool).toMatchObject({id:'call_1',name:'grep'});
  expect(JSON.parse(tool.input)).toEqual({pattern:'agent'});
  vi.restoreAllMocks();
 });

 it('enables Anthropic extended thinking and streams it apart from the answer',async()=>{
  const fetcher=vi.spyOn(globalThis,'fetch').mockResolvedValueOnce(new Response([
   'data: {"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"Je vérifie."}}',
   '',
   'data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Salut"}}',
   '',
   'data: [DONE]',
   ''
  ].join('\n'),{status:200}));
  const events=[];
  for await(const event of streamChatEvents({type:'claude',model:'test',apiKey:'secret'},[{role:'user',content:'Bonjour'}],new AbortController().signal,{think:true})) events.push(event);
  expect(events).toEqual(expect.arrayContaining([{type:'thinking',text:'Je vérifie.'}]));
  expect(events.filter((event:any)=>event.type==='text').map((event:any)=>event.text).join('')).toBe('Salut');
  const body=JSON.parse(String(fetcher.mock.calls[0][1]?.body));
  expect(body.thinking.type).toBe('enabled');
  expect(body.thinking.budget_tokens).toBeLessThan(body.max_tokens);
  fetcher.mockRestore();
 });

 it('sends reasoning effort to OpenAI reasoning models and yields reasoning_content',async()=>{
  const fetcher=vi.spyOn(globalThis,'fetch').mockResolvedValueOnce(new Response([
   'data: {"choices":[{"delta":{"reasoning_content":"Je pèse le pour et le contre."}}]}',
   '',
   'data: {"choices":[{"delta":{"content":"Voici ma réponse."}}]}',
   '',
   'data: [DONE]',
   ''
  ].join('\n'),{status:200}));
  const events=[];
  for await(const event of streamChatEvents({type:'openai',model:'o3-mini',apiKey:'secret'},[{role:'user',content:'Question'}],new AbortController().signal,{think:true})) events.push(event);
  expect(events).toEqual(expect.arrayContaining([{type:'thinking',text:'Je pèse le pour et le contre.'}]));
  expect(events.filter((event:any)=>event.type==='text').map((event:any)=>event.text).join('')).toBe('Voici ma réponse.');
  const body=JSON.parse(String(fetcher.mock.calls[0][1]?.body));
  expect(body.reasoning_effort).toBe('medium');
  vi.restoreAllMocks();
 });
});
