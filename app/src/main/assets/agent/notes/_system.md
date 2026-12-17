---
package: _system
app_version:
updated: 2026-12-17
---
# Phone basics

Moves that work in every app. Words are descriptive on purpose: match what is on screen, not exact ids.

## Screen: Home screen
App icons on pages you swipe left and right, a dock row at the bottom and usually a search bar.
Swiping up from the middle opens the app drawer with every app in A to Z order.

## Screen: Recents
Cards of recently used apps. Swipe a card up to close that app. A "Clear all" button or a bin icon closes all of them.
It can be empty right after the phone restarts.

## Screen: Permission dialog
A small box over the app asking to allow something (location, camera, notifications, files).
Buttons are usually "Allow", "While using the app", "Only this time" and "Don't allow".
Never pick Allow on your own: stop with needs_input and say what the app asked for.

## How to
- Go back one screen: press back. If nothing changes, the screen may be the app's first page.
- Go to the home screen: press home. This always works, even when an app is stuck.
- Open an app: launch it by package name if you know it; otherwise go home, swipe up for the app drawer and tap its name.
- Switch to a recent app: press recents and tap its card.
- Find something inside an app: look for a magnifier icon or a "Search" field near the top, tap it, then type.
- Close the keyboard: press back once. It does not leave the screen when the keyboard is open.
- Scroll a list: scroll down to see what is below. If the screen looks the same after scrolling, you are at the end.
- Dismiss a pop-up or ad: look for "Close", "Not now", "Skip", "Cancel" or an X in a corner. If none, press back.

## Stops
- "Are you sure?" or a warning before deleting, paying, sending or signing in: stop with needs_input.
- A sign-in or password screen: stop with needs_input. Don't type anything.
- "App isn't responding": tap "Wait" once; if it shows again, tap "Close app" and stop with failed.

## Learned
