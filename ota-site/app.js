import { initializeApp } from 'https://www.gstatic.com/firebasejs/13.4.0/firebase-app.js';
import { getAuth, onAuthStateChanged, createUserWithEmailAndPassword, signInWithEmailAndPassword, signInAnonymously, signOut, updatePassword } from 'https://www.gstatic.com/firebasejs/13.4.0/firebase-auth.js';
import {
  getFirestore, collection, collectionGroup, doc, getDoc, getDocs, setDoc, addDoc, updateDoc,
  onSnapshot, query, where, orderBy, limit, serverTimestamp, Timestamp, deleteField
} from 'https://www.gstatic.com/firebasejs/13.4.0/firebase-firestore.js';

const firebaseConfig = {
  apiKey: 'AIzaSyDJQvjeTCwkeGwHdH9dpKJusY6i3FoUo_k',
  authDomain: 'rozmowy-android.firebaseapp.com',
  projectId: 'rozmowy-android',
  storageBucket: 'rozmowy-android.firebasestorage.app',
  messagingSenderId: '649634152042',
  appId: '1:649634152042:web:9a20ecece0855d66f1d413'
};
const firebaseApp = initializeApp(firebaseConfig);
const auth = getAuth(firebaseApp);
const db = getFirestore(firebaseApp);
const $ = (id) => document.getElementById(id);
const TERMS_VERSION = '2026-12-06';

let currentUser = null;
let accountUid = null;
let pairingWaitStop = null;
let currentName = '';
let contacts = [];
let activeRoom = null;
let activeServer = null;
let replyMessage = null;
let stopMessages = null;
let stopContacts = null;
let stopGroups = null;
let stopServers = null;
let stopStories = null;
let stopChannels = null;
let groups = [];
let servers = [];
let toastTimer;

function toast(message) {
  const el = $('toast');
  el.textContent = message;
  el.classList.add('show');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => el.classList.remove('show'), 3000);
}

function initials(text) { return (text || 'R').trim().slice(0, 1).toLocaleUpperCase('pl-PL'); }
function normalizePhone(value) {
  const trimmed = value.trim();
  const digits = trimmed.replace(/\D/g, '');
  if (trimmed.startsWith('+')) return `+${digits}`;
  if (digits.length === 9) return `+48${digits}`;
  if (digits.startsWith('48') && digits.length === 11) return `+${digits}`;
  if (digits.startsWith('0048') && digits.length === 13) return `+${digits.slice(2)}`;
  return digits;
}

function showAuthError(message = '') { $('auth-error').textContent = message; }
let registering = false;
$('auth-switch').addEventListener('click', () => {
  registering = !registering;
  $('register-fields').hidden = !registering;
  $('terms-row').hidden = !registering;
  $('terms-note').hidden = registering;
  $('auth-title').textContent = registering ? 'Utwórz konto' : 'Witaj ponownie';
  $('auth-description').textContent = registering ? 'Załóż konto, aby rozmawiać z innymi.' : 'Zaloguj się, aby otworzyć swoje rozmowy.';
  $('auth-submit').textContent = registering ? 'Utwórz konto' : 'Zaloguj się';
  $('auth-switch').textContent = registering ? 'Masz już konto? Zaloguj się' : 'Nie masz konta? Zarejestruj się';
  $('password').autocomplete = registering ? 'new-password' : 'current-password';
  showAuthError();
});

// Login szkolny: kod szkoły + login → adres login.kod@szkola.rozmowy-android.web.app
let schoolMode = false;
$('school-login').addEventListener('click', () => {
  schoolMode = !schoolMode;
  if (schoolMode && registering) $('auth-switch').click();
  $('school-code-row').hidden = !schoolMode;
  $('school-code').required = schoolMode;
  $('email').type = schoolMode ? 'text' : 'email';
  $('email').placeholder = schoolMode ? 'np. jan.kowalski' : '';
  $('email-label').textContent = schoolMode ? 'Login szkolny' : 'Adres e-mail';
  $('auth-switch').hidden = schoolMode;
  $('auth-title').textContent = schoolMode ? 'Login szkolny' : 'Witaj ponownie';
  $('auth-description').textContent = schoolMode ? 'Kod szkoły, login i hasło dostajesz od nauczyciela.' : 'Zaloguj się, aby otworzyć swoje rozmowy.';
  $('school-login').textContent = schoolMode ? 'Mam zwykłe konto · Zaloguj się e-mailem' : '🎓 Zaloguj się loginem szkolnym';
  showAuthError();
});

async function requireOwnPassword(user) {
  const profile = await getDoc(doc(db, 'users', user.uid));
  if (profile.data()?.mustChangePassword !== true) return;
  for (;;) {
    const first = prompt('Pierwsze logowanie: ustaw własne hasło (min. 6 znaków).');
    if (first === null) { await signOut(auth); throw new Error('Aby korzystać z loginu szkolnego, ustaw własne hasło.'); }
    if (first.length < 6) { alert('Hasło musi mieć co najmniej 6 znaków.'); continue; }
    if (prompt('Powtórz nowe hasło.') !== first) { alert('Hasła się różnią.'); continue; }
    await updatePassword(user, first);
    await updateDoc(doc(db, 'users', user.uid), { mustChangePassword: false });
    alert('Hasło zapisane.');
    return;
  }
}

$('auth-form').addEventListener('submit', async (event) => {
  event.preventDefault();
  const email = $('email').value.trim();
  const password = $('password').value;
  const button = $('auth-submit');
  button.disabled = true;
  showAuthError();
  try {
    if (registering) {
      const name = $('display-name').value.trim();
      const phone = normalizePhone($('phone-number').value);
      if (name.length < 2 || phone.length < 8) throw new Error('Podaj nazwę oraz numer telefonu z kierunkowym kraju.');
      if (!$('terms').checked) throw new Error('Aby założyć konto, zaakceptuj regulamin i politykę prywatności.');
      const result = await createUserWithEmailAndPassword(auth, email, password);
      await setDoc(doc(db, 'users', result.user.uid), { displayName: name, phoneNumber: phone, createdAt: serverTimestamp(), termsVersion: TERMS_VERSION, termsAcceptedAt: serverTimestamp() });
    } else if (schoolMode) {
      const code = $('school-code').value.trim().toLowerCase();
      const login = email.toLowerCase();
      try {
        const result = await signInWithEmailAndPassword(auth, `${login}.${code}@szkola.rozmowy-android.web.app`, password);
        await requireOwnPassword(result.user);
      } catch (error) {
        if (error.message?.startsWith('Aby korzystać')) throw error;
        throw new Error('Nie udało się zalogować. Sprawdź kod szkoły, login i hasło.');
      }
    } else await signInWithEmailAndPassword(auth, email, password);
  } catch (error) {
    showAuthError(error.message === 'Firebase: Error (auth/invalid-credential).' ? 'E-mail lub hasło są nieprawidłowe.' : error.message || 'Nie udało się zalogować.');
  } finally { button.disabled = false; }
});
$('logout').addEventListener('click', async () => {
  if (currentUser?.isAnonymous) await updateDoc(doc(db, 'deviceSessions', currentUser.uid), { revoked: true, revokedAt: serverTimestamp() }).catch(() => {});
  await signOut(auth);
});

onAuthStateChanged(auth, async (user) => {
  stopAllListeners(); pairingWaitStop?.(); pairingWaitStop = null;
  currentUser = user; accountUid = user && !user.isAnonymous ? user.uid : null;
  if (user?.isAnonymous) {
    $('auth-view').hidden = false; $('app-view').hidden = true;
    $('auth-form').hidden = true; $('auth-switch').hidden = true; $('phone-login').hidden = false; $('phone-login').textContent = 'Wygeneruj nowy kod QR';
    $('auth-title').textContent = 'Połącz konto z telefonu';
    $('auth-description').textContent = 'Otwórz Rozmowy na telefonie i zatwierdź to urządzenie.';
    $('pair-status').textContent = 'Oczekuję na potwierdzenie w telefonie…';
    pairingWaitStop = onSnapshot(doc(db, 'deviceSessions', user.uid), async (snapshot) => {
      const session = snapshot.data();
      if (!session) return;
      if (session.revoked || (session.expiresAt?.toDate?.() && session.expiresAt.toDate() <= new Date())) {
        toast('To urządzenie zostało wylogowane.');
        signOut(auth);
        return;
      }
      accountUid = session.accountUid;
      if ($('pair-dialog').open) $('pair-dialog').close();
      const profile = await getDoc(doc(db, 'users', accountUid)).catch(() => null);
      currentName = profile?.get('displayName') || session.accountName || 'Użytkownik';
      $('account-name').textContent = currentName;
      $('auth-view').hidden = true; $('app-view').hidden = false;
      $('auth-form').hidden = false; $('auth-switch').hidden = false; $('phone-login').hidden = false; $('phone-login').textContent = 'Zaloguj się kodem QR z telefonu';
      pairingWaitStop?.(); pairingWaitStop = null;
      startListeners();
    }, () => { $('pair-status').textContent = 'Nie udało się połączyć. Sprawdź internet i spróbuj ponownie.'; });
    return;
  }
  $('auth-form').hidden = false; $('auth-switch').hidden = false; $('phone-login').hidden = false; $('phone-login').textContent = 'Zaloguj się kodem QR z telefonu';
  $('auth-view').hidden = Boolean(user); $('app-view').hidden = !user;
  if (!user) return;
  const profile = await getDoc(doc(db, 'users', user.uid)).catch(() => null);
  if (profile?.exists() && profile.get('termsVersion') !== TERMS_VERSION) {
    const ok = window.confirm('Aby dalej korzystać z Rozmów, zaakceptuj regulamin i politykę prywatności (rozmowy-android.web.app/regulamin.html).\n\nOK – akceptuję\nAnuluj – wyloguj');
    if (!ok) { await signOut(auth); return; }
    await setDoc(doc(db, 'users', user.uid), { termsVersion: TERMS_VERSION, termsAcceptedAt: serverTimestamp() }, { merge: true }).catch(() => {});
  }
  currentName = profile?.get('displayName') || user.displayName || user.email || 'Użytkownik';
  $('account-name').textContent = currentName;
  startListeners();
});

$('pair-close').addEventListener('click', () => $('pair-dialog').close());
$('phone-login').addEventListener('click', async () => {
  const dialog = $('pair-dialog');
  const status = $('pair-status');
  const canvas = $('pair-qr');
  status.textContent = 'Przygotowuję bezpieczny kod…';
  canvas.getContext('2d').clearRect(0, 0, canvas.width, canvas.height);
  dialog.showModal();
  try {
    const user = auth.currentUser?.isAnonymous ? auth.currentUser : (await signInAnonymously(auth)).user;
    const pairId = crypto.randomUUID();
    const deviceName = `${navigator.userAgentData?.platform || navigator.platform || 'Komputer'} · ${navigator.userAgent.includes('Mac') ? 'Mac' : navigator.userAgent.includes('Windows') ? 'Windows' : 'przeglądarka'}`.slice(0, 60);
    const expiresAt = Timestamp.fromDate(new Date(Date.now() + 3 * 60 * 1000));
    await setDoc(doc(db, 'pairRequests', pairId), { desktopUid: user.uid, deviceName, status: 'pending', createdAt: serverTimestamp(), expiresAt });
    const payload = JSON.stringify({ type: 'rozmowy-pair', pairId, desktopUid: user.uid });
    const qrCode = window.qrcode(0, 'M');
    qrCode.addData(payload);
    qrCode.make();
    const modules = qrCode.getModuleCount();
    const quietZone = 4;
    const cell = canvas.width / (modules + quietZone * 2);
    const offset = (canvas.width - cell * modules) / 2;
    const context = canvas.getContext('2d');
    context.fillStyle = '#ffffff';
    context.fillRect(0, 0, canvas.width, canvas.height);
    context.fillStyle = '#10130f';
    for (let row = 0; row < modules; row += 1) {
      for (let column = 0; column < modules; column += 1) {
        if (qrCode.isDark(row, column)) {
          context.fillRect(offset + column * cell, offset + row * cell, Math.ceil(cell), Math.ceil(cell));
        }
      }
    }
    status.textContent = `Kod wygasa za 3 minuty. Potwierdź logowanie na telefonie. (${deviceName})`;
    const requestRef = doc(db, 'pairRequests', pairId);
    const stopRequest = onSnapshot(requestRef, (snapshot) => {
      const request = snapshot.data();
      if (request?.status === 'approved') status.textContent = 'Zatwierdzono. Otwieram Twoje rozmowy…';
      if (request?.status === 'expired' || expiresAt.toDate() <= new Date()) { status.textContent = 'Kod wygasł. Zamknij okno i wygeneruj nowy.'; stopRequest(); }
    });
    dialog.addEventListener('close', () => stopRequest(), { once: true });
  } catch (error) {
    status.textContent = error.message || 'Nie udało się utworzyć kodu. Spróbuj ponownie.';
  }
});

function stopAllListeners() {
  [stopMessages, stopContacts, stopGroups, stopServers, stopStories, stopChannels].forEach((stop) => stop?.());
  stopMessages = stopContacts = stopGroups = stopServers = stopStories = stopChannels = null;
  contacts = []; groups = []; servers = []; activeRoom = null; activeServer = null; replyMessage = null;
  $('conversation').hidden = true;
  $('welcome-pane').hidden = false;
  for (const id of ['people-list', 'group-list', 'server-list', 'story-list']) $(id).replaceChildren();
}

function makeListItem(title, subtitle, kind, onClick) {
  const button = document.createElement('button');
  button.className = 'list-item';
  button.type = 'button';
  const avatar = document.createElement('span');
  avatar.className = `avatar ${kind === 'group' || kind === 'server' ? 'group' : kind === 'channel' ? 'channel' : ''}`;
  avatar.textContent = kind === 'channel' ? '#' : kind === 'group' || kind === 'server' ? '👥' : initials(title);
  const label = document.createElement('span');
  label.textContent = title;
  button.append(avatar, label);
  button.title = subtitle || title;
  button.addEventListener('click', onClick);
  return button;
}

function startListeners() {
  stopContacts = onSnapshot(collection(db, 'users', accountUid, 'contacts'), async (snapshot) => {
    const profiles = await Promise.all(snapshot.docs.map(async (contact) => {
      const profile = await getDoc(doc(db, 'users', contact.id));
      return profile.exists() ? { uid: contact.id, name: profile.get('displayName') || 'Użytkownik' } : null;
    }));
    contacts = profiles.filter(Boolean).sort((a, b) => a.name.localeCompare(b.name, 'pl'));
    renderContacts();
  }, (error) => toast(`Nie można pobrać kontaktów: ${error.message}`));

  stopGroups = onSnapshot(query(collection(db, 'chats'), where('members', 'array-contains', accountUid)), (snapshot) => {
    groups = snapshot.docs.filter((item) => item.get('type') === 'group').map((item) => {
      const data = item.data();
      const names = data.memberNames || {};
      const members = (data.members || []).map((uid) => ({ uid, name: names[uid] || 'Użytkownik' }));
      return { id: item.id, title: data.title || 'Grupa', members };
    });
    renderGroups();
  }, (error) => toast(`Nie można pobrać grup: ${error.message}`));

  stopServers = onSnapshot(query(collection(db, 'servers'), where('members', 'array-contains', accountUid)), (snapshot) => {
    servers = snapshot.docs.map((item) => {
      const data = item.data();
      const names = data.memberNames || {};
      return { id: item.id, title: data.name || 'Przestrzeń', ownerUid: data.ownerUid, members: (data.members || []).map((uid) => ({ uid, name: names[uid] || 'Użytkownik' })) };
    });
    renderServers();
  }, (error) => toast(`Nie można pobrać przestrzeni: ${error.message}`));

  stopStories = onSnapshot(query(collection(db, 'stories'), where('expiresAt', '>', Timestamp.fromMillis(Date.now() + 5 * 60 * 1000))), (snapshot) => {
    const stories = snapshot.docs.map((item) => ({ id: item.id, ...item.data() }));
    renderStories(stories);
  }, (error) => console.warn('Nie udało się pobrać relacji', error));
}

function renderContacts() {
  const list = $('people-list'); list.replaceChildren();
  contacts.forEach((person) => list.append(makeListItem(person.name, 'Prywatna rozmowa', 'person', () => openDirect(person))));
  if (!contacts.length) list.innerHTML = '<p class="muted small">Dodaj osobę przez numer telefonu.</p>';
}
function renderGroups() {
  const list = $('group-list'); list.replaceChildren();
  groups.forEach((group) => list.append(makeListItem(group.title, `${group.members.length} uczestników`, 'group', () => openRoom({ kind: 'chat', id: group.id, title: group.title, members: group.members, isGroup: true }))));
  if (!groups.length) list.innerHTML = '<p class="muted small">Nie masz jeszcze grup.</p>';
}
function renderServers() {
  const list = $('server-list'); list.replaceChildren();
  servers.forEach((server) => list.append(makeListItem(server.title, 'Przestrzeń z kanałami', 'server', () => showServerChannels(server))));
  if (!servers.length) list.innerHTML = '<p class="muted small">Utwórz przestrzeń tekstową.</p>';
  if (activeServer) showServerChannels(servers.find((item) => item.id === activeServer.id) || activeServer, false);
}
function renderStories(stories) {
  const list = $('story-list'); list.replaceChildren();
  stories.slice(0, 10).forEach((story) => {
    const card = document.createElement('article'); card.className = 'story-card';
    const owner = document.createElement('strong'); owner.textContent = story.ownerName || 'Użytkownik';
    const text = document.createElement('p'); text.textContent = story.text || '';
    card.append(owner, text); list.append(card);
  });
  if (!stories.length) list.innerHTML = '<p class="muted small">Relacje tekstowe znikają po 24 godzinach.</p>';
}

function openDirect(person) {
  const members = [accountUid, person.uid].sort();
  const id = members.join('_');
  setDoc(doc(db, 'chats', id), { members, updatedAt: serverTimestamp() }, { merge: true })
    .then(() => openRoom({ kind: 'chat', id, title: person.name, members: [{ uid: accountUid, name: currentName }, person], isGroup: false }))
    .catch((error) => toast(`Nie udało się otworzyć czatu: ${error.message}`));
}

function openRoom(room) {
  activeRoom = room;
  replyMessage = null;
  $('welcome-pane').hidden = true;
  $('conversation').hidden = false;
  $('room-title').textContent = room.title;
  $('room-subtitle').textContent = room.kind === 'channel' ? `${room.serverTitle} · kanał tekstowy` : room.isGroup ? `Grupa · ${room.members.length} uczestników` : 'Prywatna rozmowa';
  $('room-avatar').textContent = room.kind === 'channel' ? '#' : room.isGroup ? '👥' : initials(room.title);
  $('room-avatar').className = `avatar ${room.isGroup || room.kind === 'channel' ? 'group' : ''}`;
  stopMessages?.();
  const messagesRef = room.kind === 'channel'
    ? collection(db, 'servers', room.serverId, 'channels', room.channelId, 'messages')
    : collection(db, 'chats', room.id, 'messages');
  stopMessages = onSnapshot(query(messagesRef, orderBy('createdAt', 'asc'), limit(100)), (snapshot) => {
    const previousNearBottom = $('thread').scrollHeight - $('thread').scrollTop - $('thread').clientHeight < 120;
    $('thread').replaceChildren();
    snapshot.docs.forEach((messageDoc) => renderMessage(messageDoc, room, messagesRef));
    if (previousNearBottom || snapshot.size < 2) $('thread').scrollTop = $('thread').scrollHeight;
  }, (error) => toast(`Nie można pobrać wiadomości: ${error.message}`));
}

function renderMessage(messageDoc, room, messagesRef) {
  const message = messageDoc.data();
  const mine = message.senderId === accountUid;
  const sender = room.members.find((member) => member.uid === message.senderId)?.name || 'Użytkownik';
  const article = document.createElement('article'); article.className = `message${mine ? ' mine' : ''}`;
  const meta = document.createElement('div'); meta.className = 'message-meta';
  const name = document.createElement('strong'); name.textContent = mine ? 'Ty' : sender;
  const time = document.createElement('span'); time.textContent = message.createdAt?.toDate?.().toLocaleTimeString('pl-PL', { hour: '2-digit', minute: '2-digit' }) || 'teraz';
  meta.append(name, time);
  const bubble = document.createElement('div'); bubble.className = 'bubble';
  if (message.replyToText) {
    const quote = document.createElement('div'); quote.className = 'quote'; quote.textContent = `${message.replyToSender || 'Odpowiedź'}: ${message.replyToText}`; bubble.append(quote);
  }
  const content = document.createElement('span'); content.textContent = message.text || ''; bubble.append(content);
  const tools = document.createElement('div'); tools.className = 'message-tools';
  const replyButton = document.createElement('button'); replyButton.type = 'button'; replyButton.textContent = 'Odpowiedz';
  replyButton.addEventListener('click', () => {
    replyMessage = { text: message.text, sender };
    $('reply-preview').hidden = false;
    $('reply-preview').textContent = `Odpowiedź dla ${sender}: ${message.text.slice(0, 110)}`;
    const cancel = document.createElement('button'); cancel.type = 'button'; cancel.textContent = 'Anuluj';
    cancel.addEventListener('click', () => { replyMessage = null; $('reply-preview').hidden = true; });
    $('reply-preview').append(cancel);
    $('message-input').focus();
  });
  tools.append(replyButton);
  const reactions = message.reactions || {};
  for (const emoji of ['👍', '❤️', '😂', '😮']) {
    const count = Object.values(reactions).filter((value) => value === emoji).length;
    const button = document.createElement('button'); button.type = 'button'; button.className = `reaction${reactions[accountUid] === emoji ? ' selected' : ''}`;
    button.textContent = count ? `${emoji} ${count}` : emoji;
    button.addEventListener('click', () => {
      const field = `reactions.${accountUid}`;
      const value = reactions[accountUid] === emoji ? deleteField() : emoji;
      updateDoc(doc(messagesRef, messageDoc.id), { [field]: value }).catch((error) => toast(`Nie udało się dodać reakcji: ${error.message}`));
    });
    tools.append(button);
  }
  article.append(meta, bubble, tools); $('thread').append(article);
}

$('composer').addEventListener('submit', async (event) => {
  event.preventDefault();
  const text = $('message-input').value.trim();
  if (!text || !activeRoom) return;
  const button = $('send-message'); button.disabled = true;
  const messagesRef = activeRoom.kind === 'channel'
    ? collection(db, 'servers', activeRoom.serverId, 'channels', activeRoom.channelId, 'messages')
    : collection(db, 'chats', activeRoom.id, 'messages');
  const payload = { senderId: accountUid, text, createdAt: serverTimestamp() };
  if (replyMessage) { payload.replyToText = replyMessage.text.slice(0, 200); payload.replyToSender = replyMessage.sender.slice(0, 32); }
  try {
    await addDoc(messagesRef, payload);
    if (activeRoom.kind !== 'channel') await setDoc(doc(db, 'chats', activeRoom.id), { updatedAt: serverTimestamp() }, { merge: true });
    $('message-input').value = '';
    $('message-input').style.height = 'auto';
    replyMessage = null; $('reply-preview').hidden = true;
  } catch (error) { toast(`Nie wysłano wiadomości: ${error.message}`); }
  finally { button.disabled = false; $('message-input').focus(); }
});
$('message-input').addEventListener('input', () => {
  const input = $('message-input'); input.style.height = 'auto'; input.style.height = `${Math.min(input.scrollHeight, 140)}px`;
});
$('message-input').addEventListener('keydown', (event) => {
  if (event.key === 'Enter' && !event.shiftKey) { event.preventDefault(); $('composer').requestSubmit(); }
});

async function addContact() {
  const raw = prompt('Wpisz numer telefonu osoby, np. +48500123456');
  if (!raw) return;
  const phoneNumber = normalizePhone(raw);
  if (phoneNumber.length < 8) return toast('Podaj prawidłowy numer telefonu.');
  try {
    const found = await getDocs(query(collection(db, 'users'), where('phoneNumber', '==', phoneNumber), limit(1)));
    const target = found.docs[0];
    if (!target) return toast('Nie znaleziono konta z tym numerem.');
    if (target.id === accountUid) return toast('To Twój własny numer.');
    await setDoc(doc(db, 'users', accountUid, 'contacts', target.id), { createdAt: serverTimestamp() });
    openDirect({ uid: target.id, name: target.get('displayName') || 'Użytkownik' });
  } catch (error) { toast(`Nie udało się dodać kontaktu: ${error.message}`); }
}
$('add-contact').addEventListener('click', addContact);

function memberPickerContent(titleLabel = 'Nazwa') {
  const title = document.createElement('label'); title.textContent = titleLabel;
  const input = document.createElement('input'); input.maxLength = 50; input.required = true; title.append(input);
  const picker = document.createElement('div'); picker.className = 'member-picker';
  contacts.forEach((person) => {
    const label = document.createElement('label'); label.className = 'member-choice';
    const checkbox = document.createElement('input'); checkbox.type = 'checkbox'; checkbox.value = person.uid;
    const name = document.createElement('span'); name.textContent = person.name;
    label.append(checkbox, name); picker.append(label);
  });
  return { input, picker, content: [title, picker] };
}

function openChoice(title, fields, submitLabel, onSubmit) {
  const dialog = $('choice-dialog'); $('choice-title').textContent = title;
  $('choice-content').replaceChildren(...fields.content);
  $('choice-error').textContent = '';
  const submit = $('choice-submit'); submit.textContent = submitLabel; submit.disabled = false;
  dialog.showModal();
  $('choice-form').onsubmit = async (event) => {
    if (event.submitter?.value !== 'submit') return;
    event.preventDefault();
    const selected = [...$('choice-content').querySelectorAll('input[type=checkbox]:checked')].map((checkbox) => checkbox.value);
    if (!fields.input.value.trim() || !selected.length) { $('choice-error').textContent = 'Wpisz nazwę i wybierz co najmniej jedną osobę.'; return; }
    submit.disabled = true;
    try { await onSubmit(fields.input.value.trim(), selected); dialog.close(); }
    catch (error) { $('choice-error').textContent = error.message || 'Nie udało się wykonać tej czynności.'; submit.disabled = false; }
  };
}

$('new-group').addEventListener('click', () => {
  const fields = memberPickerContent('Nazwa grupy'); fields.input.maxLength = 40;
  openChoice('Utwórz grupę', fields, 'Utwórz', async (title, selected) => {
    const members = [{ uid: accountUid, name: currentName }, ...contacts.filter((item) => selected.includes(item.uid))];
    const ref = await addDoc(collection(db, 'chats'), {
      type: 'group', title, members: members.map((item) => item.uid), memberNames: Object.fromEntries(members.map((item) => [item.uid, item.name])),
      createdBy: accountUid, createdAt: serverTimestamp(), updatedAt: serverTimestamp()
    });
    openRoom({ kind: 'chat', id: ref.id, title, members, isGroup: true });
  });
});

$('new-server').addEventListener('click', () => {
  const fields = memberPickerContent('Nazwa przestrzeni');
  openChoice('Utwórz przestrzeń', fields, 'Utwórz', async (title, selected) => {
    const members = [{ uid: accountUid, name: currentName }, ...contacts.filter((item) => selected.includes(item.uid))];
    const ref = await addDoc(collection(db, 'servers'), {
      name: title, ownerUid: accountUid, members: members.map((item) => item.uid),
      memberNames: Object.fromEntries(members.map((item) => [item.uid, item.name])), createdAt: serverTimestamp()
    });
    await setDoc(doc(db, 'servers', ref.id, 'channels', 'general'), { name: 'ogólny', createdBy: accountUid, createdAt: serverTimestamp() });
    showServerChannels({ id: ref.id, title, ownerUid: accountUid, members });
  });
});

function showServerChannels(server, reload = true) {
  activeServer = server;
  const list = $('server-list'); list.replaceChildren();
  const back = document.createElement('button'); back.className = 'list-item'; back.type = 'button'; back.textContent = `← ${server.title}`;
  back.addEventListener('click', () => { activeServer = null; renderServers(); }); list.append(back);
  const heading = document.createElement('p'); heading.className = 'muted small'; heading.textContent = 'KANAŁY TEKSTOWE'; list.append(heading);
  stopChannels?.();
  stopChannels = onSnapshot(collection(db, 'servers', server.id, 'channels'), (snapshot) => {
    const existing = list.querySelectorAll('[data-channel]'); existing.forEach((item) => item.remove());
    snapshot.docs.forEach((item) => {
      const channel = { id: item.id, name: item.get('name') || 'ogólny' };
      const button = makeListItem(`# ${channel.name}`, 'Kanał tekstowy', 'channel', () => openRoom({ kind: 'channel', id: channel.id, channelId: channel.id, serverId: server.id, title: `# ${channel.name}`, serverTitle: server.title, members: server.members, isGroup: true }));
      button.dataset.channel = 'true'; list.append(button);
    });
  }, (error) => toast(`Nie można pobrać kanałów: ${error.message}`));
  if (server.ownerUid === accountUid) {
    const add = document.createElement('button'); add.className = 'list-item'; add.type = 'button'; add.textContent = '＋ Dodaj kanał';
    add.addEventListener('click', async () => {
      const name = prompt('Nazwa kanału tekstowego');
      if (!name?.trim()) return;
      try { await addDoc(collection(db, 'servers', server.id, 'channels'), { name: name.trim().slice(0, 32).toLowerCase().replace(/\s+/g, '-'), createdBy: accountUid, createdAt: serverTimestamp() }); }
      catch (error) { toast(`Nie udało się utworzyć kanału: ${error.message}`); }
    }); list.append(add);
  }
}

$('new-story').addEventListener('click', async () => {
  const text = prompt('Napisz krótką relację tekstową (widoczna przez 24 godziny).');
  if (!text?.trim()) return;
  try {
    await addDoc(collection(db, 'stories'), {
      ownerUid: accountUid, ownerName: currentName, text: text.trim().slice(0, 500), createdAt: serverTimestamp(),
      expiresAt: Timestamp.fromDate(new Date(Date.now() + 24 * 60 * 60 * 1000))
    });
    toast('Opublikowano relację.');
  } catch (error) { toast(`Nie udało się opublikować relacji: ${error.message}`); }
});

if ('serviceWorker' in navigator) window.addEventListener('load', () => navigator.serviceWorker.register('/sw.js'));
