import { AppLanguage } from '../types/nearchat';

export const LANGUAGE_LABELS: Record<AppLanguage, { name: string; nativeName: string; dir: 'ltr' | 'rtl' }> = {
  en: { name: 'English', nativeName: 'English', dir: 'ltr' },
  pa: { name: 'Punjabi', nativeName: 'ਪੰਜਾਬੀ', dir: 'ltr' },
  hi: { name: 'Hindi', nativeName: 'हिन्दी', dir: 'ltr' },
  ur: { name: 'Urdu', nativeName: 'اردو', dir: 'rtl' },
};

type TranslationKeys = {
  appName: string;
  tagline: string;
  onboardingTitle: string;
  onboardingSubtitle: string;
  displayNameLabel: string;
  displayNamePlaceholder: string;
  chooseAvatarColor: string;
  uploadPhoto: string;
  languageLabel: string;
  permissionsTitle: string;
  permissionsNote: string;
  startUsingApp: string;
  chats: string;
  nearby: string;
  calls: string;
  contacts: string;
  settings: string;
  searchPlaceholder: string;
  nearbyModeOn: string;
  nearbyModeOff: string;
  discoveringPeers: string;
  noPeersFound: string;
  openSecondTabHint: string;
  openSecondTabBtn: string;
  connect: string;
  accept: string;
  decline: string;
  connected: string;
  requestSent: string;
  outOfRange: string;
  directLink: string;
  relayedLink: string;
  typeMessage: string;
  send: string;
  typing: string;
  noChatSelected: string;
  noChatHint: string;
  voiceNoteHold: string;
  recording: string;
  roomsTitle: string;
  createRoom: string;
  everyoneNearby: string;
  sosButton: string;
  sosConfirmTitle: string;
  sosConfirmBody: string;
  sendSosNow: string;
  cancel: string;
  voiceCall: string;
  videoCall: string;
  incomingCall: string;
  outgoingCall: string;
  muteMic: string;
  speaker: string;
  endCall: string;
  safetyNumber: string;
  verifyKeys: string;
  meshInspector: string;
  androidStudioCode: string;
  downloadZip: string;
  darkTheme: string;
  lightTheme: string;
  anonymousMode: string;
  autoConnect: string;
  discoverableToggle: string;
  exportChats: string;
  clearCache: string;
  clearAllData: string;
  blockedDevices: string;
  trustedContacts: string;
  disappearingMessages: string;
  appLockPin: string;
  walkieTalkie: string;
  holdToTalk: string;
};

const EN: TranslationKeys = {
  appName: 'NearChat',
  tagline: 'Offline P2P Messenger & Mesh',
  onboardingTitle: 'Set up your local identity',
  onboardingSubtitle: 'No account, phone number, email, or cloud server required. Everything stays on your device.',
  displayNameLabel: 'Display Name',
  displayNamePlaceholder: 'Enter your name (e.g. Aarav)',
  chooseAvatarColor: 'Avatar Accent',
  uploadPhoto: 'Upload Photo',
  languageLabel: 'Interface Language',
  permissionsTitle: 'Local Permissions & Capabilities',
  permissionsNote: 'Microphone and camera are requested only when you record voice notes or start a call.',
  startUsingApp: 'Enter NearChat',
  chats: 'Chats',
  nearby: 'Nearby',
  calls: 'Calls',
  contacts: 'Contacts',
  settings: 'Settings',
  searchPlaceholder: 'Search messages or contacts…',
  nearbyModeOn: 'Browser Demo Discovery Active',
  nearbyModeOff: 'Browser Demo Discovery Paused',
  discoveringPeers: 'Scanning same-browser BroadcastChannel tabs (demo)…',
  noPeersFound: 'No browser demo peers detected yet.',
  openSecondTabHint: 'Open a second NearChat window in this same browser to test simulated BroadcastChannel delivery, or build /android-app for real Bluetooth & Wi-Fi Direct.',
  openSecondTabBtn: 'Open Second Browser Tab',
  connect: 'Connect',
  accept: 'Accept',
  decline: 'Decline',
  connected: 'Connected',
  requestSent: 'Request Sent',
  outOfRange: 'Out of range',
  directLink: 'Direct',
  relayedLink: 'Relayed',
  typeMessage: 'Message (E2EE)…',
  send: 'Send',
  typing: 'typing…',
  noChatSelected: 'Select a conversation or nearby peer',
  noChatHint: 'Messages are encrypted end-to-end with ECDH + AES-256-GCM and stored locally in IndexedDB.',
  voiceNoteHold: 'Record voice note',
  recording: 'Recording… Tap to send',
  roomsTitle: 'Nearby Rooms',
  createRoom: 'New Room',
  everyoneNearby: 'Everyone Nearby (Public)',
  sosButton: 'SOS Broadcast',
  sosConfirmTitle: 'Send Emergency SOS Broadcast?',
  sosConfirmBody: 'Broadcasts an urgent alert and your coordinates (if permitted) to all reachable nearby and mesh-relayed devices.',
  sendSosNow: 'Broadcast SOS',
  cancel: 'Cancel',
  voiceCall: 'Voice Call',
  videoCall: 'Video Call',
  incomingCall: 'Incoming P2P Call',
  outgoingCall: 'Calling nearby peer…',
  muteMic: 'Mute',
  speaker: 'Speaker',
  endCall: 'End Call',
  safetyNumber: 'Safety Fingerprint',
  verifyKeys: 'Verify Encryption Keys',
  meshInspector: 'Mesh Topology & Routing',
  androidStudioCode: 'Android Kotlin Source',
  downloadZip: 'Download Android Project (.zip)',
  darkTheme: 'Dark Mode',
  lightTheme: 'Light Mode',
  anonymousMode: 'Anonymous Mode',
  autoConnect: 'Auto-reconnect Trusted',
  discoverableToggle: 'Discoverable Nearby',
  exportChats: 'Export Chat History (.txt)',
  clearCache: 'Clear Media Cache',
  clearAllData: 'Wipe Local Profile & Data',
  blockedDevices: 'Blocked Devices',
  trustedContacts: 'Trusted Contacts',
  disappearingMessages: 'Auto-delete Timer',
  appLockPin: 'App Lock PIN',
  walkieTalkie: 'Walkie-Talkie (PTT)',
  holdToTalk: 'Hold to Broadcast Voice',
};

const PA: TranslationKeys = {
  appName: 'ਨੀਅਰਚੈਟ (NearChat)',
  tagline: 'ਆਫ਼ਲਾਈਨ P2P ਮੈਸੇਂਜਰ ਅਤੇ ਮੈਸ਼',
  onboardingTitle: 'ਆਪਣੀ ਲੋਕਲ ਪਛਾਣ ਬਣਾਓ',
  onboardingSubtitle: 'ਕੋਈ ਲੌਗਇਨ, ਫ਼ੋਨ ਨੰਬਰ, ਈਮੇਲ ਜਾਂ ਸਰਵਰ ਨਹੀਂ। ਸਾਰਾ ਡੇਟਾ ਤੁਹਾਡੇ ਡਿਵਾਈਸ ਤੇ ਰਹਿੰਦਾ ਹੈ।',
  displayNameLabel: 'ਤੁਹਾਡਾ ਨਾਮ',
  displayNamePlaceholder: 'ਨਾਮ ਲਿਖੋ (ਜਿਵੇਂ ਹਰਪ੍ਰੀਤ)',
  chooseAvatarColor: 'ਅਵਤਾਰ ਰੰਗ',
  uploadPhoto: 'ਫ਼ੋਟੋ ਲਗਾਓ',
  languageLabel: 'ਭਾਸ਼ਾ ਚੁਣੋ',
  permissionsTitle: 'ਲੋਕਲ ਇਜਾਜ਼ਤਾਂ',
  permissionsNote: 'ਮਾਈਕ੍ਰੋਫ਼ੋਨ ਅਤੇ ਕੈਮਰਾ ਸਿਰਫ਼ ਕਾਲ ਜਾਂ ਵੌਇਸ ਨੋਟ ਵੇਲੇ ਹੀ ਮੰਗਿਆ ਜਾਵੇਗਾ।',
  startUsingApp: 'NearChat ਸ਼ੁਰੂ ਕਰੋ',
  chats: 'ਚੈਟਾਂ',
  nearby: 'ਨੇੜਲੇ',
  calls: 'ਕਾਲਾਂ',
  contacts: 'ਸੰਪਰਕ',
  settings: 'ਸੈਟਿੰਗਾਂ',
  searchPlaceholder: 'ਸੁਨੇਹੇ ਜਾਂ ਸੰਪਰਕ ਲੱਭੋ…',
  nearbyModeOn: 'ਨੇੜਲੀ ਖੋਜ ਚਾਲੂ ਹੈ',
  nearbyModeOff: 'ਨੇੜਲੀ ਖੋਜ ਬੰਦ ਹੈ',
  discoveringPeers: 'ਨੇੜਲੇ ਡਿਵਾਈਸ ਲੱਭੇ ਜਾ ਰਹੇ ਹਨ…',
  noPeersFound: 'ਹਾਲੇ ਕੋਈ ਨੇੜਲਾ ਡਿਵਾਈਸ ਨਹੀਂ ਮਿਲਿਆ।',
  openSecondTabHint: 'ਲਾਈਵ P2P ਚੈਟ, ਮੈਸ਼ ਰੀਲੇਅ ਅਤੇ ਕਾਲ ਟੈਸਟ ਕਰਨ ਲਈ ਦੂਜੀ ਵਿੰਡੋ ਖੋਲ੍ਹੋ ਜਾਂ WebRTC QR ਨਾਲ ਜੋੜੋ।',
  openSecondTabBtn: 'ਦੂਜੀ ਡਿਵਾਈਸ ਵਿੰਡੋ ਖੋਲ੍ਹੋ',
  connect: 'ਜੁੜੋ',
  accept: 'ਮਨਜ਼ੂਰ',
  decline: 'ਰੱਦ ਕਰੋ',
  connected: 'ਜੁੜਿਆ ਹੋਇਆ',
  requestSent: 'ਬੇਨਤੀ ਭੇਜੀ ਗਈ',
  outOfRange: 'ਰੇਂਜ ਤੋਂ ਬਾਹਰ',
  directLink: 'ਸਿੱਧਾ',
  relayedLink: 'ਰੀਲੇਅ',
  typeMessage: 'ਸੁਨੇਹਾ ਲਿਖੋ (E2EE)…',
  send: 'ਭੇਜੋ',
  typing: 'ਲਿਖ ਰਿਹਾ ਹੈ…',
  noChatSelected: 'ਕੋਈ ਚੈਟ ਜਾਂ ਨੇੜਲਾ ਡਿਵਾਈਸ ਚੁਣੋ',
  noChatHint: 'ਸੁਨੇਹੇ ECDH + AES-256-GCM ਨਾਲ ਐਨਕ੍ਰਿਪਟ ਹਨ ਅਤੇ ਲੋਕਲ ਸਟੋਰ ਹੁੰਦੇ ਹਨ।',
  voiceNoteHold: 'ਵੌਇਸ ਨੋਟ ਰਿਕਾਰਡ ਕਰੋ',
  recording: 'ਰਿਕਾਰਡਿੰਗ… ਭੇਜਣ ਲਈ ਟੈਪ ਕਰੋ',
  roomsTitle: 'ਨੇੜਲੇ ਰੂਮ',
  createRoom: 'ਨਵਾਂ ਰੂਮ',
  everyoneNearby: 'ਸਾਰੇ ਨੇੜਲੇ (ਪਬਲਿਕ)',
  sosButton: 'SOS ਐਮਰਜੈਂਸੀ',
  sosConfirmTitle: 'SOS ਐਮਰਜੈਂਸੀ ਸੁਨੇਹਾ ਭੇਜਣਾ ਹੈ?',
  sosConfirmBody: 'ਇਹ ਨੇੜਲੇ ਸਾਰੇ ਡਿਵਾਈਸਾਂ ਨੂੰ ਤੁਰੰਤ ਚੇਤਾਵਨੀ ਭੇਜੇਗਾ।',
  sendSosNow: 'SOS ਭੇਜੋ',
  cancel: 'ਰੱਦ ਕਰੋ',
  voiceCall: 'ਵੌਇਸ ਕਾਲ',
  videoCall: 'ਵੀਡੀਓ ਕਾਲ',
  incomingCall: 'ਆ ਰਹੀ P2P ਕਾਲ',
  outgoingCall: 'ਕਾਲ ਕੀਤੀ ਜਾ ਰਹੀ ਹੈ…',
  muteMic: 'ਮਿਊਟ',
  speaker: 'ਸਪੀਕਰ',
  endCall: 'ਕਾਲ ਬੰਦ',
  safetyNumber: 'ਸੁਰੱਖਿਆ ਕੋਡ',
  verifyKeys: 'ਕੁੰਜੀਆਂ ਦੀ ਜਾਂਚ',
  meshInspector: 'ਮੈਸ਼ ਨੈੱਟਵਰਕ',
  androidStudioCode: 'ਐਂਡਰਾਇਡ ਕੋਟਲਿਨ ਕੋਡ',
  downloadZip: 'ਐਂਡਰਾਇਡ ਪ੍ਰੋਜੈਕਟ (.zip)',
  darkTheme: 'ਡਾਰਕ ਮੋਡ',
  lightTheme: 'ਲਾਈਟ ਮੋਡ',
  anonymousMode: 'ਗੁਪਤ ਮੋਡ',
  autoConnect: 'ਭਰੋਸੇਮੰਦ ਨਾਲ ਆਟੋ-ਕਨੈਕਟ',
  discoverableToggle: 'ਨੇੜੇ ਦਿਖਾਈ ਦੇਣਾ',
  exportChats: 'ਚੈਟ ਐਕਸਪੋਰਟ (.txt)',
  clearCache: 'ਕੈਸ਼ ਸਾਫ਼ ਕਰੋ',
  clearAllData: 'ਸਾਰਾ ਡੇਟਾ ਮਿਟਾਓ',
  blockedDevices: 'ਬਲੌਕ ਕੀਤੇ ਡਿਵਾਈਸ',
  trustedContacts: 'ਭਰੋਸੇਮੰਦ ਸੰਪਰਕ',
  disappearingMessages: 'ਆਟੋ-ਡਿਲੀਟ ਟਾਈਮਰ',
  appLockPin: 'ਐਪ ਲੌਕ ਪਿੰਨ',
  walkieTalkie: 'ਵਾਕੀ-ਟਾਕੀ (PTT)',
  holdToTalk: 'ਬੋਲਣ ਲਈ ਦਬਾ ਕੇ ਰੱਖੋ',
};

const HI: TranslationKeys = {
  appName: 'नियरचैट (NearChat)',
  tagline: 'ऑफ़लाइन P2P मैसेंजर और मेश',
  onboardingTitle: 'अपनी लोकल पहचान बनाएं',
  onboardingSubtitle: 'कोई लॉगिन, फ़ोन नंबर, ईमेल या सर्वर नहीं। सारा डेटा आपके डिवाइस पर सुरक्षित रहता है।',
  displayNameLabel: 'आपका नाम',
  displayNamePlaceholder: 'नाम लिखें (जैसे आरव)',
  chooseAvatarColor: 'अवतार रंग',
  uploadPhoto: 'फ़ोटो चुनें',
  languageLabel: 'भाषा चुनें',
  permissionsTitle: 'लोकल अनुमतियाँ',
  permissionsNote: 'माइक और कैमरा केवल वॉइस नोट या कॉल शुरू करने पर माँगा जाएगा।',
  startUsingApp: 'NearChat शुरू करें',
  chats: 'चैट',
  nearby: 'आस-पास',
  calls: 'कॉल',
  contacts: 'संपर्क',
  settings: 'सेटिंग्स',
  searchPlaceholder: 'संदेश या संपर्क खोजें…',
  nearbyModeOn: 'आस-पास की खोज चालू है',
  nearbyModeOff: 'आस-पास की खोज बंद है',
  discoveringPeers: 'आस-पास के डिवाइस खोजे जा रहे हैं…',
  noPeersFound: 'अभी कोई डिवाइस नहीं मिला।',
  openSecondTabHint: 'लाइव P2P चैट, मेश रिले और कॉल टेस्ट करने के लिए दूसरा विंडो खोलें या WebRTC QR से जोड़ें।',
  openSecondTabBtn: 'दूसरा डिवाइस विंडो खोलें',
  connect: 'जुड़ें',
  accept: 'स्वीकार करें',
  decline: 'अस्वीकार करें',
  connected: 'जुड़ा हुआ',
  requestSent: 'अनुरोध भेजा गया',
  outOfRange: 'रेंज से बाहर',
  directLink: 'डायरेक्ट',
  relayedLink: 'रिले',
  typeMessage: 'संदेश लिखें (E2EE)…',
  send: 'भेजें',
  typing: 'लिख रहे हैं…',
  noChatSelected: 'कोई चैट या आस-पास का डिवाइस चुनें',
  noChatHint: 'संदेश ECDH + AES-256-GCM से एन्क्रिप्टेड हैं और लोकल IndexedDB में सेव रहते हैं।',
  voiceNoteHold: 'वॉइस नोट रिकॉर्ड करें',
  recording: 'रिकॉर्डिंग… भेजने के लिए टैप करें',
  roomsTitle: 'आस-पास के रूम',
  createRoom: 'नया रूम',
  everyoneNearby: 'सभी आस-पास (पब्लिक)',
  sosButton: 'SOS आपातकाल',
  sosConfirmTitle: 'आपातकालीन SOS भेजें?',
  sosConfirmBody: 'यह आस-पास के सभी डिवाइसों को तुरंत आपात संदेश भेजेगा।',
  sendSosNow: 'SOS भेजें',
  cancel: 'रद्द करें',
  voiceCall: 'वॉइस कॉल',
  videoCall: 'वीडियो कॉल',
  incomingCall: 'आ रही P2P कॉल',
  outgoingCall: 'कॉल की जा रही है…',
  muteMic: 'म्यूट',
  speaker: 'स्पीकर',
  endCall: 'कॉल समाप्त',
  safetyNumber: 'सुरक्षा फ़िंगरप्रिंट',
  verifyKeys: 'एन्क्रिप्शन सत्यापित करें',
  meshInspector: 'मेश नेटवर्क रूटिंग',
  androidStudioCode: 'एंड्रॉइड कोटलिन कोड',
  downloadZip: 'एंड्रॉइड प्रोजेक्ट (.zip)',
  darkTheme: 'डार्क मोड',
  lightTheme: 'लाइट मोड',
  anonymousMode: 'गुमनाम मोड',
  autoConnect: 'विश्वसनीय ऑटो-कनेक्ट',
  discoverableToggle: 'आस-पास दिखें',
  exportChats: 'चैट एक्सपोर्ट (.txt)',
  clearCache: 'मीडिया कैश साफ़ करें',
  clearAllData: 'सारा लोकल डेटा मिटाएं',
  blockedDevices: 'ब्लॉक डिवाइस',
  trustedContacts: 'विश्वसनीय संपर्क',
  disappearingMessages: 'ऑटो-डिलीट टाइमर',
  appLockPin: 'ऐप लॉक पिन',
  walkieTalkie: 'वॉकी-टॉकी (PTT)',
  holdToTalk: 'बोलने के लिए दबाएं',
};

const UR: TranslationKeys = {
  appName: 'نیئر چیٹ (NearChat)',
  tagline: 'آف لائن P2P میسنجر اور میش',
  onboardingTitle: 'اپنی مقامی شناخت بنائیں',
  onboardingSubtitle: 'کوئی لاگ ان، فون نمبر، ای میل یا سرور نہیں۔ تمام ڈیٹا آپ کے فون پر محفوظ رہتا ہے۔',
  displayNameLabel: 'ظاہری نام',
  displayNamePlaceholder: 'اپنا نام لکھیں (مثلاً زین)',
  chooseAvatarColor: 'پروفائل رنگ',
  uploadPhoto: 'تصویر لگائیں',
  languageLabel: 'زبان منتخب کریں',
  permissionsTitle: 'مقامی اجازتیں',
  permissionsNote: 'مائیک اور کیمرا صرف وائس نوٹ یا کال کے وقت مانگا جائے گا۔',
  startUsingApp: 'NearChat شروع کریں',
  chats: 'چیٹس',
  nearby: 'قریبی',
  calls: 'کالز',
  contacts: 'رابطے',
  settings: 'سیٹنگز',
  searchPlaceholder: 'پیغامات یا رابطے تلاش کریں…',
  nearbyModeOn: 'قریبی تلاش فعال ہے',
  nearbyModeOff: 'قریبی تلاش بند ہے',
  discoveringPeers: 'قریبی ڈیوائسز تلاش کی جا رہی ہیں…',
  noPeersFound: 'ابھی کوئی قریبی ڈیوائس نہیں ملی۔',
  openSecondTabHint: 'لائیو P2P چیٹ، میش ریلے اور کال ٹیسٹ کرنے کے لیے دوسری ونڈو کھولیں یا WebRTC QR سے جوڑیں۔',
  openSecondTabBtn: 'دوسری ڈیوائس ونڈو کھولیں',
  connect: 'جڑیں',
  accept: 'قبول کریں',
  decline: 'مسترد کریں',
  connected: 'منسلک',
  requestSent: 'درخواست بھیجی گئی',
  outOfRange: 'رینج سے باہر',
  directLink: 'براہ راست',
  relayedLink: 'ریلے',
  typeMessage: 'پیغام لکھیں (E2EE)…',
  send: 'بھیجیں',
  typing: 'لکھ رہے ہیں…',
  noChatSelected: 'کوئی چیٹ یا قریبی صارف منتخب کریں',
  noChatHint: 'پیغامات ECDH + AES-256-GCM سے خفیہ اور مقامی طور پر محفوظ ہیں۔',
  voiceNoteHold: 'وائس نوٹ ریکارڈ کریں',
  recording: 'ریکارڈنگ… بھیجنے کے لیے ٹیپ کریں',
  roomsTitle: 'قریبی رومز',
  createRoom: 'نیا روم',
  everyoneNearby: 'سب قریبی (عوامی)',
  sosButton: 'SOS ایمرجنسی',
  sosConfirmTitle: 'ہنگامی SOS الرٹ بھیجیں؟',
  sosConfirmBody: 'یہ قریبی تمام ڈیوائسز کو فوری ہنگامی پیغام بھیجے گا۔',
  sendSosNow: 'SOS بھیجیں',
  cancel: 'منسوخ',
  voiceCall: 'وائس کال',
  videoCall: 'ویڈیو کال',
  incomingCall: 'آنے والی P2P کال',
  outgoingCall: 'کال ملائی جا رہی ہے…',
  muteMic: 'میوٹ',
  speaker: 'سپیکر',
  endCall: 'کال بند',
  safetyNumber: 'حفاظتی کوڈ',
  verifyKeys: 'انکرپشن کی تصدیق',
  meshInspector: 'میش نیٹ ورک روٹنگ',
  androidStudioCode: 'اینڈرائیڈ کوٹلن کوڈ',
  downloadZip: 'اینڈرائیڈ پروجیکٹ (.zip)',
  darkTheme: 'ڈارک موڈ',
  lightTheme: 'لائٹ موڈ',
  anonymousMode: 'گمنام موڈ',
  autoConnect: 'قابلِ اعتماد آٹو کنیکٹ',
  discoverableToggle: 'قریب نظر آئیں',
  exportChats: 'چیٹ ایکسپورٹ (.txt)',
  clearCache: 'کیش صاف کریں',
  clearAllData: 'تمام مقامی ڈیٹا حذف کریں',
  blockedDevices: 'بلاک ڈیوائسز',
  trustedContacts: 'قابلِ اعتماد رابطے',
  disappearingMessages: 'خودکار حذف ٹائمر',
  appLockPin: 'ایپ لاک پن',
  walkieTalkie: 'واکی ٹاکی (PTT)',
  holdToTalk: 'بولنے کے لیے دبائے رکھیں',
};

export const TRANSLATIONS: Record<AppLanguage, TranslationKeys> = {
  en: EN,
  pa: PA,
  hi: HI,
  ur: UR,
};

export function isRtlLanguage(lang: AppLanguage): boolean {
  return lang === 'ur';
}
