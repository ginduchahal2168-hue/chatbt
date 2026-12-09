import React, { useState } from 'react';
import { Check, Copy, Download, FileCode2, FolderGit2 } from 'lucide-react';
import { ANDROID_PROJECT_FILES } from '../android/androidProjectFiles';
import { buildZipBlob } from '../android/zipExporter';

export const AndroidStudioPane: React.FC = () => {
  const [selectedPath, setSelectedPath] = useState(ANDROID_PROJECT_FILES[0].path);
  const [copied, setCopied] = useState(false);

  const selectedFile =
    ANDROID_PROJECT_FILES.find((f) => f.path === selectedPath) ?? ANDROID_PROJECT_FILES[0];

  const handleDownloadZip = () => {
    const blob = buildZipBlob(
      ANDROID_PROJECT_FILES.map((f) => ({ path: `NearChat-Android/${f.path}`, content: f.content }))
    );
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = 'NearChat-Android-Kotlin-Project.zip';
    a.click();
    URL.revokeObjectURL(url);
  };

  const handleCopy = () => {
    navigator.clipboard?.writeText(selectedFile.content);
    setCopied(true);
    setTimeout(() => setCopied(false), 1800);
  };

  return (
    <div className="h-full flex flex-col bg-[#F6F7F5] dark:bg-[#0B141A]">
      {/* Header */}
      <div className="p-4 sm:px-6 bg-white dark:bg-[#111B21] border-b border-slate-200 dark:border-slate-800 flex flex-col sm:flex-row sm:items-center justify-between gap-3">
        <div>
          <h2 className="font-display text-lg font-bold flex items-center gap-2">
            <FolderGit2 className="w-5 h-5 text-teal-700 dark:text-teal-400" />
            <span>NearChat Native Android Project Source (/android-app)</span>
          </h2>
          <p className="text-xs text-slate-500 dark:text-slate-400 mt-0.5">
            The real offline Android messenger lives in <code className="font-mono">/android-app</code> (minSdk 26 · targetSdk 35 · Nearby Connections P2P_CLUSTER · Wi-Fi Direct · Room · Tink X25519 + AES-256-GCM). The React web UI is a local same-browser <code className="font-mono">BroadcastChannel</code> demo only.
          </p>
        </div>

        <button
          type="button"
          onClick={handleDownloadZip}
          className="h-10 px-4 rounded-xl bg-[#0F766E] hover:bg-[#0D635C] text-white text-xs font-semibold flex items-center gap-2 shrink-0 cursor-pointer"
        >
          <Download className="w-4 h-4" />
          <span>Download Android Project (.zip)</span>
        </button>
      </div>

      {/* Split file tree + code viewer */}
      <div className="flex-1 min-h-0 grid grid-cols-1 lg:grid-cols-12">
        <div className="lg:col-span-4 border-b lg:border-b-0 lg:border-r border-slate-200 dark:border-slate-800 bg-white dark:bg-[#111B21] overflow-y-auto max-h-56 lg:max-h-none divide-y divide-slate-100 dark:divide-slate-800">
          {ANDROID_PROJECT_FILES.map((file) => {
            const active = file.path === selectedFile.path;
            return (
              <button
                key={file.path}
                type="button"
                onClick={() => setSelectedPath(file.path)}
                className={`w-full px-4 py-3 text-left flex items-start gap-2.5 transition-colors cursor-pointer ${
                  active
                    ? 'bg-teal-700/10 text-teal-800 dark:text-teal-300'
                    : 'hover:bg-slate-50 dark:hover:bg-slate-800/50'
                }`}
              >
                <FileCode2 className="w-4 h-4 mt-0.5 shrink-0" />
                <div className="min-w-0">
                  <div className="text-xs font-mono font-medium truncate">{file.path}</div>
                  <div className="text-[11px] text-slate-500 dark:text-slate-400 mt-0.5">
                    {file.category} · {file.stage}
                  </div>
                </div>
              </button>
            );
          })}
        </div>

        <div className="lg:col-span-8 flex flex-col min-h-0 bg-[#0F172A] text-slate-100">
          <div className="px-4 py-2.5 border-b border-slate-800 flex items-center justify-between gap-2 text-xs">
            <span className="font-mono text-slate-300 truncate">{selectedFile.path}</span>
            <button
              type="button"
              onClick={handleCopy}
              className="px-3 py-1 rounded-lg bg-slate-800 hover:bg-slate-700 text-slate-200 flex items-center gap-1.5 shrink-0 cursor-pointer"
            >
              {copied ? <Check className="w-3.5 h-3.5 text-emerald-400" /> : <Copy className="w-3.5 h-3.5" />}
              <span>{copied ? 'Copied' : 'Copy'}</span>
            </button>
          </div>
          <pre className="flex-1 overflow-auto p-4 text-xs font-mono leading-relaxed text-slate-200">
            <code>{selectedFile.content}</code>
          </pre>
        </div>
      </div>
    </div>
  );
};
