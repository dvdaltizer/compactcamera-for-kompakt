# CompactCamera privacy policy

*CompactCamera, a camera for the Mudita Kompakt, by Slow Pixels (David Altizer). Effective December 9, 2026.*

## The short version

- CompactCamera goes online for one thing only: sending your photos and videos to your own Immich server, if you set that up in Settings › Immich. Until you do, it contacts nothing.
- It has no accounts, ads, analytics or tracking, and there's no CompactCamera server. Nobody at Slow Pixels sees your photos.
- Without Immich, your photos, videos, albums and Locked album stay on your phone.
- A photo or video otherwise only leaves when you share it to another app yourself, or copy it to a computer.

## Who's responsible

Slow Pixels (David Altizer) makes CompactCamera and is responsible for how it handles your information. Slow Pixels receives no personal data from the app. Questions: david@slowpixels.com

## What stays on your phone

- **Photos and videos** go into the phone's DCIM/Camera folder, where Mudita's Gallery and a computer connected by cable can see them, like any camera's. Videos record sound from the microphone. Imported photos go there too, on the phone or on its microSD card, as you choose.
- **The details in each photo** (its EXIF): the time, the camera's settings and, if Location is on, where it was taken (see below).
- **Albums** are a list kept in the app's private storage. The photos themselves stay where they are.
- **The Locked album:** photos you lock are moved out of DCIM/Camera into the app's private storage, so other apps and a computer can't see them. They're kept only there, with no copy anywhere else unless you send your shots to Immich (see below). Its PIN is kept only as a salted, scrambled code (PBKDF2), never as the digits. The fingerprint is checked by Android, and CompactCamera never sees it.
- **Settings and the app's own previews** of your photos, in its private storage.

CompactCamera turns off Android's cloud backup. Uninstalling it, or clearing its storage, deletes its private storage, **including the photos in the Locked album**, and nobody can get them back. Move them out first. Photos in DCIM/Camera stay.

## Location

- Location is off until you turn it on in Settings › Location. Android then asks whether CompactCamera may use it.
- With Location on, CompactCamera writes where each photo or video was taken into the file (its EXIF), as most cameras do.
- It reads the location only while the camera is on screen, from the phone's own GPS. It stops as soon as you leave the camera, never reads it in the background, and keeps no history of where you've been.
- Turn it off any time in Settings › Location. The camera works the same without it.
- **The place goes with the photo.** When you share a photo or copy it to a computer, the location written into it goes too. Turn Location off before taking photos you'll share if you'd rather it didn't.

## Sending to your Immich server

- This is off until you type your server's address and an API key in Settings › Immich. Empty either one to turn it off.
- From then on, each photo and video you take with CompactCamera is sent to that server and nowhere else, with everything written in it, the location included if Location is on. Photos you lock go to Immich's locked folder.
- The address and the key are kept in the app's private storage. The connection is encrypted (https) unless you type an address that starts with http://.
- While CompactCamera is open, it asks the server which of the photos and videos it sent are still there. What you delete in Immich, even just into its bin, is deleted from the phone too, and what you move into Immich's locked folder or out of it moves into the Locked album or out of it.
- Deleting on the phone leaves the server's copy alone, unless you choose to delete it there too. What's in Immich's locked folder can only be deleted or taken out in Immich.
- What happens on the server is up to whoever runs it. Slow Pixels has no part in it.

## What CompactCamera asks Android for

- **Internet, network state and starting with the phone** (Android grants these without asking): sending to your Immich server, waiting for Wi-Fi, and finishing what was left after a restart. They aren't used without one.
- **Camera**, when the app first opens: taking photos and videos, and reading QR codes in view.
- **Microphone**, the first time you record a video: sound for videos. Without it, videos are silent. Nothing is recorded except while you record a video.
- **Location**, when you turn Location on: writing where a photo was taken into it, only while the camera is open.
- **Photos and videos**: showing every camera's photos in the Gallery, not only CompactCamera's own.
- **Fingerprint**: opening the Locked album.
- **USB**, when you plug something in: importing from a card reader or a camera on the cable.

## Things that happen on the phone only

- **Reading text and QR codes** in a photo is done on the phone by a recogniser built into the app (Google's ML Kit, which works offline). Its usual reports to Google are cut off in the app, so it sends nothing.
- **A QR code's buttons** (Open, Call, Message, Join Wi-Fi, Map, Add contact) hand that one thing to the app that does it, such as the browser, Phone or Messages, only when you tap. What happens next is up to that app.
- **Import** reads a card reader or a camera you plug in, and copies the photos you tick. It never changes or deletes anything on the card.
- **Photos for other apps:** when another app asks for a photo or a video, CompactCamera takes one and hands back just that file, only when you tap ✓.
- **Buy me a coffee**, in Settings and About, shows a web address, slowpixels.com/coffee, and a QR code of it to scan with another phone. Nothing on that screen opens a web page. Any tip is given at that address, not in CompactCamera, and nothing in the app depends on one.

## Your rights

Everything CompactCamera itself keeps is on your phone, where you can see it, share it and delete it yourself, in the app or by uninstalling it. Slow Pixels holds no data about you, so there's nothing to ask for, correct or delete on its side. This applies wherever you live, including under the EU General Data Protection Regulation and California's privacy laws. Nothing is sold or shared for advertising.

CompactCamera isn't directed at children and collects nothing that identifies anyone.

## Changes and contact

If this changes, the new version will be in the app and at slowpixels.com/compactcamera/privacy with a new date, and the app's changelog will say so.

Questions: Slow Pixels, David Altizer, david@slowpixels.com
