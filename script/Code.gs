// Mazda 2 app -> Google Drive.
// The app asks this script to open an upload to Drive › Mazda 2 app › Dashcam clips, then sends the video straight to Google.
// It also keeps the app's backup in Drive › Mazda 2 app › Backups and shows it on a page only you can open.
// Runs in your own Google account.
//
// The app's address works without signing in, so it may only put things in, never hand anything out.
// Anything that reads your data must check isOwner_() first. Names ending in _ can't be called from a web page.

// Everything lives in one folder in Drive.
const HOME = 'Mazda 2 app';
const FOLDER_PATH = ['Dashcam clips'];
const BACKUP_PATH = ['Backups'];
const LABELS_PATH = ['Clip labels'];
const TRIPS_PATH = ['Trip footage'];
const KEPT_PATH = ['Trip footage', 'Kept'];
const TEST_PATH = ['Trip footage', 'Size test'];
const LABELS_NAME = 'labels.json';
const TRAINING_NAME = 'labels with sound.json.gz';
const BACKUP_NAME = 'Mazda 2 backup.json.gz';

function isOwner_() {
  const me = Session.getEffectiveUser().getEmail();
  return !!me && Session.getActiveUser().getEmail() === me;
}

// The browser tab's icon has to come from a public address. This one is the app's icon and nothing else.
const ICON = 'https://raw.githubusercontent.com/Marv-Mic/dashcam/main/script/icon.png';
function doGet(e) {
  const out = page_(e);
  try { out.setFaviconUrl(ICON); } catch (x) { console.log('Icon: ' + x); } // the page matters more
  return out;
}
function page_(e) {
  if (isOwner_() && !(e && e.parameter && e.parameter.connect)) {
    const page = e && e.parameter && e.parameter.page, review = page === 'review';
    const fresh = page === 'new' || PropertiesService.getScriptProperties().getProperty('NEW_LAYOUT') === 'yes';
    if (page === 'sizes') return HtmlService.createHtmlOutputFromFile('Sizes').setTitle('Trip footage sizes')
      .addMetaTag('viewport', 'width=device-width,initial-scale=1');
    if (page === 'preview') return HtmlService.createHtmlOutput(HtmlService.createHtmlOutputFromFile('New').getContent().replace('<body>', '<body data-preview>')).setTitle('Mazda 2 preview')
      .addMetaTag('viewport', 'width=device-width,initial-scale=1');
    return HtmlService.createHtmlOutputFromFile(review ? 'Review' : fresh ? 'New' : 'View').setTitle(review ? 'Clip review' : 'Mazda 2')
      .addMetaTag('viewport', 'width=device-width,initial-scale=1');
  }
  return connectPage_();
}

// Called by the page: the newest backup as text, or '' when there is none.
function loadBackup() {
  if (!isOwner_()) throw new Error('Only the owner can open this.');
  const f = backupFile_();
  return f ? Utilities.ungzip(f.getBlob().setContentType('application/x-gzip')).getDataAsString('UTF-8') : '';
}

// Google's map for the trips page. The key stays in the script's properties. Map views are counted and stop at
// 5,000 a month, half of Google's free 10,000, so the page can never cost anything.
const MAP_VIEWS = 5000;
function mapSetup() {
  if (!isOwner_()) throw new Error('Only the owner can open this.');
  const p = PropertiesService.getScriptProperties(), key = p.getProperty('MAPS_KEY') || '', kept = p.getProperty('NEW_LAYOUT') === 'yes';
  if (!key) return { key: '', full: false, kept: kept };
  const month = Utilities.formatDate(new Date(), 'America/Los_Angeles', 'yyyy-MM'); // Google counts months in Pacific time
  const seen = (p.getProperty('MAP_VIEWS') || '').split(' '), n = seen[0] === month ? Number(seen[1]) : 0;
  if (n >= MAP_VIEWS) return { key: '', full: true, kept: kept };
  p.setProperty('MAP_VIEWS', month + ' ' + (n + 1));
  return { key: key, full: false, kept: kept };
}

function saveMapKey(key) {
  if (!isOwner_()) throw new Error('Only the owner can do this.');
  if (!/^[\w.-]{30,80}$/.test(String(key))) throw new Error('That does not look like a Google Maps key.');
  PropertiesService.getScriptProperties().setProperty('MAPS_KEY', String(key));
}

function keepNewLayout() {
  if (!isOwner_()) throw new Error('Only the owner can do this.');
  PropertiesService.getScriptProperties().setProperty('NEW_LAYOUT', 'yes');
}

// The review page: the clips in Drive, the labels so far, and the address of the trips page.
function reviewData() {
  if (!isOwner_()) throw new Error('Only the owner can open this.');
  const files = [];
  let page = '';
  do {
    const q = encodeURIComponent("'" + folderId_(FOLDER_PATH) + "' in parents and trashed = false");
    const res = UrlFetchApp.fetch('https://www.googleapis.com/drive/v3/files?pageSize=1000&fields=nextPageToken,files(id,name,size)&q=' + q + (page ? '&pageToken=' + encodeURIComponent(page) : ''), {
      headers: { Authorization: 'Bearer ' + ScriptApp.getOAuthToken() }
    });
    const o = JSON.parse(res.getContentText());
    files.push.apply(files, o.files);
    page = o.nextPageToken || '';
  } while (page);
  const f = named_(LABELS_NAME);
  return JSON.stringify({ files: files, labels: f ? JSON.parse(f.getBlob().getDataAsString()) : {}, url: ScriptApp.getService().getUrl() });
}

/** The footage of trips, or the parked clips that stand in for it on the preview page. */
function tripFootage(preview) {
  if (!isOwner_()) throw new Error('Only the owner can open this.');
  if (preview) return JSON.stringify({ files: files_(folderId_(FOLDER_PATH)).filter(f => /F\.mp4$/i.test(f.name)) });
  cleanTrips_();
  return JSON.stringify({ limit: tripLimit_() / 1e9, keeps: keeps_(), seen: Number(PropertiesService.getScriptProperties().getProperty('KEEPS_SEEN') || 0), test: files_(folderId_(TEST_PATH)), files: files_(folderId_(TRIPS_PATH)).concat(files_(folderId_(KEPT_PATH)).map(f => Object.assign(f, { kept: true }))) });
}

// ---- "Keep": the camera's originals of a moment, saved to the phone
// The phone asks for this list with a key it made itself. The first key to arrive is remembered (only its fingerprint);
// any other key is refused. All it can ever get is the names of clips waiting to be saved.
function keeps_() { return JSON.parse(PropertiesService.getScriptProperties().getProperty('KEEPS') || '{}'); }
function changeKeeps_(change) {
  const lock = LockService.getScriptLock();
  lock.waitLock(20000);
  try {
    const k = keeps_(), old = Date.now() - 45 * 86400000;
    change(k);
    // One property holds 9 KB: the oldest finished ones go, waiting ones stay.
    const done = Object.keys(k).filter(n => k[n].s !== 'want').sort((a, b) => k[a].t - k[b].t);
    done.forEach((n, i) => { if (k[n].t < old || done.length - i > 40) delete k[n]; });
    PropertiesService.getScriptProperties().setProperty('KEEPS', JSON.stringify(k));
    return k;
  } finally { lock.releaseLock(); }
}
function keepState() {
  if (!isOwner_()) throw new Error('Only the owner can open this.');
  return { keeps: keeps_(), seen: Number(PropertiesService.getScriptProperties().getProperty('KEEPS_SEEN') || 0) };
}
function keepOriginals(names) {
  if (!isOwner_()) throw new Error('Only the owner can do this.');
  names = names.map(String).filter(n => TRIP_NAME.test(n));
  return changeKeeps_(k => {
    if (Object.keys(k).filter(n => k[n].s === 'want').length + names.length > 40) throw new Error('40 clips are already waiting for your phone.');
    names.forEach(n => { if (!k[n] || k[n].s === 'gone') k[n] = { s: 'want', t: Date.now() }; });
  });
}
/** For a new phone: run this once from the editor, and the next phone that asks is the one. */
function newPhone() {
  if (!isOwner_()) throw new Error('Only the owner can do this.');
  PropertiesService.getScriptProperties().deleteProperty('KEEPS_KEY');
}
function phoneKeeps_(req) {
  if (!/^[0-9a-f]{64}$/.test(String(req.key))) return json_({ error: 'key' });
  const p = PropertiesService.getScriptProperties();
  const print = Utilities.base64Encode(Utilities.computeDigest(Utilities.DigestAlgorithm.SHA_256, req.key));
  if (!p.getProperty('KEEPS_KEY')) p.setProperty('KEEPS_KEY', print);
  if (p.getProperty('KEEPS_KEY') !== print) return json_({ error: 'another phone is connected' });
  // Clips kept in the app join the same list, and their small copies move to Kept like those kept here.
  const done = req.done || {}, add = (Array.isArray(req.add) ? req.add : []).map(String).filter(n => TRIP_NAME.test(n)).slice(0, 40);
  if (add.length) keepFiles_(files_(folderId_(TRIPS_PATH)).filter(f => add.indexOf(f.name) >= 0).map(f => f.id));
  const k = add.length || Object.keys(done).length ? changeKeeps_(k => { add.forEach(n => { if (!k[n]) k[n] = { s: 'want', t: Date.now() }; }); Object.keys(done).forEach(n => { if (k[n] && (done[n] === 'saved' || done[n] === 'gone')) { k[n].s = done[n]; k[n].t = Date.now(); } }); }) : keeps_();
  p.setProperty('KEEPS_SEEN', String(Date.now()));
  return json_({ ok: true, keep: Object.keys(k).filter(n => k[n].s === 'want') });
}

/** Moves footage to the Kept folder, which is never cleaned up. */
function keepFootage(ids) {
  if (!isOwner_()) throw new Error('Only the owner can do this.');
  keepFiles_(ids);
}
function keepFiles_(ids) {
  const from = folderId_(TRIPS_PATH), kept = DriveApp.getFolderById(folderId_(KEPT_PATH));
  ids.forEach(id => { const f = DriveApp.getFileById(String(id)), up = f.getParents(); if (up.hasNext() && up.next().getId() === from) f.moveTo(kept); });
}

/**
 * Removes trip footage two weeks after its upload, and the oldest trips when all footage passes the limit.
 * For good: the bin would still count against the storage. Only files the app named itself, only directly in
 * Trip footage. Kept trips are in another folder and never touched, but they do count towards the limit.
 * `coming` is the clip about to be uploaded: its own trip and newer ones stay. Returns false if kept trips leave no room.
 */
const TRIP_DAYS = 14;
const TEST_NAME = /^test_[abc]_\d{10}_[\w-]{8,40}\.mp4$/i;
const TRIP_NAME = /^trip_(\d{10})_[\w-]{8,40}\.mp4$/i;
function tripLimit_() {
  return Number(PropertiesService.getScriptProperties().getProperty('TRIP_LIMIT_GB') || 7.5) * 1e9;
}
function cleanTrips_(coming) {
  const old = Date.now() - TRIP_DAYS * 86400000, sum = l => l.reduce((a, f) => a + f.size, 0), limit = tripLimit_();
  const remove = f => UrlFetchApp.fetch('https://www.googleapis.com/drive/v3/files/' + f.id, { method: 'delete', headers: { Authorization: 'Bearer ' + ScriptApp.getOAuthToken() }, muteHttpExceptions: true });
  const kept = sum(files_(folderId_(KEPT_PATH))), more = coming ? coming.size : 0;
  const files = [];
  files_(folderId_(TRIPS_PATH)).filter(f => TRIP_NAME.test(f.name)).forEach(f => Date.parse(f.created) < old ? remove(f) : files.push(f));
  if (coming && kept + more > limit) return false;
  // Clips less than 10 minutes apart are one trip.
  const at = f => Number(f.name.match(TRIP_NAME)[1]), trips = [];
  files.sort((a, b) => at(a) - at(b)).forEach(f => { const t = trips[trips.length - 1]; if (t && at(f) - t.end < 600) { t.files.push(f); t.end = at(f); } else trips.push({ files: [f], end: at(f) }); });
  let used = kept + more + sum(files);
  while (used > limit && trips.length > (coming ? 0 : 1) && !(coming && coming.start - trips[0].end < 600)) {
    const t = trips.shift();
    t.files.forEach(remove);
    used -= sum(t.files);
  }
  return true;
}

/** Marvin's pick after comparing. The phone hears it with its next upload or backup, and the test copies go. */
function chooseSize(level) {
  if (!isOwner_()) throw new Error('Only the owner can do this.');
  if (!/^[abc]$/.test(level)) throw new Error('Pick one of the three sizes.');
  PropertiesService.getScriptProperties().setProperty('TRIP_SIZE', level);
  files_(folderId_(TEST_PATH)).filter(f => TEST_NAME.test(f.name)).forEach(f =>
    UrlFetchApp.fetch('https://www.googleapis.com/drive/v3/files/' + f.id, { method: 'delete', headers: { Authorization: 'Bearer ' + ScriptApp.getOAuthToken() }, muteHttpExceptions: true }));
}
function tripSize_() {
  return PropertiesService.getScriptProperties().getProperty('TRIP_SIZE') || '';
}

/** How much Drive space trip footage may use, in GB. */
function saveTripLimit(gb) {
  if (!isOwner_()) throw new Error('Only the owner can do this.');
  if (!(Number(gb) >= 1 && Number(gb) <= 100)) throw new Error('Pick between 1 and 100 GB.');
  PropertiesService.getScriptProperties().setProperty('TRIP_LIMIT_GB', String(Number(gb)));
}

function files_(folder) {
  const files = [];
  let page = '';
  do {
    const q = encodeURIComponent("'" + folder + "' in parents and trashed = false and mimeType != 'application/vnd.google-apps.folder'");
    const res = UrlFetchApp.fetch('https://www.googleapis.com/drive/v3/files?pageSize=1000&fields=nextPageToken,files(id,name,size,createdTime)&q=' + q + (page ? '&pageToken=' + encodeURIComponent(page) : ''), {
      headers: { Authorization: 'Bearer ' + ScriptApp.getOAuthToken() }
    });
    const o = JSON.parse(res.getContentText());
    o.files.forEach(f => files.push({ id: f.id, name: f.name, size: Number(f.size), created: f.createdTime }));
    page = o.nextPageToken || '';
  } while (page);
  return files;
}

function pageUrl() {
  return ScriptApp.getService().getUrl();
}

// Lets the owner's own page fetch the clips straight from Drive for the next hour at most.
function driveToken() {
  if (!isOwner_()) throw new Error('Only the owner can open this.');
  return ScriptApp.getOAuthToken();
}

function saveLabels(text) {
  if (!isOwner_()) throw new Error('Only the owner can do this.');
  JSON.parse(text);
  const f = named_(LABELS_NAME);
  if (f) f.setContent(text); else DriveApp.getFolderById(folderId_(LABELS_PATH)).createFile(LABELS_NAME, text, 'application/json');
}

// Labels with the sound measurements of each clip, to teach the app from.
function saveTraining(data) {
  if (!isOwner_()) throw new Error('Only the owner can do this.');
  const old = named_(TRAINING_NAME);
  if (old) old.setTrashed(true);
  DriveApp.getFolderById(folderId_(LABELS_PATH)).createFile(Utilities.newBlob(Utilities.base64Decode(data), 'application/gzip', TRAINING_NAME));
}

function named_(name) {
  const it = DriveApp.getFolderById(folderId_(LABELS_PATH)).getFilesByName(name);
  return it.hasNext() ? it.next() : null;
}

function backupFile_() {
  const it = DriveApp.getFolderById(folderId_(BACKUP_PATH)).getFilesByName(BACKUP_NAME);
  return it.hasNext() ? it.next() : null;
}

function saveBackup_(data, self) {
  const bytes = Utilities.base64Decode(data);
  const o = JSON.parse(Utilities.ungzip(Utilities.newBlob(bytes, 'application/x-gzip')).getDataAsString('UTF-8'));
  if (o.app !== 'mazda2' || !o.files) return json_({ error: 'not a Mazda 2 backup' });
  if (/^https:\/\/script\.google\.com\/macros\/s\/[\w-]+\/exec$/.test(self || '')) PropertiesService.getScriptProperties().setProperty('appUrl', self);
  const old = backupFile_();
  // Backups only grow. A clearly smaller one means a new or reset phone, so the old one is kept beside it.
  if (old && bytes.length < old.getSize() * 0.9) {
    old.setName('Mazda 2 backup until ' + Utilities.formatDate(new Date(), Session.getScriptTimeZone(), 'yyyy-MM-dd HHmm') + '.json.gz');
  } else if (old) {
    const res = UrlFetchApp.fetch('https://www.googleapis.com/upload/drive/v3/files/' + old.getId() + '?uploadType=media', {
      method: 'patch', contentType: 'application/gzip', payload: bytes,
      headers: { Authorization: 'Bearer ' + ScriptApp.getOAuthToken() }, muteHttpExceptions: true
    });
    return json_(res.getResponseCode() === 200 ? { ok: true, level: tripSize_() } : { error: res.getResponseCode() + ' ' + res.getContentText().slice(0, 300) });
  }
  DriveApp.getFolderById(folderId_(BACKUP_PATH)).createFile(Utilities.newBlob(bytes, 'application/gzip', BACKUP_NAME));
  return json_({ ok: true });
}

function connectPage_() {
  const url = PropertiesService.getScriptProperties().getProperty('appUrl') || ScriptApp.getService().getUrl();
  const link = 'mazda2://drive?u=' + encodeURIComponent(url);
  return HtmlService.createHtmlOutput(
    '<meta name="viewport" content="width=device-width,initial-scale=1">' +
    '<div style="font-family:sans-serif;padding:24px;max-width:480px">' +
    '<h2>Mazda 2 → Google Drive</h2>' +
    '<p>Open this page on your phone and tap the button.</p>' +
    '<p><a target="_top" href="' + link + '" style="display:inline-block;padding:14px 22px;background:#1a73e8;color:#fff;border-radius:24px;text-decoration:none">Connect the Mazda 2 app</a></p>' +
    '<p style="color:#555">If the button does nothing, copy this link into the app (gear › Google Drive):</p>' +
    '<p style="word-break:break-all;font-size:13px">' + url + '</p></div>'
  ).setTitle('Mazda 2 → Google Drive');
}

function doPost(e) {
  const req = JSON.parse(e.postData.contents);
  if (req.action === 'ping') return json_({ ok: true, free: freeBytes_() });
  if (req.action === 'backup') return saveBackup_(req.data, req.self);
  if (req.action === 'keeps') return phoneKeeps_(req);
  if (req.action === 'start') {
    // Only dashcam videos and the app's sound samples, of a sensible size, nothing else.
    const trip = String(req.name).match(TRIP_NAME);
    const sounds = /^Mazda 2 parking sounds[\w ().-]{0,40}\.zip$/.test(String(req.name));
    if (!(sounds || /^[\w.-]{1,80}\.mp4$/i.test(String(req.name))) || !(Number(req.size) > 0 && Number(req.size) < 2e9)) return json_({ error: 'not a dashcam clip' });
    const test = TEST_NAME.test(String(req.name));
    if (trip) {
      let room = true;
      try { room = cleanTrips_({ start: Number(trip[1]), size: Number(req.size) }); } catch (x) { console.log('Clean-up: ' + x); }
      const free = freeBytes_();
      if (!room) return json_({ error: 'kept', free: free });
      if (free >= 0 && free < 2147483648) return json_({ error: 'space', free: free });
    }
    const res = UrlFetchApp.fetch('https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&fields=id', {
      method: 'post',
      contentType: 'application/json; charset=UTF-8',
      headers: {
        Authorization: 'Bearer ' + ScriptApp.getOAuthToken(),
        'X-Upload-Content-Type': sounds ? 'application/zip' : 'video/mp4',
        'X-Upload-Content-Length': String(req.size)
      },
      payload: JSON.stringify({ name: req.name, parents: [folderId_(sounds ? LABELS_PATH : trip ? (keeps_()[req.name] ? KEPT_PATH : TRIPS_PATH) : test ? TEST_PATH : FOLDER_PATH)] }),
      muteHttpExceptions: true
    });
    const h = res.getHeaders();
    const loc = h['Location'] || h['location'];
    return json_(loc ? { url: loc, free: freeBytes_(), level: tripSize_() } : { error: res.getResponseCode() + ' ' + res.getContentText().slice(0, 300) });
  }
  return json_({ error: 'unknown action' });
}

// Free space left in the whole Google account (Drive, Gmail and Photos share it).
function freeBytes_() {
  const res = UrlFetchApp.fetch('https://www.googleapis.com/drive/v3/about?fields=storageQuota', {
    headers: { Authorization: 'Bearer ' + ScriptApp.getOAuthToken() }, muteHttpExceptions: true
  });
  if (res.getResponseCode() !== 200) return -1;
  const q = JSON.parse(res.getContentText()).storageQuota || {};
  if (!q.limit) return -1; // unlimited
  return Number(q.limit) - Number(q.usage || 0);
}

function folderId_(path) {
  let f = home_();
  for (const name of path) {
    const it = f.getFoldersByName(name);
    f = it.hasNext() ? it.next() : f.createFolder(name);
  }
  return f.getId();
}

function home_() {
  const root = DriveApp.getRootFolder();
  const it = root.getFoldersByName(HOME);
  if (it.hasNext()) return it.next();
  // The folder used to be called "Mazda 2", with clips in "Dashcam": rename it instead of starting a second one.
  const olds = root.getFoldersByName('Mazda 2');
  while (olds.hasNext()) {
    const old = olds.next(), clips = old.getFoldersByName('Dashcam');
    if (!clips.hasNext()) continue;
    clips.next().setName('Dashcam clips');
    return old.setName(HOME);
  }
  return root.createFolder(HOME);
}

// Run this once from the editor after changing the permissions, to give Google's Allow.
function allowAccess() {
  if (!isOwner_()) throw new Error('Only the owner can do this.');
  folderId_(FOLDER_PATH);
  folderId_(BACKUP_PATH);
  console.log('Ready. Free space: ' + Math.round(freeBytes_() / 1073741824 * 10) / 10 + ' GB');
}

function json_(o) {
  return ContentService.createTextOutput(JSON.stringify(o)).setMimeType(ContentService.MimeType.JSON);
}
