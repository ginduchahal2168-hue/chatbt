import {
  AppSettings,
  CallRecord,
  ChatMessage,
  Conversation,
  LocalProfile,
  NearbyRoom,
  PeerDevice,
} from '../types/nearchat';

const DB_NAME = 'nearchat-local-db';
const DB_VERSION = 1;

const STORES = {
  META: 'meta',
  PEERS: 'peers',
  CONVERSATIONS: 'conversations',
  MESSAGES: 'messages',
  ROOMS: 'rooms',
  CALLS: 'calls',
} as const;

export const DEFAULT_SETTINGS: AppSettings = {
  theme: 'light',
  language: 'en',
  nearbyEnabled: true,
  discoverable: true,
  autoConnectTrusted: true,
  whoCanConnect: 'everyone',
  notificationsEnabled: true,
  soundEnabled: true,
  batterySaverMode: false,
  disappearingTimerSec: 0,
  appLockPin: null,
};

function openDb(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const request = indexedDB.open(DB_NAME, DB_VERSION);
    request.onupgradeneeded = () => {
      const db = request.result;
      if (!db.objectStoreNames.contains(STORES.META)) {
        db.createObjectStore(STORES.META);
      }
      if (!db.objectStoreNames.contains(STORES.PEERS)) {
        db.createObjectStore(STORES.PEERS, { keyPath: 'deviceId' });
      }
      if (!db.objectStoreNames.contains(STORES.CONVERSATIONS)) {
        db.createObjectStore(STORES.CONVERSATIONS, { keyPath: 'id' });
      }
      if (!db.objectStoreNames.contains(STORES.MESSAGES)) {
        const msgStore = db.createObjectStore(STORES.MESSAGES, { keyPath: 'id' });
        msgStore.createIndex('conversationId', 'conversationId', { unique: false });
      }
      if (!db.objectStoreNames.contains(STORES.ROOMS)) {
        db.createObjectStore(STORES.ROOMS, { keyPath: 'id' });
      }
      if (!db.objectStoreNames.contains(STORES.CALLS)) {
        db.createObjectStore(STORES.CALLS, { keyPath: 'id' });
      }
    };
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error);
  });
}

async function getMeta<T>(key: string): Promise<T | null> {
  const db = await openDb();
  return new Promise((resolve, reject) => {
    const tx = db.transaction(STORES.META, 'readonly');
    const req = tx.objectStore(STORES.META).get(key);
    req.onsuccess = () => resolve((req.result as T) ?? null);
    req.onerror = () => reject(req.error);
  });
}

async function setMeta<T>(key: string, value: T): Promise<void> {
  const db = await openDb();
  return new Promise((resolve, reject) => {
    const tx = db.transaction(STORES.META, 'readwrite');
    tx.objectStore(STORES.META).put(value, key);
    tx.oncomplete = () => resolve();
    tx.onerror = () => reject(tx.error);
  });
}

async function getAllFromStore<T>(storeName: string): Promise<T[]> {
  const db = await openDb();
  return new Promise((resolve, reject) => {
    const tx = db.transaction(storeName, 'readonly');
    const req = tx.objectStore(storeName).getAll();
    req.onsuccess = () => resolve((req.result as T[]) ?? []);
    req.onerror = () => reject(req.error);
  });
}

async function putInStore<T>(storeName: string, item: T): Promise<void> {
  const db = await openDb();
  return new Promise((resolve, reject) => {
    const tx = db.transaction(storeName, 'readwrite');
    tx.objectStore(storeName).put(item);
    tx.oncomplete = () => resolve();
    tx.onerror = () => reject(tx.error);
  });
}

async function deleteFromStore(storeName: string, key: string): Promise<void> {
  const db = await openDb();
  return new Promise((resolve, reject) => {
    const tx = db.transaction(storeName, 'readwrite');
    tx.objectStore(storeName).delete(key);
    tx.oncomplete = () => resolve();
    tx.onerror = () => reject(tx.error);
  });
}

async function clearStore(storeName: string): Promise<void> {
  const db = await openDb();
  return new Promise((resolve, reject) => {
    const tx = db.transaction(storeName, 'readwrite');
    tx.objectStore(storeName).clear();
    tx.oncomplete = () => resolve();
    tx.onerror = () => reject(tx.error);
  });
}

export const localDb = {
  getProfile: () => getMeta<LocalProfile>('profile'),
  saveProfile: (profile: LocalProfile) => setMeta('profile', profile),

  getSettings: async (): Promise<AppSettings> => {
    const saved = await getMeta<AppSettings>('settings');
    return saved ? { ...DEFAULT_SETTINGS, ...saved } : DEFAULT_SETTINGS;
  },
  saveSettings: (settings: AppSettings) => setMeta('settings', settings),

  getPeers: () => getAllFromStore<PeerDevice>(STORES.PEERS),
  savePeer: (peer: PeerDevice) => putInStore(STORES.PEERS, peer),
  deletePeer: (deviceId: string) => deleteFromStore(STORES.PEERS, deviceId),

  getConversations: () => getAllFromStore<Conversation>(STORES.CONVERSATIONS),
  saveConversation: (conv: Conversation) => putInStore(STORES.CONVERSATIONS, conv),
  deleteConversation: (id: string) => deleteFromStore(STORES.CONVERSATIONS, id),

  getMessages: () => getAllFromStore<ChatMessage>(STORES.MESSAGES),
  saveMessage: (msg: ChatMessage) => putInStore(STORES.MESSAGES, msg),
  deleteMessage: (id: string) => deleteFromStore(STORES.MESSAGES, id),
  clearConversationMessages: async (conversationId: string) => {
    const all = await getAllFromStore<ChatMessage>(STORES.MESSAGES);
    const db = await openDb();
    const tx = db.transaction(STORES.MESSAGES, 'readwrite');
    const store = tx.objectStore(STORES.MESSAGES);
    for (const m of all) {
      if (m.conversationId === conversationId) {
        store.delete(m.id);
      }
    }
    return new Promise<void>((resolve, reject) => {
      tx.oncomplete = () => resolve();
      tx.onerror = () => reject(tx.error);
    });
  },

  getRooms: () => getAllFromStore<NearbyRoom>(STORES.ROOMS),
  saveRoom: (room: NearbyRoom) => putInStore(STORES.ROOMS, room),

  getCalls: () => getAllFromStore<CallRecord>(STORES.CALLS),
  saveCall: (call: CallRecord) => putInStore(STORES.CALLS, call),

  clearMediaCache: async () => {
    const all = await getAllFromStore<ChatMessage>(STORES.MESSAGES);
    const db = await openDb();
    const tx = db.transaction(STORES.MESSAGES, 'readwrite');
    const store = tx.objectStore(STORES.MESSAGES);
    for (const m of all) {
      if (m.attachment) {
        store.put({
          ...m,
          attachment: {
            ...m.attachment,
            dataUrl: '',
          },
          text: m.text || `[Cleared cached media: ${m.attachment.name}]`,
        });
      }
    }
    return new Promise<void>((resolve, reject) => {
      tx.oncomplete = () => resolve();
      tx.onerror = () => reject(tx.error);
    });
  },

  estimateStorageBytes: async (): Promise<number> => {
    const [peers, convs, msgs, rooms, calls] = await Promise.all([
      getAllFromStore(STORES.PEERS),
      getAllFromStore(STORES.CONVERSATIONS),
      getAllFromStore(STORES.MESSAGES),
      getAllFromStore(STORES.ROOMS),
      getAllFromStore(STORES.CALLS),
    ]);
    return new Blob([JSON.stringify({ peers, convs, msgs, rooms, calls })]).size;
  },

  wipeAllData: async () => {
    await Promise.all([
      clearStore(STORES.META),
      clearStore(STORES.PEERS),
      clearStore(STORES.CONVERSATIONS),
      clearStore(STORES.MESSAGES),
      clearStore(STORES.ROOMS),
      clearStore(STORES.CALLS),
    ]);
  },
};
