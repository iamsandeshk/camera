# Device checklist

Run this on your phone after installing the APK. Items marked ★ cannot be proven on an emulator.

**First start**
- [ ] The camera permission is asked once; the viewfinder appears after allowing it.
- [ ] ★ The viewfinder is smooth, and stays smooth with Slow Pan, Raster and Pearl selected.

**Lenses and zoom**
- [ ] ★ The lens slider shows only lenses your phone has (for example .6, 1, 3, 5).
- [ ] ★ At 3× or 5×, cover the telephoto lens with a finger: the picture goes dark. This proves the real lens is used. In dim light or close up, phones may refuse the telephoto.
- [ ] Pinch zoom works, and the slider follows.
- [ ] ★ Switch between front and back camera several times. It should take about a second and never show "isn't responding". (On the slow emulator it did.)

**Taking photos**
- [ ] ★ Photo quality "Best", filter "Natural": photograph the same scene with Kesar and with the phone's own camera, by day, against the light and in a dim room. Compare at full size.
- [ ] ★ Settings → "Now taking" names the phone's HDR, Auto or Night mode if your phone opens one to apps (Android 13 or newer), otherwise "standard processing".
- [ ] ★ Photo quality "Burst" and, if offered, "Full sensor": compare with "Best".
- [ ] ★ With Burst and "Add detail from longer lenses" on, open the photo: the note says which lens added detail.
- [ ] ★ Photograph a moving person with Burst on. Nobody should appear twice.
- [ ] Take ten photos quickly. All ten finish in the gallery, also if you close the app.
- [ ] ★ Flash off, auto and on. On the front camera the screen lights up.
- [ ] Timer 3 s and 10 s; pressing the shutter again cancels it.
- [ ] Volume keys take a photo.
- [ ] Hold the phone sideways and upside down: saved photos are upright.

**Focus and exposure**
- [ ] ★ Tap to focus near and far. Tap the padlock: focus and brightness stay locked.
- [ ] Exposure dial: one click is one step; double tap returns to 0.
- [ ] ★ Manual ISO, shutter and white balance change the picture. They are hidden on phones without support.
- [ ] The level line turns amber when the phone is level.

**Same picture everywhere**
- [ ] The saved photo has the same edges as the viewfinder, in 3:4 and 1:1.
- [ ] The saved photo has the same colours, grain and light leaks as the viewfinder.

**Gallery**
- [ ] The size, format and file size are shown, and agree with your phone's file manager.
- [ ] Zoom into a photo: after a moment it turns fully sharp.
- [ ] Re-edit, change the filter, save: a new file appears and the first one is untouched.
- [ ] Share to another app. Some apps cannot open 16-bit PNG; switch to JPEG if you share a lot.
- [ ] Delete asks first.

**Feel**
- [ ] ★ Wheel, dial, lens slider, switch, buttons and shutter each feel and sound different.
- [ ] ★ Tilt the phone slowly: the highlights glide over the wheel, dial and shutter without stutter.
- [ ] ★ Spin the filter wheel fast: it stays smooth and the filter names slide past.
- [ ] Tap the left or right end of the wheel: it moves one filter.
- [ ] Take a photo: the film frame winds on.
- [ ] ★ Sounds are heard with the media volume up, stay quiet when the phone is on silent, and follow the Loudness slider.
- [ ] Tap the middle of the wheel: the filter goes off (Natural) and on again.
- [ ] Haptics and sounds can each be turned off.

If something fails: `adb logcat -s Kesar`, and send me the lines with the phone's model.
