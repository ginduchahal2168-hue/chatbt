import React from 'react';
import { GitBranch, Lock, ShieldCheck } from 'lucide-react';
import { MeshPacketLog, MeshRouteEntry } from '../types/nearchat';

interface MeshTopologyPaneProps {
  routes: MeshRouteEntry[];
  logs: MeshPacketLog[];
  queuedCount: number;
}

export const MeshTopologyPane: React.FC<MeshTopologyPaneProps> = ({
  routes,
  logs,
  queuedCount,
}) => {
  return (
    <div className="h-full overflow-y-auto p-6 space-y-6 bg-[#F6F7F5] dark:bg-[#0B141A]">
      <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-4 pb-4 border-b border-slate-200 dark:border-slate-800">
        <div>
          <h2 className="font-display text-xl font-bold flex items-center gap-2">
            <GitBranch className="w-5 h-5 text-teal-700 dark:text-teal-400" />
            <span>Multi-Hop Mesh Routing & Store-and-Forward</span>
          </h2>
          <p className="text-xs text-slate-600 dark:text-slate-400 mt-1">
            TTL max 5 · Loop prevention trail · Packet ID deduplication · Live peers only (no simulated nodes)
          </p>
        </div>
      </div>

      {/* Key metrics row */}
      <div className="grid grid-cols-1 sm:grid-cols-3 gap-4">
        <div className="rounded-2xl bg-white dark:bg-[#111B21] border border-slate-200 dark:border-slate-800 p-4">
          <div className="text-xs text-slate-500 dark:text-slate-400">Known Mesh Routes</div>
          <div className="text-2xl font-bold tabular-nums mt-1">{routes.length}</div>
        </div>
        <div className="rounded-2xl bg-white dark:bg-[#111B21] border border-slate-200 dark:border-slate-800 p-4">
          <div className="text-xs text-slate-500 dark:text-slate-400">Store-and-Forward Queue</div>
          <div className="text-2xl font-bold tabular-nums mt-1">{queuedCount}</div>
        </div>
        <div className="rounded-2xl bg-white dark:bg-[#111B21] border border-slate-200 dark:border-slate-800 p-4">
          <div className="text-xs text-slate-500 dark:text-slate-400">Relay Privacy Guarantee</div>
          <div className="text-sm font-semibold mt-2 flex items-center gap-1.5 text-teal-700 dark:text-teal-400">
            <Lock className="w-4 h-4" />
            <span>AES-256-GCM Ciphertext Only</span>
          </div>
        </div>
      </div>

      {/* Routing table */}
      <section className="rounded-2xl bg-white dark:bg-[#111B21] border border-slate-200 dark:border-slate-800 overflow-hidden">
        <div className="px-4 py-3 border-b border-slate-200 dark:border-slate-800 text-xs font-semibold text-slate-600 dark:text-slate-300">
          Active Routing Table
        </div>
        {routes.length === 0 ? (
          <div className="p-6 text-xs text-slate-500 text-center">
            No routes learned yet. Open a second NearChat window or connect nearby devices to populate routes.
          </div>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full text-left text-xs">
              <thead className="bg-slate-50 dark:bg-slate-900/60 text-slate-500 dark:text-slate-400">
                <tr>
                  <th className="px-4 py-2.5 font-medium">Destination</th>
                  <th className="px-4 py-2.5 font-medium">Next Hop</th>
                  <th className="px-4 py-2.5 font-medium">Hops</th>
                  <th className="px-4 py-2.5 font-medium">TTL Left</th>
                  <th className="px-4 py-2.5 font-medium">Updated</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-100 dark:divide-slate-800 tabular-nums">
                {routes.map((r) => (
                  <tr key={r.destinationId}>
                    <td className="px-4 py-3 font-medium">{r.destinationName}</td>
                    <td className="px-4 py-3 text-slate-600 dark:text-slate-300">{r.nextHopName}</td>
                    <td className="px-4 py-3">{r.hopCount}</td>
                    <td className="px-4 py-3">{r.ttlRemaining}</td>
                    <td className="px-4 py-3 text-slate-500">
                      {new Date(r.updatedAt).toLocaleTimeString()}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>

      {/* Packet audit log */}
      <section className="rounded-2xl bg-white dark:bg-[#111B21] border border-slate-200 dark:border-slate-800 overflow-hidden">
        <div className="px-4 py-3 border-b border-slate-200 dark:border-slate-800 flex items-center justify-between text-xs font-semibold text-slate-600 dark:text-slate-300">
          <span>Mesh Packet Trail</span>
          <span className="flex items-center gap-1 font-normal text-slate-500">
            <ShieldCheck className="w-3.5 h-3.5 text-teal-600" />
            Relay nodes never see plaintext
          </span>
        </div>
        {logs.length === 0 ? (
          <div className="p-6 text-xs text-slate-500 text-center">
            Send a message or click "Verify 3-Hop E2EE Relay" to inspect live packet hops.
          </div>
        ) : (
          <div className="divide-y divide-slate-100 dark:divide-slate-800 max-h-80 overflow-y-auto">
            {logs.map((log) => (
              <div key={log.id} className="px-4 py-3 text-xs flex flex-col sm:flex-row sm:items-center justify-between gap-2">
                <div className="space-y-0.5">
                  <div className="font-medium">
                    <span className="font-mono text-teal-700 dark:text-teal-400">{log.action}</span>
                    <span className="mx-1.5 text-slate-400">·</span>
                    <span>{log.fromName} → {log.toName}</span>
                  </div>
                  <div className="text-slate-500 dark:text-slate-400">{log.note}</div>
                </div>
                <div className="font-mono text-[11px] text-slate-500 tabular-nums shrink-0">
                  hop {log.hopCount} · TTL {log.ttl} · {new Date(log.timestamp).toLocaleTimeString()}
                </div>
              </div>
            ))}
          </div>
        )}
      </section>
    </div>
  );
};
