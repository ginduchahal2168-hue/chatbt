import React, { useMemo, useState } from 'react';
import {
  AlertTriangle,
  Code2,
  GitBranch,
  KeyRound,
  Lock,
  MessageSquare,
  Phone,
  Pin,
  Radio,
  Search,
  Settings,
  Users,
  VolumeX,
  X,
} from 'lucide-react';
import { AndroidStudioPane } from './components/AndroidStudioPane';
import { AvatarBadge } from './components/AvatarBadge';
import { CallsPane, ContactsPane } from './components/CallsAndContactsPane';
import { CallOverlay } from './components/CallOverlay';
import { ChatThreadPane } from './components/ChatThreadPane';
import { MeshTopologyPane } from './components/MeshTopologyPane';
import { NearbyPane } from './components/NearbyPane';
import { OnboardingScreen } from './components/OnboardingScreen';
import { SettingsPane } from './components/SettingsPane';
import { localDb } from './db/localDb';
import { useNearChatEngine } from './hooks/useNearChatEngine';
import { TRANSLATIONS } from './i18n/translations';
import { MainTab } from './types/nearchat';

type RightWorkspaceMode = 'chat' | 'mesh' | 'android';

export default function App() {
  const engine = useNearChatEngine();
  const [activeTab, setActiveTab] = useState<MainTab>('chats');
  const [rightMode, setRightMode] = useState<RightWorkspaceMode>('chat');
  const [mobileShowDetail, setMobileShowDetail] = useState(false);
  const [chatSearch, setChatSearch] = useState('');
  const [showSosModal, setShowSosModal] = useState(false);
  const [sosNote, setSosNote] = useState('');
  const [isLocked, setIsLocked] = useState(false);
  const [pinInput, setPinInput] = useState('');
  const [pinError, setPinError] = useState('');

  const t = TRANSLATIONS[engine.settings.language];

  const activeConversation = useMemo(
    () => engine.conversations.find((c) => c.id === engine.activeConvId) ?? null,
    [engine.conversations, engine.activeConvId]
  );

  const activePeer = useMemo(() => {
    if (!activeConversation?.peerDeviceId) return undefined;
    return engine.peers.find((p) => p.deviceId === activeConversation.peerDeviceId);
  }, [activeConversation, engine.peers]);

  const filteredConversations = useMemo(() => {
    const q = chatSearch.trim().toLowerCase();
    if (!q) return engine.conversations;
    return engine.conversations.filter(
      (c) =>
        c.title.toLowerCase().includes(q) ||
        c.lastMessageText.toLowerCase().includes(q)
    );
  }, [chatSearch, engine.conversations]);

  const pendingRequests = useMemo(
    () => engine.peers.filter((p) => p.status === 'request_received' && !p.blocked),
    [engine.peers]
  );

  const totalUnread = useMemo(
    () => engine.conversations.reduce((sum, c) => sum + c.unreadCount, 0),
    [engine.conversations]
  );

  const nearbyCount = useMemo(
    () => engine.peers.filter((p) => !p.blocked && p.status !== 'out_of_range').length,
    [engine.peers]
  );

  if (!engine.hydrated) {
    return (
      <div className="min-h-screen flex items-center justify-center bg-[#F6F7F5] dark:bg-[#0B1114] text-sm text-slate-500">
        Loading local encrypted store…
      </div>
    );
  }

  if (!engine.profile) {
    return (
      <OnboardingScreen
        initialLanguage={engine.settings.language}
        onLanguageChange={(language) => engine.updateSettings({ language })}
        onComplete={(displayName, avatar, language) =>
          engine.createLocalProfile(displayName, avatar, language)
        }
      />
    );
  }

  if (isLocked && engine.settings.appLockPin) {
    return (
      <div className="min-h-screen flex items-center justify-center bg-[#F6F7F5] dark:bg-[#0B1114] p-4">
        <form
          onSubmit={(e) => {
            e.preventDefault();
            if (pinInput === engine.settings.appLockPin) {
              setIsLocked(false);
              setPinInput('');
              setPinError('');
            } else {
              setPinError('Incorrect PIN');
            }
          }}
          className="bg-white dark:bg-[#111B21] border border-slate-200 dark:border-slate-800 rounded-3xl max-w-xs w-full p-6 space-y-4 text-center"
        >
          <div className="w-12 h-12 rounded-2xl bg-teal-700/15 text-teal-700 dark:text-teal-400 mx-auto flex items-center justify-center">
            <KeyRound className="w-6 h-6" />
          </div>
          <h2 className="font-display font-bold text-lg">NearChat Locked</h2>
          <input
            type="password"
            inputMode="numeric"
            value={pinInput}
            onChange={(e) => setPinInput(e.target.value)}
            placeholder="Enter PIN"
            className="w-full h-11 px-4 rounded-xl bg-slate-50 dark:bg-slate-900 border border-slate-200 dark:border-slate-700 text-center font-mono tracking-widest"
          />
          {pinError && <p className="text-xs text-rose-600">{pinError}</p>}
          <button
            type="submit"
            className="w-full h-11 rounded-xl bg-[#0F766E] text-white text-sm font-semibold cursor-pointer"
          >
            Unlock
          </button>
        </form>
      </div>
    );
  }

  const navItems: { id: MainTab; label: string; icon: React.ReactNode; badge?: number }[] = [
    { id: 'chats', label: t.chats, icon: <MessageSquare className="w-5 h-5" />, badge: totalUnread || undefined },
    { id: 'nearby', label: t.nearby, icon: <Radio className="w-5 h-5" />, badge: nearbyCount || undefined },
    { id: 'calls', label: t.calls, icon: <Phone className="w-5 h-5" /> },
    { id: 'contacts', label: t.contacts, icon: <Users className="w-5 h-5" /> },
    { id: 'settings', label: t.settings, icon: <Settings className="w-5 h-5" /> },
  ];

  const handleOpenConversation = (convId: string) => {
    engine.openConversation(convId);
    setRightMode('chat');
    setMobileShowDetail(true);
  };

  return (
    <div className="h-screen flex flex-col lg:flex-row bg-[#F6F7F5] dark:bg-[#0B1114] text-slate-900 dark:text-slate-100 overflow-hidden">
      {/* Desktop Left Navigation Rail */}
      <aside className="hidden lg:flex w-[76px] flex-col items-center justify-between py-4 bg-white dark:bg-[#111B21] border-e border-slate-200 dark:border-slate-800 shrink-0">
        <div className="flex flex-col items-center gap-4 w-full">
          <div className="w-11 h-11 rounded-2xl bg-[#0F766E] text-white flex items-center justify-center font-display font-bold">
            NC
          </div>

          <nav className="flex flex-col items-center gap-1.5 w-full px-2">
            {navItems.map((item) => {
              const active = activeTab === item.id;
              return (
                <button
                  key={item.id}
                  type="button"
                  onClick={() => {
                    setActiveTab(item.id);
                    if (rightMode !== 'chat') setRightMode('chat');
                  }}
                  title={item.label}
                  className={`relative w-full py-2.5 rounded-xl flex flex-col items-center gap-1 transition-colors cursor-pointer ${
                    active
                      ? 'bg-teal-700/12 text-teal-800 dark:text-teal-300'
                      : 'text-slate-500 dark:text-slate-400 hover:bg-slate-100 dark:hover:bg-slate-800'
                  }`}
                >
                  {item.icon}
                  <span className="text-[10px] font-medium truncate max-w-full px-1">{item.label}</span>
                  {item.badge !== undefined && (
                    <span className="absolute top-1.5 right-2.5 min-w-[16px] h-4 px-1 rounded-full bg-teal-700 text-white text-[10px] font-bold flex items-center justify-center tabular-nums">
                      {item.badge}
                    </span>
                  )}
                </button>
              );
            })}
          </nav>
        </div>

        <div className="flex flex-col items-center gap-2 w-full px-2">
          <button
            type="button"
            onClick={() => {
              setRightMode('mesh');
              setMobileShowDetail(true);
            }}
            title={t.meshInspector}
            className={`w-full py-2.5 rounded-xl flex flex-col items-center gap-1 text-[10px] font-medium cursor-pointer ${
              rightMode === 'mesh'
                ? 'bg-teal-700/12 text-teal-800 dark:text-teal-300'
                : 'text-slate-500 dark:text-slate-400 hover:bg-slate-100 dark:hover:bg-slate-800'
            }`}
          >
            <GitBranch className="w-5 h-5" />
            <span>Mesh</span>
          </button>

          <button
            type="button"
            onClick={() => {
              setRightMode('android');
              setMobileShowDetail(true);
            }}
            title={t.androidStudioCode}
            className={`w-full py-2.5 rounded-xl flex flex-col items-center gap-1 text-[10px] font-medium cursor-pointer ${
              rightMode === 'android'
                ? 'bg-teal-700/12 text-teal-800 dark:text-teal-300'
                : 'text-slate-500 dark:text-slate-400 hover:bg-slate-100 dark:hover:bg-slate-800'
            }`}
          >
            <Code2 className="w-5 h-5" />
            <span>Kotlin</span>
          </button>

          <button
            type="button"
            onClick={() => setShowSosModal(true)}
            title={t.sosButton}
            className="w-11 h-11 rounded-2xl bg-rose-600 hover:bg-rose-700 text-white flex items-center justify-center font-bold text-xs cursor-pointer mt-1"
          >
            SOS
          </button>
        </div>
      </aside>

      {/* Middle List Column */}
      <section
        className={`${
          mobileShowDetail ? 'hidden lg:flex' : 'flex'
        } w-full lg:w-[360px] xl:w-[390px] flex-col bg-white dark:bg-[#111B21] border-e border-slate-200 dark:border-slate-800 min-h-0 flex-1 lg:flex-none`}
      >
        {/* Top bar */}
        <header className="h-14 px-4 border-b border-slate-200 dark:border-slate-800 flex items-center justify-between gap-2 shrink-0">
          <div className="flex items-center gap-2.5 min-w-0">
            <AvatarBadge avatar={engine.profile.avatar} name={engine.profile.displayName} size="sm" />
            <div className="min-w-0">
              <h1 className="font-display font-bold text-base truncate">{t.appName}</h1>
            </div>
          </div>

          <div className="flex items-center gap-1.5 shrink-0">
            <button
              type="button"
              onClick={() => {
                setRightMode('mesh');
                setMobileShowDetail(true);
              }}
              className="lg:hidden min-w-[40px] min-h-[40px] rounded-xl hover:bg-slate-100 dark:hover:bg-slate-800 flex items-center justify-center"
              title="Mesh Inspector"
            >
              <GitBranch className="w-4 h-4" />
            </button>
            <button
              type="button"
              onClick={() => {
                setRightMode('android');
                setMobileShowDetail(true);
              }}
              className="lg:hidden min-w-[40px] min-h-[40px] rounded-xl hover:bg-slate-100 dark:hover:bg-slate-800 flex items-center justify-center"
              title="Android Kotlin Code"
            >
              <Code2 className="w-4 h-4" />
            </button>
            <button
              type="button"
              onClick={() => setShowSosModal(true)}
              className="lg:hidden px-2.5 h-9 rounded-xl bg-rose-600 text-white text-xs font-bold"
            >
              SOS
            </button>
          </div>
        </header>

        {/* Web Demo Separation Banner */}
        <div className="px-4 py-1.5 bg-amber-50 dark:bg-amber-950/30 border-b border-amber-200/80 dark:border-amber-800/50 text-[11px] text-amber-900 dark:text-amber-200 flex items-center justify-between gap-2">
          <span className="truncate">
            Browser Demo (<code className="font-mono">BroadcastChannel</code>) · Native Android in <code className="font-mono">/android-app</code>
          </span>
        </div>

        {/* Incoming connection consent banner */}
        {pendingRequests.length > 0 && (
          <div className="bg-teal-700/10 border-b border-teal-700/20 px-4 py-3 space-y-2">
            {pendingRequests.map((req) => (
              <div key={req.deviceId} className="flex items-center justify-between gap-2">
                <div className="text-xs min-w-0">
                  <span className="font-semibold">{req.displayName}</span> wants to connect
                </div>
                <div className="flex items-center gap-1.5 shrink-0">
                  <button
                    type="button"
                    onClick={() => {
                      engine.acceptConnectionRequest(req.deviceId);
                      setMobileShowDetail(true);
                    }}
                    className="px-2.5 py-1.5 rounded-lg bg-teal-700 text-white text-xs font-semibold cursor-pointer"
                  >
                    {t.accept}
                  </button>
                  <button
                    type="button"
                    onClick={() => engine.declineConnectionRequest(req.deviceId)}
                    className="px-2.5 py-1.5 rounded-lg bg-slate-200 dark:bg-slate-800 text-xs font-medium cursor-pointer"
                  >
                    {t.decline}
                  </button>
                </div>
              </div>
            ))}
          </div>
        )}

        {/* Active Tab Content */}
        <div className="flex-1 min-h-0 flex flex-col">
          {activeTab === 'chats' && (
            <>
              <div className="p-3 border-b border-slate-100 dark:border-slate-800">
                <div className="flex items-center gap-2 px-3 h-10 rounded-xl bg-slate-100 dark:bg-[#202C33]">
                  <Search className="w-4 h-4 text-slate-400 shrink-0" />
                  <input
                    type="text"
                    value={chatSearch}
                    onChange={(e) => setChatSearch(e.target.value)}
                    placeholder={t.searchPlaceholder}
                    className="w-full bg-transparent text-sm focus:outline-none"
                  />
                </div>
              </div>
              <div className="flex-1 overflow-y-auto divide-y divide-slate-100 dark:divide-slate-800">
                {filteredConversations.map((conv) => {
                  const selected = conv.id === engine.activeConvId && rightMode === 'chat';
                  const convPeer = conv.peerDeviceId
                    ? engine.peers.find((p) => p.deviceId === conv.peerDeviceId)
                    : undefined;
                  return (
                    <button
                      key={conv.id}
                      type="button"
                      onClick={() => handleOpenConversation(conv.id)}
                      className={`w-full px-4 py-3.5 flex items-center gap-3 text-left transition-colors cursor-pointer ${
                        selected
                          ? 'bg-teal-700/10 dark:bg-teal-900/20'
                          : 'hover:bg-slate-50 dark:hover:bg-slate-800/40'
                      }`}
                    >
                      <AvatarBadge
                        avatar={conv.avatar}
                        name={conv.title}
                        onlineDot={convPeer?.status === 'connected'}
                      />
                      <div className="flex-1 min-w-0">
                        <div className="flex items-center justify-between gap-2">
                          <span className="font-semibold text-sm truncate flex items-center gap-1.5">
                            {conv.title}
                            {conv.pinned && <Pin className="w-3 h-3 text-slate-400 shrink-0" />}
                            {conv.muted && <VolumeX className="w-3 h-3 text-slate-400 shrink-0" />}
                          </span>
                          <span className="text-[11px] text-slate-500 tabular-nums shrink-0">
                            {new Date(conv.lastMessageAt).toLocaleTimeString([], {
                              hour: '2-digit',
                              minute: '2-digit',
                            })}
                          </span>
                        </div>
                        <div className="flex items-center justify-between gap-2 mt-0.5">
                          <span className="text-xs text-slate-500 dark:text-slate-400 truncate">
                            {convPeer?.isTyping ? t.typing : conv.lastMessageText}
                          </span>
                          {conv.unreadCount > 0 && (
                            <span className="min-w-[20px] h-5 px-1.5 rounded-full bg-teal-700 text-white text-[11px] font-bold flex items-center justify-center tabular-nums shrink-0">
                              {conv.unreadCount}
                            </span>
                          )}
                        </div>
                      </div>
                    </button>
                  );
                })}
              </div>
            </>
          )}

          {activeTab === 'nearby' && (
            <NearbyPane
              language={engine.settings.language}
              nearbyEnabled={engine.settings.nearbyEnabled}
              discoverable={engine.settings.discoverable}
              peers={engine.peers}
              rooms={engine.rooms}
              rtcManual={engine.rtcManual}
              webrtcManualState={engine.webrtcManualState}
              onToggleNearby={(enabled) => engine.updateSettings({ nearbyEnabled: enabled })}
              onToggleDiscoverable={(enabled) => engine.updateSettings({ discoverable: enabled })}
              onSendRequest={engine.sendConnectionRequest}
              onAcceptRequest={(id) => {
                engine.acceptConnectionRequest(id);
                setMobileShowDetail(true);
              }}
              onDeclineRequest={engine.declineConnectionRequest}
              onOpenChat={handleOpenConversation}
              onCreateRoom={(name, pass) => {
                engine.createRoom(name, pass);
                setRightMode('chat');
                setMobileShowDetail(true);
              }}
              onJoinRoom={async (room, pass) => {
                const ok = await engine.joinRoom(room, pass);
                if (ok) {
                  setRightMode('chat');
                  setMobileShowDetail(true);
                }
                return ok;
              }}
            />
          )}

          {activeTab === 'calls' && (
            <CallsPane
              language={engine.settings.language}
              calls={engine.calls}
              onStartCall={engine.startCall}
            />
          )}

          {activeTab === 'contacts' && (
            <ContactsPane
              language={engine.settings.language}
              peers={engine.peers}
              onOpenChat={handleOpenConversation}
              onToggleBlock={engine.toggleBlockPeer}
              onRemoveTrusted={engine.removeTrustedPeer}
            />
          )}

          {activeTab === 'settings' && (
            <SettingsPane
              profile={engine.profile}
              settings={engine.settings}
              onUpdateProfile={engine.updateProfile}
              onUpdateSettings={engine.updateSettings}
              onExportChats={engine.exportChatHistoryText}
              onOpenAndroidStudio={() => {
                setRightMode('android');
                setMobileShowDetail(true);
              }}
              onLockApp={() => setIsLocked(true)}
              onWipeAll={async () => {
                await localDb.wipeAllData();
                window.location.reload();
              }}
            />
          )}
        </div>
      </section>

      {/* Right Main Pane */}
      <main
        className={`${
          mobileShowDetail ? 'flex' : 'hidden lg:flex'
        } flex-1 flex-col min-w-0 min-h-0`}
      >
        {rightMode === 'mesh' ? (
          <div className="flex flex-col h-full">
            <div className="lg:hidden h-14 px-4 bg-white dark:bg-[#111B21] border-b border-slate-200 dark:border-slate-800 flex items-center gap-3">
              <button
                type="button"
                onClick={() => setMobileShowDetail(false)}
                className="text-xs font-semibold text-teal-700"
              >
                ← Back
              </button>
              <span className="font-semibold text-sm">{t.meshInspector}</span>
            </div>
            <div className="flex-1 min-h-0">
              <MeshTopologyPane
                routes={engine.meshRoutes}
                logs={engine.meshLogs}
                queuedCount={engine.queuedCount}
              />
            </div>
          </div>
        ) : rightMode === 'android' ? (
          <div className="flex flex-col h-full">
            <div className="lg:hidden h-14 px-4 bg-white dark:bg-[#111B21] border-b border-slate-200 dark:border-slate-800 flex items-center gap-3">
              <button
                type="button"
                onClick={() => setMobileShowDetail(false)}
                className="text-xs font-semibold text-teal-700"
              >
                ← Back
              </button>
              <span className="font-semibold text-sm">{t.androidStudioCode}</span>
            </div>
            <div className="flex-1 min-h-0">
              <AndroidStudioPane />
            </div>
          </div>
        ) : activeConversation ? (
          <ChatThreadPane
            profile={engine.profile}
            language={engine.settings.language}
            conversation={activeConversation}
            peer={activePeer}
            messages={engine.messages}
            allConversations={engine.conversations}
            onBackMobile={() => setMobileShowDetail(false)}
            onSendMessage={engine.sendMessage}
            onTyping={engine.sendTyping}
            onDeleteMessage={engine.deleteMessageLocally}
            onTogglePin={engine.togglePinConversation}
            onToggleMute={engine.toggleMuteConversation}
            onClearHistory={engine.clearConversationHistory}
            onStartCall={engine.startCall}
            onWalkieTalkie={engine.broadcastWalkieTalkie}
            onBlockPeer={engine.toggleBlockPeer}
          />
        ) : (
          <div className="flex-1 flex items-center justify-center p-8 chat-canvas-light dark:chat-canvas-dark">
            <div className="max-w-lg w-full bg-white dark:bg-[#111B21] border border-slate-200 dark:border-slate-800 rounded-3xl p-8 text-center space-y-5 shadow-xs">
              <div className="w-14 h-14 rounded-2xl bg-teal-700/12 text-teal-700 dark:text-teal-400 mx-auto flex items-center justify-center">
                <Lock className="w-7 h-7" />
              </div>
              <div className="space-y-2">
                <h2 className="font-display text-xl font-bold">{t.noChatSelected}</h2>
                <p className="text-sm text-slate-600 dark:text-slate-400 leading-relaxed">
                  {t.noChatHint}
                </p>
              </div>
              <div className="flex flex-wrap items-center justify-center gap-2.5 pt-2">
                <button
                  type="button"
                  onClick={() => setActiveTab('nearby')}
                  className="h-10 px-4 rounded-xl bg-[#0F766E] text-white text-xs font-semibold cursor-pointer"
                >
                  Open {t.nearby}
                </button>
                <button
                  type="button"
                  onClick={() => setRightMode('mesh')}
                  className="h-10 px-4 rounded-xl border border-slate-200 dark:border-slate-700 text-xs font-semibold cursor-pointer"
                >
                  {t.meshInspector}
                </button>
                <button
                  type="button"
                  onClick={() => setRightMode('android')}
                  className="h-10 px-4 rounded-xl border border-slate-200 dark:border-slate-700 text-xs font-semibold cursor-pointer"
                >
                  {t.androidStudioCode}
                </button>
              </div>
            </div>
          </div>
        )}
      </main>

      {/* Mobile Bottom Tab Bar (hidden when inside detail pane) */}
      {!mobileShowDetail && (
        <nav className="lg:hidden grid grid-cols-5 h-16 bg-white/95 dark:bg-[#111B21]/95 backdrop-blur-md border-t border-slate-200 dark:border-slate-800 shrink-0">
          {navItems.map((item) => {
            const active = activeTab === item.id;
            return (
              <button
                key={item.id}
                type="button"
                onClick={() => setActiveTab(item.id)}
                className={`relative flex flex-col items-center justify-center min-h-[44px] gap-0.5 ${
                  active ? 'text-teal-700 dark:text-teal-400' : 'text-slate-500 dark:text-slate-400'
                }`}
              >
                {item.icon}
                <span className="text-[10px] font-medium truncate max-w-full px-1">{item.label}</span>
                {item.badge !== undefined && (
                  <span className="absolute top-1.5 right-3 min-w-[16px] h-4 px-1 rounded-full bg-teal-700 text-white text-[10px] font-bold flex items-center justify-center tabular-nums">
                    {item.badge}
                  </span>
                )}
              </button>
            );
          })}
        </nav>
      )}

      {/* SOS Broadcast Confirmation Modal */}
      {showSosModal && (
        <div className="fixed inset-0 z-50 bg-black/60 backdrop-blur-xs flex items-center justify-center p-4">
          <div className="bg-white dark:bg-[#111B21] border border-slate-200 dark:border-slate-800 rounded-3xl max-w-sm w-full p-6 space-y-4">
            <div className="flex items-center justify-between">
              <div className="flex items-center gap-2 text-rose-600 font-display font-bold">
                <AlertTriangle className="w-5 h-5" />
                <span>{t.sosConfirmTitle}</span>
              </div>
              <button type="button" onClick={() => setShowSosModal(false)}>
                <X className="w-5 h-5" />
              </button>
            </div>
            <p className="text-xs text-slate-600 dark:text-slate-400 leading-relaxed">
              {t.sosConfirmBody}
            </p>
            <input
              type="text"
              value={sosNote}
              onChange={(e) => setSosNote(e.target.value)}
              placeholder="Optional emergency details…"
              className="w-full h-10 px-3 rounded-xl bg-slate-50 dark:bg-slate-900 border border-slate-200 dark:border-slate-700 text-sm"
            />
            <div className="flex gap-2">
              <button
                type="button"
                onClick={() => setShowSosModal(false)}
                className="flex-1 h-11 rounded-xl bg-slate-100 dark:bg-slate-800 text-xs font-semibold cursor-pointer"
              >
                {t.cancel}
              </button>
              <button
                type="button"
                onClick={() => {
                  engine.sendSosBroadcast(sosNote);
                  setSosNote('');
                  setShowSosModal(false);
                  setRightMode('chat');
                  setMobileShowDetail(true);
                }}
                className="flex-1 h-11 rounded-xl bg-rose-600 hover:bg-rose-700 text-white text-xs font-semibold cursor-pointer"
              >
                {t.sendSosNow}
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Active Call Overlay */}
      {engine.activeCall && (
        <CallOverlay
          call={engine.activeCall}
          language={engine.settings.language}
          onAccept={engine.acceptIncomingCall}
          onEndOrReject={engine.endOrRejectCall}
          onToggleMic={engine.toggleCallMic}
          onToggleCamera={engine.toggleCallCamera}
          onToggleSpeaker={engine.toggleCallSpeaker}
          onSwitchCamera={engine.switchCallCamera}
        />
      )}

      {/* Subtle Toast */}
      {engine.toast && (
        <div className="fixed bottom-20 lg:bottom-6 left-1/2 -translate-x-1/2 z-50 px-4 py-2.5 rounded-xl bg-slate-900 dark:bg-slate-100 text-white dark:text-slate-900 text-xs font-medium shadow-lg">
          {engine.toast}
        </div>
      )}
    </div>
  );
}
