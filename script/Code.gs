// Mazda 2 app -> Google Drive.
// The app asks this script to open an upload to Drive › Mazda 2 › Dashcam, then sends the video straight to Google.
// Runs in your own Google account; nothing else can see the files.

const FOLDER_PATH = ['Mazda 2', 'Dashcam'];

function doGet() {
  const url = ScriptApp.getService().getUrl();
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
  if (req.action === 'ping') return json({ ok: true, free: freeBytes() });
  if (req.action === 'start') {
    const res = UrlFetchApp.fetch('https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&fields=id', {
      method: 'post',
      contentType: 'application/json; charset=UTF-8',
      headers: {
        Authorization: 'Bearer ' + ScriptApp.getOAuthToken(),
        'X-Upload-Content-Type': req.mime || 'video/mp4',
        'X-Upload-Content-Length': String(req.size)
      },
      payload: JSON.stringify({ name: req.name, parents: [folderId()] }),
      muteHttpExceptions: true
    });
    const h = res.getHeaders();
    const loc = h['Location'] || h['location'];
    return json(loc ? { url: loc, free: freeBytes() } : { error: res.getResponseCode() + ' ' + res.getContentText().slice(0, 300) });
  }
  return json({ error: 'unknown action' });
}

// Free space left in the whole Google account (Drive, Gmail and Photos share it).
function freeBytes() {
  const res = UrlFetchApp.fetch('https://www.googleapis.com/drive/v3/about?fields=storageQuota', {
    headers: { Authorization: 'Bearer ' + ScriptApp.getOAuthToken() }, muteHttpExceptions: true
  });
  if (res.getResponseCode() !== 200) return -1;
  const q = JSON.parse(res.getContentText()).storageQuota || {};
  if (!q.limit) return -1; // unlimited
  return Number(q.limit) - Number(q.usage || 0);
}

function folderId() {
  let f = DriveApp.getRootFolder();
  for (const name of FOLDER_PATH) {
    const it = f.getFoldersByName(name);
    f = it.hasNext() ? it.next() : f.createFolder(name);
  }
  return f.getId();
}

function json(o) {
  return ContentService.createTextOutput(JSON.stringify(o)).setMimeType(ContentService.MimeType.JSON);
}
