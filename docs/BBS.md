# Send and receive files through BBS

Start in **Library** and choose **BBS**. The receiving handheld hosts the BBS; the sending handheld calls it.

## Receiving handheld

1. Open **Manage my BBS → Files and storage** and choose a Goldenage BBS folder. **Use internal BBS folder** is available without browsing for a directory.
2. Open **Shared files**, create or select an area, then open **Area settings** and turn **Friends may send files here** on.
3. Return and choose **Turn on**. You can return to Library while waiting.
4. When the incoming-call prompt appears, check the caller and choose how long to let them in. An already approved caller can reconnect during the allowed period.

## Sending handheld

1. Choose **Connect to a friend**, enter the receiving BBS number or use its remembered entry, and choose **Dial**.
2. Once connected, choose **Files**, open the receiving area, and choose **Send a file**.
3. Select the original file in Android's picker. Keep the call open while the progress bar runs.
4. **File sent successfully** means the receiving device confirmed the complete, verified file. A full progress bar alone is not the saved-file confirmation.

Received uploads go under **Uploads from friends / the area name** within the chosen BBS folder. They stay private until explicitly added to Shared files. An empty shared listing does not mean the receiving inbox is empty.

## Downloading a shared file

The host adds a file to an area using **Shared files → an area → Add files**. Approved callers choose **Files**, open the area and choose **Download** beside the file. Choose a receiving folder when prompted. **Downloaded successfully** confirms the file was verified and saved. Existing files are never overwritten.

## Storage and connection details

The BBS folder chooser offers receiving locations that support both direct and relay files. Folders named **GoldenAge BBS files** belong to the app and are removed if it is uninstalled; shared storage folders remain. The internal BBS folder is separate from Android's Downloads folder. Choose storage before starting the BBS or call. If receiving is unavailable after changing storage, let earlier transfers finish, then restart the BBS or call. Existing Android-selected folders can still support direct transfers; select a location in the BBS chooser before the next call to enable relay receiving.

Files use the actual direct or permitted encrypted-relay connection. Automatic Internet file connections can support up to 8 GiB per file when both devices and receiving storage qualify; the available limit can be lower. A custom endpoint is optional. Permission to enter a BBS does not by itself permit uploads to every area.

On connections supporting resume, interrupted progress can be retained for up to a day. Reconnect to the same BBS and select the original upload again, or download the same offered file. Other connections restart interrupted files. If the receiving device has not confirmed a file, check with its owner before retrying.

Call sounds can be skipped by tapping the call panel or pressing a controller button. Skipping sounds does not approve a caller or establish a connection.

## Navigation

A side rail is shown where the window has enough room; compact windows use Menu. Name and welcome, files and storage, look/sound/startup, and connection settings have separate screens under Manage my BBS. Opening navigation keeps the current task and unsent text. Trusted-device actions expand for the selected device. The dial form and saved contacts scroll together so a short window can reveal complete contact actions. These navigation and receiving-folder changes are included in build 23.

## Build 23 Manual clarification

The general **Folder access** help topic still describes the older Android-picker-first route for both Library and BBS. In build 23, **BBS receiving folders always use GoldenAge’s own chooser**; Library still normally uses Android’s picker. The BBS-specific **BBS chat, boards and files** topic and the steps above describe the current route. The general help wording is queued for the next app build.
