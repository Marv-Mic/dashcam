# Mazda 2 and Google Drive (one-time setup, on a computer)

What it does: saved clips upload to Drive › Mazda 2 app › Dashcam clips, the app's data is backed up to Drive › Mazda 2 app › Backups, and a page only you can open shows that data on your computer.

1. Open https://script.google.com and click **New project** (or open "Mazda 2 Drive" if you already have it).
2. Replace `Code.gs` with [Code.gs](Code.gs). Click **+ › HTML**, name it `View`, and paste in [View.html](View.html).
3. Click the gear (Project Settings), tick **Show "appsscript.json" manifest file**, and replace that file with [appsscript.json](appsscript.json).
4. For the phone app: **Deploy › New deployment › Web app**, execute as **Me**, who has access **Anyone**. Already have one? **Deploy › Manage deployments › edit › New version** keeps the same address.
5. For your computer: **Deploy › New deployment › Web app**, execute as **Me**, who has access **Only myself**. Bookmark this address.
6. Google asks for permission: pick your account, then **Advanced › Go to Mazda 2 Drive (unsafe)** › **Allow**. (It says "unsafe" only because you wrote the script yourself.)
7. New to the app? Open the address from step 4 on your phone and tap **Connect the Mazda 2 app**.

Uploads and backups wait for Wi-Fi; mobile data is never used. The phone's address can only put things into your Drive, not read them. To move to a new phone, install the app and pick the backup file from Drive when it asks.
