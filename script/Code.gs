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
const BACKUP_NAME = 'Mazda 2 backup.json.gz';

function isOwner_() {
  const me = Session.getEffectiveUser().getEmail();
  return !!me && Session.getActiveUser().getEmail() === me;
}

function doGet(e) {
  if (isOwner_() && !(e && e.parameter && e.parameter.connect)) {
    return HtmlService.createHtmlOutputFromFile('View').setTitle('Mazda 2')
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
    return json_(res.getResponseCode() === 200 ? { ok: true } : { error: res.getResponseCode() + ' ' + res.getContentText().slice(0, 300) });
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
  if (req.action === 'start') {
    const res = UrlFetchApp.fetch('https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&fields=id', {
      method: 'post',
      contentType: 'application/json; charset=UTF-8',
      headers: {
        Authorization: 'Bearer ' + ScriptApp.getOAuthToken(),
        'X-Upload-Content-Type': req.mime || 'video/mp4',
        'X-Upload-Content-Length': String(req.size)
      },
      payload: JSON.stringify({ name: req.name, parents: [folderId_(FOLDER_PATH)] }),
      muteHttpExceptions: true
    });
    const h = res.getHeaders();
    const loc = h['Location'] || h['location'];
    return json_(loc ? { url: loc, free: freeBytes_() } : { error: res.getResponseCode() + ' ' + res.getContentText().slice(0, 300) });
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
