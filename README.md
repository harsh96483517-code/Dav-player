# DAV Player 0.2
Plays DHAV-type .dav files (H.264/H.265; G.711/PCM/AAC audio at 1x). Parser layout follows FFmpeg libavformat/dhav.c.
Not yet compiled or tested on real CP Plus recordings.

Build: push to GitHub, open Actions, download DavPlayer-debug. Or open in Android Studio.
Release APK: Android Studio > Build > Generate Signed App Bundle / APK > APK (create your own keystore).

Includes file manager, recent, settings, about. Not included: real backdrop blur.
Only the first video channel of a multi-channel file is played.
