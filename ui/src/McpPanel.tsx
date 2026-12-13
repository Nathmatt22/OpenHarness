import { useCallback, useEffect, useState } from 'react';
import { mcpConnect, mcpDelete, mcpDisconnect, mcpList, mcpSave } from './api';
import type { McpServer, McpTransport } from './types';
import { messageOf } from './panel-utils';

/** MCP servers: registry, connection state and exposed tools. */
export default function McpPanel() {
  const [servers, setServers] = useState<McpServer[]>([]);
  const [name, setName] = useState('');
  const [transport, setTransport] = useState<McpTransport>('stdio');
  const [command, setCommand] = useState('');
  const [args, setArgs] = useState('');
  const [url, setUrl] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState<string | null>(null);

  const load = useCallback(async () => {
    try {
      setServers(await mcpList());
    } catch (caught) {
      setError(messageOf(caught));
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  const add = async () => {
    setError(null);
    try {
      const saved = await mcpSave({
        name: name.trim(),
        transport,
        command: transport === 'stdio' ? command.trim() : undefined,
        args:
          transport === 'stdio'
            ? args
                .split(/\s+/)
                .map((part) => part.trim())
                .filter(Boolean)
            : undefined,
        url: transport === 'http' ? url.trim() : undefined,
        status: 'disconnected',
        error: null,
        tools: []
      });
      setServers((previous) => {
        const index = previous.findIndex((server) => server.name === saved.name);
        if (index < 0) {
          return [...previous, saved];
        }
        const next = [...previous];
        next[index] = saved;
        return next;
      });
      setName('');
      setCommand('');
      setArgs('');
      setUrl('');
    } catch (caught) {
      setError(messageOf(caught));
    }
  };

  const connect = async (server: McpServer) => {
    setBusy(server.name);
    setError(null);
    try {
      const updated = await mcpConnect(server.name);
      setServers((previous) => previous.map((item) => (item.name === updated.name ? updated : item)));
    } catch (caught) {
      setError(messageOf(caught));
      setServers((previous) =>
        previous.map((item) =>
          item.name === server.name ? { ...item, status: 'error', error: messageOf(caught) } : item
        )
      );
    } finally {
      setBusy(null);
    }
  };

  const disconnect = async (server: McpServer) => {
    try {
      await mcpDisconnect(server.name);
      setServers((previous) =>
        previous.map((item) =>
          item.name === server.name ? { ...item, status: 'disconnected', tools: [] } : item
        )
      );
    } catch (caught) {
      setError(messageOf(caught));
    }
  };

  const remove = async (server: McpServer) => {
    try {
      await mcpDelete(server.name);
      setServers((previous) => previous.filter((item) => item.name !== server.name));
    } catch (caught) {
      setError(messageOf(caught));
    }
  };

  const valid = Boolean(name.trim() && (transport === 'stdio' ? command.trim() : url.trim()));

  return (
    <div className="panel">
      <section className="card">
        <h2>Serveurs MCP</h2>
        <p className="muted small">
          Les outils des serveurs connectés sont proposés aux agents pendant les conversations.
        </p>
        {servers.length === 0 ? <p className="muted">Aucun serveur MCP configuré.</p> : null}
        <ul className="rows">
          {servers.map((server) => (
            <li key={server.name} className="stack">
              <div className="row-main">
                <div>
                  <strong>{server.name}</strong>
                  <span className="muted mono small">
                    {server.transport === 'stdio'
                      ? `${server.command ?? ''} ${(server.args ?? []).join(' ')}`.trim()
                      : server.url}
                  </span>
                </div>
                <div className="actions">
                  <span className={`badge badge-${server.status}`}>{server.status}</span>
                  {server.status === 'connected' ? (
                    <button type="button" className="ghost" onClick={() => void disconnect(server)}>
                      Déconnecter
                    </button>
                  ) : (
                    <button
                      type="button"
                      className="ghost"
                      disabled={busy === server.name}
                      onClick={() => void connect(server)}
                    >
                      {busy === server.name ? 'Connexion…' : 'Connecter'}
                    </button>
                  )}
                  <button type="button" className="ghost danger" onClick={() => void remove(server)}>
                    Supprimer
                  </button>
                </div>
              </div>
              {server.error ? <p className="error small">{server.error}</p> : null}
              {server.tools && server.tools.length > 0 ? (
                <p className="muted small">Outils : {server.tools.join(' · ')}</p>
              ) : null}
            </li>
          ))}
        </ul>

        <div className="form">
          <label>
            <span>Nom</span>
            <input value={name} onChange={(event) => setName(event.target.value)} placeholder="filesystem" />
          </label>
          <label>
            <span>Transport</span>
            <select value={transport} onChange={(event) => setTransport(event.target.value as McpTransport)}>
              <option value="stdio">stdio</option>
              <option value="http">HTTP / SSE</option>
            </select>
          </label>
          {transport === 'stdio' ? (
            <>
              <label>
                <span>Commande</span>
                <input value={command} onChange={(event) => setCommand(event.target.value)} placeholder="npx" />
              </label>
              <label>
                <span>Arguments</span>
                <input
                  value={args}
                  onChange={(event) => setArgs(event.target.value)}
                  placeholder="-y @modelcontextprotocol/server-filesystem"
                />
              </label>
            </>
          ) : (
            <label className="wide">
              <span>URL</span>
              <input value={url} onChange={(event) => setUrl(event.target.value)} placeholder="https://exemple.dev/sse" />
            </label>
          )}
          <div className="actions wide">
            <button type="button" className="primary" onClick={() => void add()} disabled={!valid}>
              Enregistrer
            </button>
          </div>
          {error ? <p className="error small">{error}</p> : null}
        </div>
      </section>
    </div>
  );
}
