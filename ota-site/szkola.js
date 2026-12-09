// Panel szkoły: wydawanie loginów szkolnych całej klasie naraz.
// Logika taka sama jak w aplikacji (School.kt): wpis na liście szkoły → konto w osobnej sesji Firebase → profil → dopisanie do klasy.
import { initializeApp } from 'https://www.gstatic.com/firebasejs/13.4.0/firebase-app.js';
import { getAuth, onAuthStateChanged, signInWithEmailAndPassword, createUserWithEmailAndPassword, signOut } from 'https://www.gstatic.com/firebasejs/13.4.0/firebase-auth.js';
import {
  getFirestore, collection, doc, getDoc, setDoc, updateDoc, deleteDoc, onSnapshot, query, where,
  serverTimestamp, arrayUnion, writeBatch
} from 'https://www.gstatic.com/firebasejs/13.4.0/firebase-firestore.js';

const firebaseConfig = {
  apiKey: 'AIzaSyDJQvjeTCwkeGwHdH9dpKJusY6i3FoUo_k',
  authDomain: 'rozmowy-android.firebaseapp.com',
  projectId: 'rozmowy-android',
  storageBucket: 'rozmowy-android.firebasestorage.app',
  messagingSenderId: '649634152042',
  appId: '1:649634152042:web:9a20ecece0855d66f1d413'
};
const app = initializeApp(firebaseConfig);
const auth = getAuth(app);
const db = getFirestore(app);
// Druga, tymczasowa sesja – na niej zakładamy konta uczniów, żeby nauczyciel nie został wylogowany.
const schoolApp = initializeApp(firebaseConfig, 'rozmowy-school');
const auth2 = getAuth(schoolApp);
const db2 = getFirestore(schoolApp);

const SCHOOL_DOMAIN = 'szkola.rozmowy-android.web.app';
const TERMS_VERSION = '2026-12-06';
const $ = (id) => document.getElementById(id);
const schoolEmail = (login, sid) => `${login.trim().toLowerCase()}.${sid.trim().toLowerCase()}@${SCHOOL_DOMAIN}`;

let me = null, myName = '', school = null, classes = [], issued = [];
let stopSchools = null, stopClasses = null;

function suggestLogin(name) {
  const ascii = name.trim().toLowerCase().replace(/ł/g, 'l').normalize('NFD').replace(/\p{M}+/gu, '');
  return (ascii.replace(/[^a-z0-9]+/g, '.').replace(/^\.+|\.+$/g, '').slice(0, 24)) || 'uczen';
}
function generatePassword() {
  const chars = 'abcdefghjkmnpqrstuvwxyz23456789';
  const values = crypto.getRandomValues(new Uint32Array(8));
  return Array.from(values, (v) => chars[v % chars.length]).join('');
}

async function issue(name, role, chatIds) {
  const cleanName = name.trim().slice(0, 32);
  const base = suggestLogin(cleanName);
  let login = null;
  for (let n = 1; n <= 50 && !login; n++) {
    const candidate = n === 1 ? base : `${base}${n}`;
    if (!(await getDoc(doc(db, 'schools', school.id, 'roster', candidate))).exists()) login = candidate;
  }
  if (!login) throw new Error('brak wolnego loginu');
  const password = generatePassword();
  await setDoc(doc(db, 'schools', school.id, 'roster', login), { login, name: cleanName, role, createdBy: me.uid, createdAt: serverTimestamp() });
  let uid;
  try {
    uid = (await createUserWithEmailAndPassword(auth2, schoolEmail(login, school.id), password)).user.uid;
  } catch (error) {
    await deleteDoc(doc(db, 'schools', school.id, 'roster', login)).catch(() => {});
    throw error;
  }
  try {
    await setDoc(doc(db2, 'users', uid), {
      displayName: cleanName, phoneNumber: '', createdAt: serverTimestamp(), termsVersion: TERMS_VERSION, termsAcceptedAt: serverTimestamp(),
      schoolId: school.id, schoolRole: role, schoolLogin: login, mustChangePassword: true
    });
    await updateDoc(doc(db2, 'schools', school.id, 'roster', login), { uid });
  } finally {
    await signOut(auth2);
  }
  const batch = writeBatch(db);
  for (const id of chatIds) {
    const update = { members: arrayUnion(uid), [`memberNames.${uid}`]: cleanName };
    if (role === 'teacher') update.teachers = arrayUnion(uid);
    batch.update(doc(db, 'chats', id), update);
  }
  if (role === 'teacher') batch.update(doc(db, 'schools', school.id), { teacherUids: arrayUnion(uid) });
  await batch.commit();
  return { name: cleanName, role, login, password };
}

function renderResults() {
  $('results').hidden = issued.length === 0;
  $('results-code').textContent = school?.id ?? '';
  $('results-body').innerHTML = '';
  for (const r of issued) {
    const tr = document.createElement('tr');
    for (const [value, mono] of [[r.name, false], [r.role === 'teacher' ? 'nauczyciel' : 'uczeń', false], [r.login, true], [r.password, true]]) {
      const td = document.createElement('td');
      td.textContent = value;
      if (mono) td.className = 'mono';
      tr.append(td);
    }
    $('results-body').append(tr);
  }
}

function renderClasses() {
  const select = $('class-select');
  const previous = select.value;
  select.innerHTML = '';
  const none = document.createElement('option');
  none.value = ''; none.textContent = classes.length ? '— bez klasy —' : 'Najpierw utwórz klasę';
  select.append(none);
  for (const c of classes) {
    const option = document.createElement('option');
    option.value = c.id; option.textContent = `${c.title} (${c.students} uczniów)`;
    select.append(option);
  }
  if (classes.some((c) => c.id === previous)) select.value = previous;
  else if (classes.length) select.value = classes[0].id;
}

function showSchool() {
  $('no-school').hidden = !!school;
  $('school-card').hidden = !school;
  if (!school) return;
  const admin = school.adminUids.includes(me.uid);
  $('school-title').textContent = `${school.name} · kod szkoły: ${school.id}${admin ? ' · administrator' : ''}`;
  $('role-select').querySelector('option[value="teacher"]').disabled = !admin;
}

onAuthStateChanged(auth, async (user) => {
  stopSchools?.(); stopClasses?.();
  me = user; school = null; classes = []; issued = [];
  $('login-card').hidden = !!user;
  $('logout').hidden = !user;
  $('no-school').hidden = true;
  $('school-card').hidden = true;
  if (!user) return;
  myName = (await getDoc(doc(db, 'users', user.uid))).data()?.displayName ?? 'Nauczyciel';
  stopSchools = onSnapshot(query(collection(db, 'schools'), where('teacherUids', 'array-contains', user.uid)), (snap) => {
    const d = snap.docs[0];
    school = d ? { id: d.id, name: d.data().name, adminUids: d.data().adminUids ?? [], teacherUids: d.data().teacherUids ?? [] } : null;
    showSchool();
  }, () => { $('no-school').hidden = false; });
  stopClasses = onSnapshot(query(collection(db, 'chats'), where('members', 'array-contains', user.uid)), (snap) => {
    classes = snap.docs.filter((d) => d.data().type === 'class' && (d.data().teachers ?? []).includes(user.uid))
      .map((d) => ({ id: d.id, title: d.data().title, schoolId: d.data().schoolId, students: (d.data().members ?? []).filter((m) => !(d.data().teachers ?? []).includes(m)).length }))
      .sort((a, b) => a.title.localeCompare(b.title, 'pl'));
    renderClasses();
  });
});

$('login-form').addEventListener('submit', async (event) => {
  event.preventDefault();
  $('login-error').textContent = '';
  const id = $('login-email').value.trim();
  const code = $('login-code').value.trim();
  const email = id.includes('@') ? id : schoolEmail(id, code);
  if (!id.includes('@') && !code) { $('login-error').textContent = 'Do loginu szkolnego wpisz też kod szkoły.'; return; }
  try { await signInWithEmailAndPassword(auth, email, $('login-password').value); }
  catch { $('login-error').textContent = 'Nie udało się zalogować. Sprawdź dane.'; }
});
$('logout').addEventListener('click', () => signOut(auth));

$('create-school').addEventListener('click', async () => {
  const name = $('school-name').value.trim();
  const code = $('school-code').value.trim().toLowerCase();
  $('school-error').textContent = '';
  if (name.length < 2 || !/^[a-z0-9]{3,12}$/.test(code)) { $('school-error').textContent = 'Wpisz nazwę i kod szkoły (3–12 małych liter i cyfr).'; return; }
  try {
    if ((await getDoc(doc(db, 'schools', code))).exists()) { $('school-error').textContent = 'Ten kod jest zajęty.'; return; }
    await setDoc(doc(db, 'schools', code), { name, adminUids: [me.uid], teacherUids: [me.uid], createdBy: me.uid, createdAt: serverTimestamp() });
  } catch { $('school-error').textContent = 'Nie udało się założyć szkoły.'; }
});

$('create-class').addEventListener('click', async () => {
  const title = $('new-class').value.trim().slice(0, 40);
  if (!title || !school) return;
  const ref = doc(collection(db, 'chats'));
  const data = (type, t) => ({ type, title: t.slice(0, 40), members: [me.uid], memberNames: { [me.uid]: myName }, teachers: [me.uid], muted: [],
    schoolId: school.id, classId: ref.id, createdBy: me.uid, createdAt: serverTimestamp(), updatedAt: serverTimestamp() });
  const batch = writeBatch(db);
  batch.set(ref, data('class', title));
  batch.set(doc(db, 'chats', `${ref.id}_news`), data('news', `${title} · ogłoszenia`));
  try { await batch.commit(); $('new-class').value = ''; $('class-select').value = ref.id; }
  catch { $('issue-error').textContent = 'Nie udało się utworzyć klasy.'; }
});

$('issue').addEventListener('click', async () => {
  const names = $('names').value.split('\n').map((n) => n.replace(/\t/g, ' ').trim()).filter((n) => n.length >= 2);
  const role = $('role-select').value;
  const classId = $('class-select').value;
  $('issue-error').textContent = '';
  if (!names.length) { $('issue-error').textContent = 'Wpisz co najmniej jedno imię i nazwisko.'; return; }
  if (role === 'student' && !classId) { $('issue-error').textContent = 'Wybierz albo utwórz klasę dla uczniów.'; return; }
  const chatIds = classId ? [classId, `${classId}_news`] : [];
  $('issue').disabled = true;
  const failed = [];
  for (let i = 0; i < names.length; i++) {
    $('progress').textContent = `Tworzę ${i + 1} z ${names.length}: ${names[i]}…`;
    try { issued.push(await issue(names[i], role, chatIds)); renderResults(); }
    catch (error) { failed.push(names[i]); console.error(error); }
  }
  $('issue').disabled = false;
  $('progress').textContent = `Gotowe: ${names.length - failed.length} z ${names.length}.`;
  if (failed.length) $('issue-error').textContent = `Nie udało się: ${failed.join(', ')}. Spróbuj ponownie dla tych osób.`;
  else $('names').value = '';
});

$('download').addEventListener('click', () => {
  const rows = [['Imię i nazwisko', 'Rola', 'Kod szkoły', 'Login', 'Hasło startowe'],
    ...issued.map((r) => [r.name, r.role === 'teacher' ? 'nauczyciel' : 'uczeń', school.id, r.login, r.password])];
  const csv = '﻿' + rows.map((row) => row.map((v) => `"${String(v).replace(/"/g, '""')}"`).join(';')).join('\r\n');
  const link = document.createElement('a');
  link.href = URL.createObjectURL(new Blob([csv], { type: 'text/csv;charset=utf-8' }));
  link.download = `loginy-${school.id}.csv`;
  link.click();
});
$('print').addEventListener('click', () => window.print());
