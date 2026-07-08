## Known issues:
- Not every QR generator does a proper job, enclosing the uri in single quotes seems to help with the one I'm using.
- URI must be structured with `anon=anon.host.address` not sure if this is standards compliant or not
- Crashes if you try to attach an image from the gallery while in an account-free session. This happens even if you've manually granted the permissions to access all photos on the device.
- Would be beter to display the "Name" of the group chat, rather than its JID on the "login" screen.
- Enter-to-send cannot be enabled, as there is no access to the app settings. Will likely see if I can enable-by-default this.
- Upon joining MUC, user doesn't appear, nor download history until after they send a first message. 
- Would be nice to be able to view the room topic / info. 

<h1>Salam<a href="https://islamware.cybertopia.xyz"><img align="right" src="https://islamware.cybertopia.xyz/badges/c-cpp-java-js-go-rust.svg" alt="// ISLAMWARE"></a></h1>

The very first word in instant messaging.

A modern, feature-rich XMPP client for Android with a built-in Web Companion.<br/>
Built on top of <a href="https://codeberg.org/iNPUTmice/Conversations">Conversations</a> by Daniel Gultsch.

[Direct APK download](https://f-droid.cybertopia.xyz/repo/xyz.cybertopia.salam.apk)

<p align="center">
  <a href="https://f-droid.cybertopia.xyz/repo/">
    <img src="https://fdroid.gitlab.io/artwork/badge/get-it-on.png" alt="Get it on F-Droid" height="80">
  </a>
</p>

---

## Features

Everything in [Conversations](https://codeberg.org/iNPUTmice/Conversations) plus:

### Web Companion

* Access your chats directly from the browser
* Voice and video calling support
* No cloud dependency — everything stays on your local network
* Can also work with a relay — Check the [relay](https://git.cybertopia.xyz/newbie/Salam/src/branch/master/relay) folder for more details

### Stories

* Share text, photos, and videos as Stories that disappear after 24 hours
* OMEMO-encrypted Stories for private sharing
* Control exactly who can view your Stories
* One-time view story

### Messaging

* Forward messages to multiple chats at once
* Multi-select messages for faster actions
* Swipe to reply with quote preview
* Quick emoji reactions
* Advanced emoji picker with category swiping and emoji number search
* Animated GIF support
* URL previews
* @mention autocomplete with avatars
* Send "PING!!!" — can be disabled per-contact
* Disapearing messages
* One-time Photo/Video/Voice notes

### Voice Notes & Audio

* Hold to record voice notes with slide-to-cancel
* Record voice notes using Bluetooth headsets
* Switch audio output instantly between speaker, earpiece, Bluetooth, and wired headsets

### Calls & Video

* Voice and video calling support
* Move your video preview freely during calls
* Accept video calls even without a camera
* Disable voice or video calls per-contact
* Per-contact call restrictions

### Camera & Media

* Built-in camera with live front/rear switching during recording
* Image editor with drawing, text, blur, crop, and rotation
* Video editor with trimming and resolution selection
* Swipe between photos and videos in the media viewer
* Keep media hidden from system Gallery and Music apps

### Interface

* Tabbed navigation for Chats, Groups, and Stories
* Adjustable font sizes: Small, Medium, and Large
* Jump directly to messages from search results
* Enhanced attachment drawer
* View all available devices for a contact
* Naming devices
* Colored sender names in group chats
* Optionally hide deleted messages
* Hide pre-login message history
* Custom backgrounds per-chat
* Keyboard navigation - Check [KEYBOARD_SHORTCUTS.md](https://git.cybertopia.xyz/newbie/Salam/src/branch/master/KEYBOARD_SHORTCUTS.md)

### Security

* DNS-Based Authentication of Named Entities (DANE) for both XMPP & HTTPS
* Feature guard - Confirms feature compatibility with recipients before use

### Backup & Restore

* Backup and restore with support for attachments

### Other

* Add contacts via NFC
* Built-in updater

---

## Building

```bash
git clone https://git.cybertopia.xyz/newbie/Salam
cd Salam
./gradlew assembleSalamFreeDebug
```

---

## License

Licensed under GPLv3.

Copyright (c) 2026 Newbie Noob<br/>
Copyright (c) 2014-2026 Daniel Gultsch
