# Send saved dashcam clips to Google Drive (one-time setup, about 5 minutes)

1. On a computer, open https://script.google.com and click **New project**. Name it "Mazda 2 Drive".
2. Delete what's in `Code.gs` and paste in the contents of [Code.gs](Code.gs).
3. Click the gear (Project Settings), tick **Show "appsscript.json" manifest file**, go back to the editor, open `appsscript.json` and replace it with [appsscript.json](appsscript.json).
4. Click **Deploy › New deployment › Web app**. Execute as: **Me**. Who has access: **Anyone**. Click **Deploy**.
5. Google asks for permission: pick your account, then **Advanced › Go to Mazda 2 Drive (unsafe)** › **Allow**. (It says "unsafe" only because you wrote the script yourself.)
6. Copy the **Web app URL**. Open it on your phone and tap **Connect the Mazda 2 app**, or paste it in the app under gear › Google Drive.

Clips you save then wait on the phone until you're on Wi-Fi with internet, upload to Drive › Mazda 2 › Dashcam, and are removed from the phone once Google confirms them. Mobile data is never used.
